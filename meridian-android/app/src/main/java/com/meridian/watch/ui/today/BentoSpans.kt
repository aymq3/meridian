package com.meridian.watch.ui.today

import com.meridian.watch.data.prefs.TodayCards

const val BENTO_COLUMNS = 2

/**
 * Card IDs with their column span, in the given order. Sleep is always wide. A narrow card without a
 * narrow neighbor to share its row becomes wide as well, so the grid never has a hole.
 */
fun bentoSpans(ids: List<String>): List<Pair<String, Int>> = buildList {
    var i = 0
    while (i < ids.size) {
        val next = ids.getOrNull(i + 1)
        if (ids[i] != TodayCards.SLEEP && next != null && next != TodayCards.SLEEP) {
            add(ids[i] to 1)
            add(next to 1)
            i += 2
        } else {
            add(ids[i] to BENTO_COLUMNS)
            i += 1
        }
    }
}
