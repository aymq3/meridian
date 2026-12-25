package com.meridian.watch.ui.watchface

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.meridian.watch.ble.DecodedPreviews
import java.io.File
import java.io.IOException

/** The pictures of one watchface that Meridian knows. */
class FacePreviews(val active: ImageBitmap?, val aod: ImageBitmap?)

/**
 * Previews of the packages the user picked, as `<watchfaceId>_active.png` and `<watchfaceId>_aod.png`.
 * All functions block, so call them on an I/O thread.
 */
class WatchfacePreviewCache(private val directory: File) {

    /** Replaces both pictures, so that a new version without an always-on face loses the old one. */
    @Throws(IOException::class)
    fun save(previews: DecodedPreviews) {
        val id = previews.watchfaceId?.takeIf(::isFileName) ?: return
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("The preview folder could not be created")
        write(File(directory, id + ACTIVE_SUFFIX), previews.active)
        write(File(directory, id + AOD_SUFFIX), previews.aod)
    }

    /** Returns only the watchfaces that have a picture, under the names given. */
    fun load(names: List<String>): Map<String, FacePreviews> {
        val ids = directory.list().orEmpty().mapNotNull {
            when {
                it.endsWith(ACTIVE_SUFFIX) -> it.removeSuffix(ACTIVE_SUFFIX)
                it.endsWith(AOD_SUFFIX) -> it.removeSuffix(AOD_SUFFIX)
                else -> null
            }
        }.toSet()
        return buildMap {
            for (name in names) {
                val id = findPreviewId(name, ids) ?: continue
                val previews = FacePreviews(read(id + ACTIVE_SUFFIX), read(id + AOD_SUFFIX))
                if (previews.active != null || previews.aod != null) put(name, previews)
            }
        }
    }

    private fun read(fileName: String): ImageBitmap? =
        BitmapFactory.decodeFile(File(directory, fileName).path)?.asImageBitmap()

    private fun write(file: File, bitmap: Bitmap?) {
        if (bitmap == null) {
            file.delete()
            return
        }
        // A crash while writing must not leave half a picture behind.
        val temporary = File(directory, file.name + ".tmp")
        val written = temporary.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!written || !temporary.renameTo(file)) {
            temporary.delete()
            throw IOException("The preview could not be saved")
        }
    }

    private fun isFileName(id: String) = id.isNotBlank() && id.none { it == '/' || it == '\\' || it == '\u0000' }

    private companion object {
        const val ACTIVE_SUFFIX = "_active.png"
        const val AOD_SUFFIX = "_aod.png"
    }
}

/** The watch cuts names to this many bytes: "JW_NautilusSteel" is listed as "JW_NautilusStee". */
private const val MAX_LISTED_NAME_BYTES = 15

/** Finds the watchface that the watch lists as [name], or null if that is unknown or ambiguous. */
internal fun findPreviewId(name: String, ids: Set<String>): String? = when {
    name in ids -> name
    name.toByteArray().size == MAX_LISTED_NAME_BYTES -> ids.singleOrNull { it.startsWith(name) }
    else -> null
}
