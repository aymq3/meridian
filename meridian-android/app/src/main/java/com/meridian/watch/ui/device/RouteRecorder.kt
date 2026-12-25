package com.meridian.watch.ui.device

import com.meridian.watch.data.export.GpxExporter
import com.meridian.watch.data.export.GpxPoint
import kotlin.math.max

/**
 * Builds a route from raw position fixes and leaves out those that would falsify the distance. Free of
 * Android classes, so that it runs in unit tests.
 */
internal class RouteRecorder {
    /** One list for each stretch between pauses. The lists are never changed after they were handed out. */
    var segments: List<List<GpxPoint>> = emptyList()
        private set
    var distanceMeters = 0.0
        private set
    private var lastGpsMs: Long? = null

    /** The way covered during a pause does not count, so call this at the start and after each pause. */
    fun startSegment() {
        if (segments.lastOrNull()?.isEmpty() != true) segments = segments + listOf(emptyList())
    }

    /** Returns whether [point] became part of the route. [accuracyMeters] is the radius Android reports. */
    fun add(point: GpxPoint, accuracyMeters: Float, isGps: Boolean): Boolean {
        val segment = segments.lastOrNull() ?: return false
        if (!(accuracyMeters <= MAX_ACCURACY_METERS)) return false
        val gpsMs = lastGpsMs
        // Mixing both sources would zigzag between their different errors.
        if (!isGps && gpsMs != null && point.timeMs - gpsMs < GPS_PRIORITY_MS) return false
        if (isGps) lastGpsMs = point.timeMs

        val last = segment.lastOrNull()
        if (last != null) {
            val seconds = (point.timeMs - last.timeMs) / 1000.0
            val moved = GpxExporter.haversineMeters(last, point)
            // Standing still, fixes wander within their accuracy, which would add up.
            if (seconds <= 0 || moved < max(MIN_STEP_METERS, accuracyMeters / 2.0)) return false
            if (moved / seconds > MAX_SPEED_METERS_PER_SEC) return false
            distanceMeters += moved
        }
        segments = segments.dropLast(1) + listOf(segment + point)
        return true
    }

    /** Seconds per kilometer over the last half minute, or null while (almost) standing still. */
    fun currentPaceSecPerKm(nowMs: Long): Double? {
        val recent = segments.lastOrNull().orEmpty().takeLastWhile { it.timeMs >= nowMs - PACE_WINDOW_MS }
        if (recent.size < 2) return null
        return paceSecPerKm(GpxExporter.distanceMeters(recent), (nowMs - recent.first().timeMs) / 1000.0)
    }

    companion object {
        const val MAX_ACCURACY_METERS = 35f
        private const val MIN_STEP_METERS = 3.0
        private const val MAX_SPEED_METERS_PER_SEC = 40.0
        private const val GPS_PRIORITY_MS = 10_000L
        private const val PACE_WINDOW_MS = 30_000L
        private const val MAX_PACE_SEC_PER_KM = 3600.0

        /** Null if the distance is too short for a meaningful pace. */
        fun paceSecPerKm(meters: Double, seconds: Double): Double? =
            if (meters <= 0 || seconds <= 0) null
            else (seconds / meters * 1000).takeIf { it <= MAX_PACE_SEC_PER_KM }
    }
}
