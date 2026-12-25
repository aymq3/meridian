@file:Suppress("ClassName")

package com.sifli.ezip

/**
 * Binding for SiFli's image encoder. The package, class and method names are part of the symbol that
 * libezip.so exports, so they must not change. Use AlbumPhotoEncoder instead of calling this.
 */
object sifliEzipUtil {
    init {
        System.loadLibrary("ezip")
    }

    /**
     * Encodes a PNG or GIF file, or returns null if the library cannot. [size] is the length of [png].
     * [colorFormat] is for example "rgb565a"; the meaning of the numbers is only known from the vendor
     * wrapper's log, which calls them "color", "bin" and "board".
     */
    @JvmStatic
    @Synchronized
    external fun png2EzipWithTypeNDK(
        png: ByteArray,
        size: Long,
        colorFormat: String,
        color: Int,
        binType: Int,
        boardType: Int,
    ): ByteArray?
}
