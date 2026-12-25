package com.meridian.watch.ble

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import java.io.IOException
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Pixels in ARGB8888, not premultiplied, row by row from the top left. */
class DecodedPixels(val width: Int, val height: Int, val argb: IntArray)

/** Pictures of a watchface package. A picture is null if the package lacks it or it is unreadable. */
class DecodedPreviews(val watchfaceId: String?, val active: Bitmap?, val aod: Bitmap?)

/** Where a script puts an image: its top left corner on the screen and its pivot in its own pixels. */
internal data class Placement(val x: Int, val y: Int, val pivotX: Int, val pivotY: Int)

/**
 * Decodes the images of SiFli watchfaces. Every file starts with an LVGL header (color format, width
 * and height) and ends with a CRC-32/MPEG-2 trailer.
 */
object SifliImageDecoder {
    const val PREVIEW_WIDTH = 244
    const val PREVIEW_HEIGHT = 300

    private const val CF_EZIP_RGB565 = 1
    private const val CF_EZIP_RGB565A = 2
    private const val CF_RGB565 = 4
    private const val CF_RGB565A8 = 5

    private const val TRAILER_SIZE = 4
    private const val LVGL_HEADER_SIZE = 4
    private const val EZIP_TABLE_OFFSET = 24

    private const val SCREEN_WIDTH = 410
    private const val SCREEN_HEIGHT = 502
    private const val CENTER_X = 205
    private const val CENTER_Y = 251
    private const val PREVIEW_CORNER = 64f

    // The hands at 10:10, clockwise from 12 o'clock.
    private const val HOUR_DEGREES = 305f
    private const val MINUTE_DEGREES = 60f

    private val ACTIVE_ENTRY = Regex("/qjs_wf/([^/]+)/\\1_main\\.js$")
    private val AOD_ENTRY = Regex("/qjs_aod/([^/]+)/\\1_main\\.js$")

    // region Pixels, without Android classes

    /** Decodes a whole .bin file including its trailer, whose checksum is not verified here. */
    @Throws(IOException::class)
    fun decodePixels(file: ByteArray): DecodedPixels {
        val end = file.size - TRAILER_SIZE
        if (end < LVGL_HEADER_SIZE) throw IOException("Image is too short")
        val header = file.u32(0)
        val format = (header and 0x1F).toInt()
        val width = (header shr 10 and 0x7FF).toInt()
        val height = (header shr 21 and 0x7FF).toInt()
        if (width == 0 || height == 0) throw IOException("Image has no pixels")
        val hasAlpha = when (format) {
            CF_EZIP_RGB565, CF_RGB565 -> false
            CF_EZIP_RGB565A, CF_RGB565A8 -> true
            else -> throw IOException("Unsupported color format $format")
        }
        val pixelSize = if (hasAlpha) 3 else 2
        return if (format == CF_EZIP_RGB565 || format == CF_EZIP_RGB565A) {
            DecodedPixels(width, height, toArgb(inflateEzip(file, end, width, height, pixelSize), 0, width * height, hasAlpha))
        } else {
            if (end - LVGL_HEADER_SIZE < width * height * pixelSize) throw IOException("Image is incomplete")
            DecodedPixels(width, height, toArgb(file, LVGL_HEADER_SIZE, width * height, hasAlpha))
        }
    }

    /**
     * EZIP holds rows with PNG filters, deflated in independent blocks. Its fields are big-endian and
     * its offsets count from the end of the LVGL header.
     */
    private fun inflateEzip(file: ByteArray, end: Int, width: Int, height: Int, pixelSize: Int): ByteArray {
        if (end < EZIP_TABLE_OFFSET) throw IOException("EZIP header is incomplete")
        if (file.u16be(12) != width || file.u16be(14) != height) throw IOException("EZIP size does not match its header")
        val rowsPerBlock = file.u16be(20)
        val blockCount = file.u16be(22)
        if (rowsPerBlock == 0 || blockCount != (height + rowsPerBlock - 1) / rowsPerBlock) {
            throw IOException("EZIP block layout is invalid")
        }
        val dataStart = EZIP_TABLE_OFFSET + 4 * blockCount
        if (dataStart > end) throw IOException("EZIP block table is incomplete")
        // The compressed size is also the end of the last block.
        val offsets = LongArray(blockCount + 1) {
            LVGL_HEADER_SIZE + file.u32be(if (it == blockCount) 4 else EZIP_TABLE_OFFSET + 4 * it)
        }

        val stride = width * pixelSize
        val pixels = ByteArray(stride * height)
        val filtered = ByteArray(minOf(rowsPerBlock, height) * (stride + 1))
        for (block in 0 until blockCount) {
            val from = offsets[block]
            val to = offsets[block + 1]
            if (from < dataStart || to <= from || to > end) throw IOException("EZIP block $block is out of range")
            val firstRow = block * rowsPerBlock
            val rows = minOf(rowsPerBlock, height - firstRow)
            inflate(file, from.toInt(), (to - from).toInt(), filtered, rows * (stride + 1))
            unfilter(filtered, rows, stride, pixelSize, pixels, firstRow * stride)
        }
        return pixels
    }

    private fun inflate(input: ByteArray, offset: Int, length: Int, output: ByteArray, expected: Int) {
        val inflater = Inflater(true)
        try {
            inflater.setInput(input, offset, length)
            var size = 0
            // The blocks carry no final-block marker, so the expected size decides when to stop.
            while (size < expected) {
                val count = inflater.inflate(output, size, expected - size)
                if (count == 0) throw IOException("EZIP block is incomplete")
                size += count
            }
        } catch (e: DataFormatException) {
            throw IOException("EZIP block is damaged", e)
        } finally {
            inflater.end()
        }
    }

    /** Undoes the PNG row filters. The row above the first row of a block counts as zeros. */
    private fun unfilter(input: ByteArray, rows: Int, stride: Int, pixelSize: Int, output: ByteArray, start: Int) {
        for (row in 0 until rows) {
            val source = row * (stride + 1)
            val target = start + row * stride
            val filter = input.u8(source)
            if (filter > 4) throw IOException("Unknown row filter $filter")
            for (i in 0 until stride) {
                val hasLeft = i >= pixelSize
                val left = if (hasLeft) output.u8(target + i - pixelSize) else 0
                val up = if (row > 0) output.u8(target + i - stride) else 0
                val corner = if (hasLeft && row > 0) output.u8(target + i - stride - pixelSize) else 0
                val prediction = when (filter) {
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, corner)
                    else -> 0
                }
                output[target + i] = (input.u8(source + 1 + i) + prediction).toByte()
            }
        }
    }

    private fun paeth(left: Int, up: Int, corner: Int): Int {
        val estimate = left + up - corner
        val toLeft = Math.abs(estimate - left)
        val toUp = Math.abs(estimate - up)
        val toCorner = Math.abs(estimate - corner)
        return when {
            toLeft <= toUp && toLeft <= toCorner -> left
            toUp <= toCorner -> up
            else -> corner
        }
    }

    /** Little-endian RGB565, followed by one alpha byte per pixel if [hasAlpha]. */
    private fun toArgb(data: ByteArray, start: Int, count: Int, hasAlpha: Boolean): IntArray {
        val pixelSize = if (hasAlpha) 3 else 2
        return IntArray(count) {
            val offset = start + it * pixelSize
            val color = data.u16(offset)
            val red = color shr 11
            val green = color shr 5 and 0x3F
            val blue = color and 0x1F
            val alpha = if (hasAlpha) data.u8(offset + 2) else 0xFF
            (alpha shl 24) or
                ((red shl 3 or (red shr 2)) shl 16) or
                ((green shl 2 or (green shr 4)) shl 8) or
                (blue shl 3 or (blue shr 2))
        }
    }

    private fun ByteArray.u16be(offset: Int): Int = (u8(offset) shl 8) or u8(offset + 1)
    private fun ByteArray.u32be(offset: Int): Long = (u16be(offset).toLong() shl 16) or u16be(offset + 2).toLong()

    // endregion
    // region Package contents, without Android classes

    /** The name of the watchface folder, which is also the name the watch lists. */
    internal fun watchfaceId(files: List<PushFile>): String? =
        files.firstNotNullOfOrNull { ACTIVE_ENTRY.find(it.name)?.groupValues?.get(1) }

    /** The always-on folder: the one named after the watchface, or else the first one. */
    internal fun aodId(files: List<PushFile>, watchfaceId: String?): String? {
        val ids = files.mapNotNull { AOD_ENTRY.find(it.name)?.groupValues?.get(1) }
        val expected = watchfaceId?.let { "AOD_" + it.removePrefix("JW_") }
        return ids.firstOrNull { it == expected } ?: ids.firstOrNull()
    }

    /**
     * Reads the position of `this.<key>` from a script. Without a pivot LVGL turns an image about its
     * middle, and without a position the pivot goes to the center of the screen.
     */
    internal fun parsePlacement(script: String, key: String, width: Int, height: Int): Placement {
        val pivot = findCall(script, key, "set_pivot")
        val position = findCall(script, key, "set_pos")
        val pivotX = pivot?.first ?: (width / 2)
        val pivotY = pivot?.second ?: (height / 2)
        return Placement(
            position?.first ?: (CENTER_X - pivotX), position?.second ?: (CENTER_Y - pivotY), pivotX, pivotY,
        )
    }

    private fun findCall(script: String, key: String, method: String): Pair<Int, Int>? {
        val call = Regex("this\\.$key\\.$method\\(\\s*(-?\\d{1,4})\\s*,\\s*(-?\\d{1,4})\\s*\\)").find(script)
        return call?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    }

    // endregion
    // region Previews

    /** Draws the previews of a package. Slow, so do not call it on the main thread. */
    fun decodeWatchfacePreviews(files: List<PushFile>): DecodedPreviews {
        val id = watchfaceId(files)
        val aodId = aodId(files, id)
        return DecodedPreviews(
            watchfaceId = id,
            active = id?.let { orNull { drawActive(files, it) } },
            aod = aodId?.let { orNull { drawAod(files, it) } },
        )
    }

    /** The thumbnail already shows the hands. The background is only a fallback. */
    private fun drawActive(files: List<PushFile>, id: String): Bitmap? {
        val folder = "/qjs_wf/$id/${id}_"
        val image = orNull { loadBitmap(files, folder + "thumb.bin") } ?: loadBitmap(files, folder + "bg.bin")
        return image?.let(::toPreview)
    }

    /** Fails if any layer is damaged, because an incomplete picture would be misleading. */
    private fun drawAod(files: List<PushFile>, id: String): Bitmap? {
        val folder = "/qjs_aod/$id/${id}_"
        val background = loadBitmap(files, folder + "bg.bin")
        val hour = loadBitmap(files, folder + "hour.bin")
        val minute = loadBitmap(files, folder + "min.bin")
        val cap = loadBitmap(files, folder + "cap.bin")
        if (background == null && hour == null && minute == null) return null
        val script = findFile(files, folder + "main.js")?.data?.toString(Charsets.UTF_8).orEmpty()

        val screen = Bitmap.createBitmap(SCREEN_WIDTH, SCREEN_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(screen)
        canvas.drawColor(Color.BLACK)
        background?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        hour?.let { drawLayer(canvas, it, parsePlacement(script, "hour", it.width, it.height), HOUR_DEGREES) }
        minute?.let { drawLayer(canvas, it, parsePlacement(script, "min", it.width, it.height), MINUTE_DEGREES) }
        cap?.let { drawLayer(canvas, it, parsePlacement(script, "cap", it.width, it.height), 0f) }
        return toPreview(screen)
    }

    private fun drawLayer(canvas: Canvas, image: Bitmap, placement: Placement, degrees: Float) {
        val matrix = Matrix()
        matrix.setRotate(degrees, placement.pivotX.toFloat(), placement.pivotY.toFloat())
        matrix.postTranslate(placement.x.toFloat(), placement.y.toFloat())
        canvas.drawBitmap(image, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    /** Scales to the size of a thumbnail and makes the corners outside the screen transparent. */
    private fun toPreview(image: Bitmap): Bitmap {
        val shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = Matrix()
        scale.setScale(PREVIEW_WIDTH / image.width.toFloat(), PREVIEW_HEIGHT / image.height.toFloat())
        shader.setLocalMatrix(scale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = shader
        val preview = Bitmap.createBitmap(PREVIEW_WIDTH, PREVIEW_HEIGHT, Bitmap.Config.ARGB_8888)
        Canvas(preview).drawRoundRect(
            0f, 0f, PREVIEW_WIDTH.toFloat(), PREVIEW_HEIGHT.toFloat(), PREVIEW_CORNER, PREVIEW_CORNER, paint,
        )
        return preview
    }

    private fun loadBitmap(files: List<PushFile>, path: String): Bitmap? {
        val pixels = decodePixels((findFile(files, path) ?: return null).data)
        return Bitmap.createBitmap(pixels.argb, pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
    }

    private fun findFile(files: List<PushFile>, path: String): PushFile? = files.firstOrNull { it.name.endsWith(path) }

    private inline fun orNull(block: () -> Bitmap?): Bitmap? = try {
        block()
    } catch (_: IOException) {
        null
    }

    // endregion
}
