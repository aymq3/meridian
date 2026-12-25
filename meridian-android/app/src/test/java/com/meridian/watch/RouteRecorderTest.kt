package com.meridian.watch

import com.meridian.watch.data.export.GpxPoint
import com.meridian.watch.ui.device.RouteRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteRecorderTest {
    private val recorder = RouteRecorder().apply { startSegment() }

    /** A fix [meters] north of the equator. */
    private fun fix(meters: Double, second: Int, accuracy: Float = 5f, isGps: Boolean = true) =
        recorder.add(GpxPoint(meters / 111_195.08, 0.0, second * 1000L), accuracy, isGps)

    @Test
    fun ignoresInaccurateFixesJitterAndJumps() {
        assertFalse(fix(0.0, 0, accuracy = 36f))
        assertFalse(fix(0.0, 0, accuracy = Float.NaN))
        assertTrue(fix(0.0, 1, accuracy = 35f))
        assertFalse("within the noise", fix(2.0, 2))
        assertFalse("too fast", fix(500.0, 3))
        assertFalse("older than the last one", fix(10.0, 0))
        assertTrue(fix(10.0, 4))
        assertEquals(10.0, recorder.distanceMeters, 0.01)
    }

    @Test
    fun usesNetworkFixesOnlyWithoutGps() {
        assertTrue(fix(0.0, 0))
        assertFalse(fix(20.0, 5, isGps = false))
        assertTrue(fix(20.0, 10, isGps = false))
    }

    @Test
    fun doesNotCountTheWayDuringAPause() {
        fix(0.0, 0)
        fix(10.0, 5)
        recorder.startSegment()
        recorder.startSegment()
        fix(500.0, 100)
        fix(510.0, 105)
        assertEquals(20.0, recorder.distanceMeters, 0.01)
        assertEquals(listOf(2, 2), recorder.segments.map { it.size })
    }

    @Test
    fun measuresPace() {
        assertNull(recorder.currentPaceSecPerKm(0))
        for (second in 0..60 step 5) fix(second * 4.0, second)
        assertEquals(250.0, recorder.currentPaceSecPerKm(60_000)!!, 0.1)
        assertNull("standing still", recorder.currentPaceSecPerKm(90_000))
        assertEquals(300.0, RouteRecorder.paceSecPerKm(1000.0, 300.0)!!, 0.0)
        assertNull(RouteRecorder.paceSecPerKm(0.0, 300.0))
    }
}
