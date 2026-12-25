package com.meridian.watch.ble

import java.util.Locale

/**
 * The watch's language codes as BCP 47 tags, from the vendor app's LanguageUtils. The SDK also has a
 * Language enum, whose reverse lookup mixes up 38 to 40 (Bengali, Ukrainian and Belarusian).
 */
object WatchLanguages {
    val TAGS: Map<Int, String> = mapOf(
        0 to "en", 1 to "zh-Hans", 2 to "zh-Hant", 3 to "ko", 4 to "th", 5 to "ja", 6 to "es", 7 to "fr", 8 to "de",
        9 to "it", 10 to "pl", 11 to "pt", 12 to "ru", 13 to "nl", 14 to "ar", 15 to "el", 17 to "he", 18 to "sv",
        19 to "cs", 32 to "ro", 33 to "hu", 34 to "hi", 35 to "vi", 36 to "id", 37 to "tr", 38 to "bn", 39 to "uk",
        40 to "be", 41 to "fa", 42 to "km", 43 to "ms", 44 to "sk", 45 to "bg", 46 to "sl", 47 to "hr", 48 to "da",
        49 to "ku", 51 to "hy", 52 to "ga", 53 to "ka", 54 to "kk", 55 to "uz", 56 to "te", 57 to "ta", 58 to "mr",
        59 to "kn", 60 to "gu", 61 to "sr", 62 to "mk", 63 to "sq",
    )

    /** The language's name in [locale], or a placeholder for a code this app does not know. */
    fun displayName(code: Int, locale: Locale = Locale.getDefault()): String =
        TAGS[code]?.let { Locale.forLanguageTag(it).getDisplayName(locale) } ?: "Language $code"
}
