package com.meridian.watch

import com.meridian.watch.ble.AlbumPhotos
import com.meridian.watch.ble.Crc32Mpeg2
import com.meridian.watch.ble.PreflightValidator
import com.meridian.watch.ble.PushFile
import com.meridian.watch.ble.SFSerialTransportPack
import com.meridian.watch.ble.SFWatchfaceCommandType
import com.meridian.watch.ble.SifliMessages
import com.meridian.watch.ble.SifliPushDriver
import com.meridian.watch.ble.SifliResponse
import com.meridian.watch.ble.SliceStep
import com.meridian.watch.ble.SliceTracker
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SifliPushProtocolTest {
    private val mainPath = "dyn/dynamic_app/qjs_wf/Demo/Demo_main.js"

    private fun hex(text: String): ByteArray =
        text.filterNot { it.isWhitespace() }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.toHex() = joinToString(" ") { "%02X".format(it) }

    private fun signed(text: String): ByteArray {
        val padded = text.padEnd((text.length + 3) / 4 * 4).toByteArray()
        val crc = Crc32Mpeg2.compute(padded)
        return padded + ByteArray(4) { (crc shr (8 * it)).toByte() }
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            files.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun assertInvalid(expected: String, zip: ByteArray) {
        val result = PreflightValidator.validateZip(zip)
        assertFalse(result.isValid)
        assertTrue("${result.errors}", result.errors.any { it.contains(expected) })
    }

    @Test
    fun `CRC-32 MPEG-2 known vectors`() {
        // The first value is the check value from the CRC catalogue.
        assertEquals(0x0376E6E7L, Crc32Mpeg2.compute("123456789".toByteArray()))
        assertEquals(0xFFFFFFFFL, Crc32Mpeg2.compute(ByteArray(0)))
        assertEquals(0L, Crc32Mpeg2.compute(hex("FF FF FF FF")))
    }

    @Test
    fun `requests match the documented examples`() {
        assertEquals("00 00 07 00 05 00 02 00 10 00 00", SifliMessages.entireStart(4096).toHex())
        assertEquals("0D 00 04 00 03 00 00 00", SifliMessages.fileSpace(3).toHex())
        assertEquals("02 00 0B 00 00 10 00 00 05 00 2F 61 2E 6A 73", SifliMessages.fileStart("/a.js", 4096).toHex())
        assertEquals("04 00 06 00 01 00 00 00 AA BB", SifliMessages.fileData(1, hex("AA BB")).toHex())
        assertEquals("06 00 00 00", SifliMessages.fileEnd().toHex())
        assertEquals("08 00 00 00", SifliMessages.entireEnd().toHex())
        assertEquals("0B 00 00 00", SifliMessages.loseCheckResponse().toHex())
        assertEquals("0C 00 01 00 0A", SifliMessages.terminate().toHex())
    }

    @Test
    fun `album photos are pushed as custom files`() {
        assertEquals(
            "00 00 07 00 03 00 02 00 10 00 00",
            SifliMessages.entireStart(4096, SifliMessages.TYPE_CUSTOM).toHex(),
        )
        val files = AlbumPhotos.files(7, photo = ByteArray(9) { 1 }, preview = ByteArray(4) { 2 })
        assertEquals(listOf("/music/photo/PNG_7.bin", "/music/photo/PRE_7.bin"), files.map { it.name })
        // Nine bytes are padded to twelve with zeros and followed by the checksum.
        assertEquals(listOf(16, 8), files.map { it.data.size })
        assertEquals("01 00 00 00", files[0].data.copyOfRange(8, 12).toHex())
        // A CRC over data and its big-endian CRC is zero; the trailer is stored in little-endian order.
        for (file in files) {
            val body = file.data.copyOf(file.data.size - 4)
            assertEquals(0L, Crc32Mpeg2.compute(body + file.data.takeLast(4).reversed().toByteArray()))
        }
        assertThrows(IllegalArgumentException::class.java) { AlbumPhotos.files(0, ByteArray(4), ByteArray(4)) }
        assertThrows(IllegalArgumentException::class.java) { AlbumPhotos.files(51, ByteArray(4), ByteArray(4)) }
        assertThrows(IllegalArgumentException::class.java) { AlbumPhotos.files(1, ByteArray(0), ByteArray(4)) }
    }

    @Test
    fun `new photos never reuse an ID`() {
        assertEquals(1, AlbumPhotos.freeId(emptyList()))
        assertEquals(3, AlbumPhotos.freeId(listOf(4, 1, 2)))
        assertEquals(50, AlbumPhotos.freeId((1..49).toList()))
        assertNull(AlbumPhotos.freeId((1..50).toList()))
    }

    @Test
    fun `responses have no length field`() {
        val start = SifliMessages.parse(hex("01 00 00 00 00 10 01 00 00 08 FF 00 00 00"))!!
        assertEquals(SifliResponse(1, 0, maxDataLength = 4096, version = 1, blockLength = 2048), start)
        assertEquals(4096, SifliMessages.parse(hex("01 00 00 00 00 10"))!!.maxDataLength)
        assertEquals(7L, SifliMessages.parse(hex("05 00 04 00 07 00 00 00"))!!.expectIndex)
        assertEquals(-1L, SifliMessages.parse(hex("05 00 00 00"))!!.expectIndex)
        assertNull(SifliMessages.parse(hex("0A 00 07 00")))
        assertNull(SifliMessages.parse(hex("05 00")))
    }

    @Test
    fun `short message is sent as one pack`() {
        val pack = SFSerialTransportPack.fragment(SifliMessages.fileEnd(), mtu = 247).single()
        assertEquals("04 00 04 00 06 00 00 00", pack.marshal().toHex())
        assertEquals(1, SFSerialTransportPack.fragment(ByteArray(240), mtu = 247).size)
        assertEquals(2, SFSerialTransportPack.fragment(ByteArray(241), mtu = 247).size)
    }

    @Test
    fun `long message is fragmented without losing bytes`() {
        val message = ByteArray(4104) { it.toByte() }
        for (mtu in listOf(23, 185, 247, 517)) {
            val packs = SFSerialTransportPack.fragment(message, mtu)
            val limit = minOf(mtu, 247) - 3
            assertTrue(packs.all { it.marshal().size <= limit })
            assertEquals(1, packs.first().flag)
            assertEquals(3, packs.last().flag)
            assertTrue(packs.drop(1).dropLast(1).all { it.flag == 2 })
            assertArrayEquals(message, packs.fold(ByteArray(0)) { all, pack -> all + pack.payload })
        }
        val packs = SFSerialTransportPack.fragment(message, 247)
        assertEquals(listOf(240, 242), packs.take(2).map { it.payload.size })
        // Header of the first pack holds the size of the whole message; later headers have no length.
        assertEquals("04 01 08 10", packs[0].marshal().copyOf(4).toHex())
        assertEquals("04 02", packs[1].marshal().copyOf(2).toHex())
        assertEquals(message[240], packs[1].marshal()[2])
    }

    @Test
    fun `notification is parsed with a four byte header`() {
        val pack = SFSerialTransportPack.parse(hex("04 00 04 00 07 00 00 00"))!!
        assertEquals(SFSerialTransportPack.CATEGORY_WATCHFACE, pack.categoryId)
        assertEquals(SifliResponse(SFWatchfaceCommandType.FILE_END_RSP, 0), SifliMessages.parse(pack.payload))
        assertNull(SFSerialTransportPack.parse(hex("04 00 04")))
    }

    private fun data(result: Int, expect: Long = -1) =
        SifliResponse(SFWatchfaceCommandType.FILE_DATA_RSP, result, expectIndex = expect)

    private fun loseCheck(result: Int, expect: Long) =
        SifliResponse(SFWatchfaceCommandType.LOSE_CHECK, result, expectIndex = expect)

    @Test
    fun `slices advance until the file is complete`() {
        val tracker = SliceTracker(2)
        assertEquals(SliceStep.Send(2), tracker.onResponse(data(0)))
        assertFalse(tracker.isComplete)
        tracker.onResponse(data(0))
        assertTrue(tracker.isComplete)
    }

    @Test
    fun `index error resumes at the expected slice`() {
        val tracker = SliceTracker(5)
        repeat(3) { tracker.onResponse(data(0)) }
        assertEquals(SliceStep.Send(2), tracker.onResponse(data(4, expect = 2)))
        assertEquals(2, tracker.current)
        tracker.onResponse(data(4, expect = 9))
        assertTrue(tracker.isComplete)
        assertTrue(SliceTracker(5).onResponse(data(4)) is SliceStep.Fail)
        assertTrue(SliceTracker(5).onResponse(data(1)) is SliceStep.Fail)
    }

    @Test
    fun `lose check transitions`() {
        val tracker = SliceTracker(5)
        repeat(3) { tracker.onResponse(data(0)) }
        assertEquals(SliceStep.KeepWaiting, tracker.onResponse(loseCheck(7, expect = 0)))
        assertEquals(4, tracker.current)
        assertEquals(SliceStep.Recover(3), tracker.onResponse(loseCheck(7, expect = 3)))
        assertEquals(3, tracker.current)
        assertEquals(SliceStep.Recover(6), tracker.onResponse(loseCheck(7, expect = 100)))
        assertTrue(tracker.isComplete)
        assertTrue(tracker.onResponse(loseCheck(8, expect = 1)) is SliceStep.Fail)
    }

    @Test
    fun `third transport error fails`() {
        val tracker = SliceTracker(5)
        assertEquals(SliceStep.Recover(1), tracker.onResponse(loseCheck(2, expect = 1)))
        assertEquals(SliceStep.Recover(1), tracker.onResponse(loseCheck(2, expect = 1)))
        assertTrue(tracker.onResponse(loseCheck(2, expect = 1)) is SliceStep.Fail)
    }

    @Test
    fun `endless rewinding fails`() {
        val tracker = SliceTracker(5)
        val steps = List(60) { tracker.onResponse(loseCheck(7, expect = 1)) }
        assertTrue(steps.first() is SliceStep.Recover)
        assertTrue(steps.last() is SliceStep.Fail)
    }

    @Test
    fun `files go largest first with GIFs last`() {
        val files = listOf("a.gif" to 90, "b.bin" to 10, "c.bin" to 50).map { PushFile(it.first, ByteArray(it.second)) }
        assertEquals(listOf("c.bin", "b.bin", "a.gif"), SifliPushDriver.uploadOrder(files).map { it.name })
    }

    @Test
    fun `valid archive passes`() {
        val result = PreflightValidator.validateZip(
            zip(mainPath to signed("let a = 1;"), "dyn/dynamic_app/qjs_wf/Demo/Demo_img.bin" to signed("data")),
        )
        assertEquals(emptyList<String>(), result.errors)
        assertEquals("/$mainPath", result.files.first().name)
        assertEquals(24L, result.totalBytes)
    }

    @Test
    fun `corrupted archives are rejected`() {
        val script = signed("let a = 1;")
        val valid = zip(mainPath to script)
        assertInvalid("Not a complete ZIP", ByteArray(0))
        assertInvalid("Not a complete ZIP", "not a zip, but long enough to look".toByteArray())
        assertInvalid("Not a complete ZIP", valid.copyOf(valid.size - 30))
        assertInvalid("no files", zip("dyn/" to ByteArray(0)))

        val flipped = script.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertInvalid("Checksum mismatch", zip(mainPath to flipped))
        val bigEndian = script.copyOf(script.size - 4) + script.takeLast(4).reversed().toByteArray()
        assertInvalid("Checksum mismatch", zip(mainPath to bigEndian))
        assertInvalid("not 4-byte aligned", zip(mainPath to script + 0))
        assertInvalid("empty or has no checksum", zip(mainPath to ByteArray(0)))
    }

    @Test
    fun `wrong layouts are rejected`() {
        val script = signed("let a = 1;")
        assertInvalid("Unexpected location", zip(mainPath to script, "other/x.bin" to script))
        assertInvalid("Unsafe path", zip(mainPath to script, "dyn/dynamic_app/../../x.bin" to script))
        assertInvalid("entry point", zip("dyn/dynamic_app/qjs_wf/Demo/Demo_img.bin" to script))
        assertInvalid("entry point", zip("dyn/dynamic_app/qjs_wf/Demo/Other_main.js" to script))
    }
}
