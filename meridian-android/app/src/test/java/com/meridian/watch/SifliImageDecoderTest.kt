package com.meridian.watch

import com.meridian.watch.ble.Crc32Mpeg2
import com.meridian.watch.ble.Placement
import com.meridian.watch.ble.PreflightValidator
import com.meridian.watch.ble.PushFile
import com.meridian.watch.ble.SifliImageDecoder
import com.meridian.watch.ui.watchface.findPreviewId
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.Deflater
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SifliImageDecoderTest {
    private fun bytesOf(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun be16(value: Int) = bytesOf(value shr 8, value)
    private fun be32(value: Int) = be16(value ushr 16) + be16(value)

    private fun lvglHeader(format: Int, width: Int, height: Int): ByteArray {
        val header = format or (width shl 10) or (height shl 21)
        return ByteArray(4) { (header ushr (8 * it)).toByte() }
    }

    /** Pads to 4 bytes and appends the checksum, like pack_qjs.py. */
    private fun signed(data: ByteArray): ByteArray {
        val padded = data.copyOf((data.size + 3) / 4 * 4)
        val crc = Crc32Mpeg2.compute(padded)
        return padded + ByteArray(4) { (crc shr (8 * it)).toByte() }
    }

    /** Applies PNG filter number (row % 5) to each row, with zeros above the first row of the block. */
    private fun filterRows(raw: ByteArray, stride: Int, pixelSize: Int): ByteArray {
        val output = ByteArrayOutputStream()
        fun at(row: Int, i: Int) = if (row < 0 || i < 0) 0 else raw[row * stride + i].toInt() and 0xFF
        for (row in 0 until raw.size / stride) {
            val filter = row % 5
            output.write(filter)
            for (i in 0 until stride) {
                val a = at(row, i - pixelSize)
                val b = at(row - 1, i)
                val c = if (i < pixelSize) 0 else at(row - 1, i - pixelSize)
                val p = a + b - c
                val prediction = when (filter) {
                    0 -> 0
                    1 -> a
                    2 -> b
                    3 -> (a + b) / 2
                    // The first of the closest values wins, in the order a, b, c.
                    else -> listOf(a, b, c).minByOrNull { kotlin.math.abs(p - it) }!!
                }
                output.write(at(row, i) - prediction)
            }
        }
        return output.toByteArray()
    }

    /** Raw deflate that ends with a sync flush, so there is no final-block marker, as in real files. */
    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(data)
        val buffer = ByteArray(data.size * 2 + 64)
        val size = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
        deflater.end()
        return buffer.copyOf(size)
    }

    private fun ezip(format: Int, width: Int, height: Int, raw: ByteArray, rowsPerBlock: Int): ByteArray {
        val pixelSize = if (format == 2) 3 else 2
        val stride = width * pixelSize
        val blocks = (0 until height step rowsPerBlock).map { row ->
            val end = minOf(row + rowsPerBlock, height)
            deflate(filterRows(raw.copyOfRange(row * stride, end * stride), stride, pixelSize))
        }
        // Offsets count from the end of the LVGL header.
        val offsets = blocks.runningFold(20 + 4 * blocks.size) { offset, block -> offset + block.size }
        var body = be32(offsets.last()) + bytesOf(0x28, 0x10, 0x20, 0) + be16(width) + be16(height) + be32(0) +
            be16(rowsPerBlock) + be16(blocks.size)
        offsets.dropLast(1).forEach { body += be32(it) }
        blocks.forEach { body += it }
        return signed(lvglHeader(format, width, height) + body)
    }

    /** A gradient with some noise, so that every filter has something to predict. */
    private fun samplePixels(width: Int, height: Int, pixelSize: Int): ByteArray {
        val random = Random(7)
        return ByteArray(width * height * pixelSize) { (it * 3 + random.nextInt(40)).toByte() }
    }

    private fun expectedArgb(raw: ByteArray, pixelSize: Int) = IntArray(raw.size / pixelSize) {
        val offset = it * pixelSize
        val color = (raw[offset].toInt() and 0xFF) or ((raw[offset + 1].toInt() and 0xFF) shl 8)
        val alpha = if (pixelSize == 3) raw[offset + 2].toInt() and 0xFF else 0xFF
        val r = color ushr 11
        val g = (color ushr 5) and 63
        val b = color and 31
        (alpha shl 24) or (((r shl 3) or (r shr 2)) shl 16) or (((g shl 2) or (g shr 4)) shl 8) or
            ((b shl 3) or (b shr 2))
    }

    private fun assertFails(file: ByteArray) {
        assertThrows(IOException::class.java) { SifliImageDecoder.decodePixels(file) }
    }

    @Test
    fun `decodes opaque EZIP with every row filter and a short last block`() {
        val raw = samplePixels(9, 17, 2)
        val image = SifliImageDecoder.decodePixels(ezip(1, 9, 17, raw, rowsPerBlock = 7))
        assertEquals(9, image.width)
        assertEquals(17, image.height)
        assertArrayEquals(expectedArgb(raw, 2), image.argb)
    }

    @Test
    fun `decodes EZIP with alpha`() {
        val raw = samplePixels(11, 12, 3)
        val image = SifliImageDecoder.decodePixels(ezip(2, 11, 12, raw, rowsPerBlock = 6))
        assertEquals(11, image.width)
        assertEquals(12, image.height)
        assertArrayEquals(expectedArgb(raw, 3), image.argb)
    }

    @Test
    fun `decodes uncompressed RGB565 with alpha`() {
        // Red, green, blue and white, each with another alpha.
        val pixels = bytesOf(0x00, 0xF8, 0xFF, 0xE0, 0x07, 0x80, 0x1F, 0x00, 0x01, 0xFF, 0xFF, 0x00)
        val image = SifliImageDecoder.decodePixels(signed(lvglHeader(5, 2, 2) + pixels))
        assertEquals(2, image.width)
        assertEquals(2, image.height)
        assertArrayEquals(
            intArrayOf(0xFFFF0000.toInt(), 0x8000FF00.toInt(), 0x010000FF, 0x00FFFFFF), image.argb,
        )
    }

    @Test
    fun `decodes uncompressed RGB565`() {
        val image = SifliImageDecoder.decodePixels(signed(lvglHeader(4, 3, 1) + bytesOf(0x00, 0xF8, 0, 0, 0xFF, 0xFF)))
        assertArrayEquals(intArrayOf(0xFFFF0000.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt()), image.argb)
    }

    @Test
    fun `rejects damaged images`() {
        val valid = ezip(1, 9, 17, samplePixels(9, 17, 2), rowsPerBlock = 7)
        assertFails(ByteArray(0))
        assertFails(ByteArray(7))
        assertFails(valid.copyOf(16))
        assertFails(valid.copyOf(valid.size / 2))
        assertFails(valid.copyOf().also { it[23] = 9 }) // block count
        assertFails(valid.copyOf().also { it[24] = 0x7F }) // offset of the first block
        assertFails(signed(lvglHeader(5, 100, 100) + ByteArray(16)))
        assertFails(signed(lvglHeader(9, 1, 1) + ByteArray(16)))
        assertFails(signed(lvglHeader(5, 0, 4) + ByteArray(16)))
    }

    @Test
    fun `reads hand positions from the script`() {
        val script = "this.hour.set_pos(194,158);\nthis.hour.set_pivot(11, 93);\nthis.cap.set_pos(196,242);"
        assertEquals(Placement(194, 158, 11, 93), SifliImageDecoder.parsePlacement(script, "hour", 22, 113))
        assertEquals(Placement(196, 242, 9, 9), SifliImageDecoder.parsePlacement(script, "cap", 18, 18))
        // An unknown layer is centered on the screen.
        assertEquals(Placement(195, 201, 10, 50), SifliImageDecoder.parsePlacement(script, "min", 20, 100))
    }

    @Test
    fun `finds the watchface and its always-on companion`() {
        fun file(path: String) = PushFile("/dyn/dynamic_app/$path", ByteArray(0))
        val files = listOf(
            file("qjs_aod/AOD_Other/AOD_Other_main.js"),
            file("qjs_aod/AOD_Demo/AOD_Demo_main.js"),
            file("qjs_wf/JW_Demo/JW_Demo_bg.bin"),
            file("qjs_wf/JW_Demo/JW_Demo_main.js"),
        )
        assertEquals("JW_Demo", SifliImageDecoder.watchfaceId(files))
        assertEquals("AOD_Demo", SifliImageDecoder.aodId(files, "JW_Demo"))
        assertEquals("AOD_Other", SifliImageDecoder.aodId(files, "Unrelated"))
        assertNull(SifliImageDecoder.aodId(files.drop(2), "JW_Demo"))
    }

    @Test
    fun `matches names that the watch cut off`() {
        val ids = setOf("JW_Tank", "JW_TankClassique", "JW_NautilusSteel", "JW_LongSharedNameA", "JW_LongSharedNameB")
        assertEquals("JW_Tank", findPreviewId("JW_Tank", ids))
        assertEquals("JW_NautilusSteel", findPreviewId("JW_NautilusStee", ids))
        assertNull(findPreviewId("JW_Nautilus", ids))
        assertNull(findPreviewId("JW_LongSharedNameA".take(15), ids))
    }

    /** Runs only where the built watchfaces lie next to the Android project. */
    @Test
    fun `decodes every image of the real watchfaces`() {
        val dist = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "watch-ui/dist") }
            .firstOrNull { it.isDirectory }
        val archives = dist?.listFiles { file -> file.extension == "zip" }.orEmpty()
        assumeTrue("No built watchfaces found", archives.isNotEmpty())
        for (archive in archives) {
            val files = PreflightValidator.validateZip(archive.readBytes()).files
            val images = files.filter { it.name.endsWith(".bin") }
                .associate { it.name.substringAfterLast('/') to SifliImageDecoder.decodePixels(it.data) }
            val id = SifliImageDecoder.watchfaceId(files)
            val thumb = images.getValue("${id}_thumb.bin")
            assertEquals("$archive", 244 to 300, thumb.width to thumb.height)
            assertTrue("$archive", thumb.argb.distinct().size > 100)
            val background = images.getValue("${id}_bg.bin")
            assertEquals("$archive", 410 to 502, background.width to background.height)
        }
    }
}
