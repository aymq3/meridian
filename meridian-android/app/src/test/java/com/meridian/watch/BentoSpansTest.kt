package com.meridian.watch

import com.meridian.watch.data.prefs.TodayCards
import com.meridian.watch.ui.today.BENTO_COLUMNS
import com.meridian.watch.ui.today.bentoSpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BentoSpansTest {
    @Test
    fun defaultOrder() {
        assertEquals(
            listOf(
                TodayCards.STEPS to 1, TodayCards.HEART_RATE to 1,
                TodayCards.SLEEP to 2,
                TodayCards.SPO2 to 1, TodayCards.BATTERY_HISTORY to 1,
            ),
            bentoSpans(TodayCards.ALL),
        )
    }

    @Test
    fun everySelectionAndOrderFillsEachRow() {
        orders(TodayCards.ALL).forEach { ids ->
            val spans = bentoSpans(ids)
            assertEquals("Cards of $ids", ids, spans.map { it.first })
            var column = 0
            spans.forEach { (_, span) ->
                column += span
                assertTrue("Overflowing row in $spans", column <= BENTO_COLUMNS)
                if (column == BENTO_COLUMNS) column = 0
            }
            assertEquals("Hole in $spans", 0, column)
        }
    }

    /** Every ordered selection of [ids], including the empty one. */
    private fun orders(ids: List<String>): List<List<String>> =
        listOf(emptyList<String>()) + ids.flatMap { first -> orders(ids - first).map { listOf(first) + it } }
}
