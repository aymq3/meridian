package com.meridian.watch.ble

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import com.sifli.ezip.sifliEzipUtil
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.ceil

/**
 * How the watch stores album photos: every photo has an ID from 1 to [MAX_PHOTOS] and two EZIP images,
 * the photo itself and a preview a third of its size.
 */
object AlbumPhotos {
    const val MAX_PHOTOS = 50
    const val WIDTH = 410
    const val HEIGHT = 502
    const val PREVIEW_WIDTH = WIDTH / 3
    const val PREVIEW_HEIGHT = HEIGHT / 3
    private const val FOLDER = "/music/photo"

    /** The lowest unused ID, or null if the album is full. Pushing a used ID replaces that photo. */
    fun freeId(usedIds: Collection<Int>): Int? = (1..MAX_PHOTOS).firstOrNull { it !in usedIds }

    /** The files to push. [photo] and [preview] are EZIP images without a checksum. */
    fun files(id: Int, photo: ByteArray, preview: ByteArray): List<PushFile> {
        require(id in 1..MAX_PHOTOS) { "Photo ID $id is out of range" }
        require(photo.isNotEmpty() && preview.isNotEmpty()) { "The photo is empty" }
        return listOf(
            PushFile("$FOLDER/PNG_$id.bin", withChecksum(photo)),
            PushFile("$FOLDER/PRE_$id.bin", withChecksum(preview)),
        )
    }

    /** Pads [data] with zeros to a multiple of 4 bytes and appends the CRC the watch checks. */
    fun withChecksum(data: ByteArray): ByteArray {
        val padded = data.copyOf((data.size + 3) / 4 * 4)
        return padded + bytes { u32(Crc32Mpeg2.compute(padded)) }
    }
}

/** A photo in the watch's own image format, ready for [SifliPushDriver.pushAlbumPhoto]. */
class EncodedPhoto(val photo: ByteArray, val preview: ByteArray)

/** Converts pictures for the album. Slow, so call it from a background thread. */
object AlbumPhotoEncoder {
    /** Encodes a picture file such as JPEG, PNG, WebP or HEIC, turned upright as its metadata says. */
    @Throws(IOException::class)
    fun encode(file: ByteArray): EncodedPhoto {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(file))
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Decoding at the needed size keeps large camera pictures out of memory.
            val scale = coverScale(info.size.width, info.size.height, AlbumPhotos.WIDTH, AlbumPhotos.HEIGHT)
            if (scale < 1f) {
                decoder.setTargetSize(ceil(info.size.width * scale).toInt(), ceil(info.size.height * scale).toInt())
            }
        }
        return try {
            encode(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    /** Fills the watch's screen with the middle of [bitmap], which stays usable afterwards. */
    @Throws(IOException::class)
    fun encode(bitmap: Bitmap): EncodedPhoto = EncodedPhoto(
        photo = toEzip(bitmap, AlbumPhotos.WIDTH, AlbumPhotos.HEIGHT),
        preview = toEzip(bitmap, AlbumPhotos.PREVIEW_WIDTH, AlbumPhotos.PREVIEW_HEIGHT),
    )

    private fun toEzip(bitmap: Bitmap, width: Int, height: Int): ByteArray {
        val cropped = cropToFill(bitmap, width, height)
        val png = try {
            ByteArrayOutputStream().also { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            cropped.recycle()
        }
        // The arguments are the ones the vendor app uses for album photos.
        val ezip = try {
            sifliEzipUtil.png2EzipWithTypeNDK(png, png.size.toLong(), "rgb565a", 0, 1, 1)
        } catch (e: LinkageError) {
            // The vendor supplies the library for 64-bit ARM only.
            throw IOException("This phone's processor cannot convert photos for the watch", e)
        }
        if (ezip == null || ezip.isEmpty()) throw IOException("The photo could not be converted for the watch")
        return ezip
    }

    private fun cropToFill(bitmap: Bitmap, width: Int, height: Int): Bitmap {
        // Hardware bitmaps cannot be drawn on a normal canvas.
        val isHardware = bitmap.config == Bitmap.Config.HARDWARE
        val source = if (isHardware) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("The photo could not be read")
        } else {
            bitmap
        }
        val scale = coverScale(source.width, source.height, width, height)
        val left = (width - source.width * scale) / 2
        val top = (height - source.height * scale) / 2
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(result).apply {
            // Transparent pictures would otherwise show whatever the watch has behind them.
            drawColor(Color.BLACK)
            drawBitmap(
                source, null, RectF(left, top, width - left, height - top),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG),
            )
        }
        if (isHardware) source.recycle()
        return result
    }

    private fun coverScale(fromWidth: Int, fromHeight: Int, toWidth: Int, toHeight: Int): Float =
        maxOf(toWidth.toFloat() / fromWidth, toHeight.toFloat() / fromHeight)
}
