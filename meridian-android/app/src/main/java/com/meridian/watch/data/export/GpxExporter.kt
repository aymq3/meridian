package com.meridian.watch.data.export

import java.time.Instant
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One position of a recorded route, in WGS 84 degrees. */
data class GpxPoint(
    val latitude: Double,
    val longitude: Double,
    val timeMs: Long,
    val elevationMeters: Double? = null,
)

/** Writes routes as GPX 1.1 and measures them. Free of Android classes, so that it runs in unit tests. */
object GpxExporter {
    private const val EARTH_RADIUS_METERS = 6_371_008.8

    /**
     * One track with a segment for each part of [segments] that has points. A pause starts a new segment,
     * so that other apps do not draw a line across it. [sport] becomes the type of the track.
     */
    fun toGpx(name: String, sport: String, segments: List<List<GpxPoint>>): String = buildString {
        val parts = segments.filter { it.isNotEmpty() }
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine(
            """<gpx version="1.1" creator="Meridian" xmlns="http://www.topografix.com/GPX/1/1" """ +
                """xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" """ +
                """xsi:schemaLocation="http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd">""",
        )
        // The schema fixes the order of all child elements.
        appendLine("  <metadata>")
        appendLine("    <name>${escapeXml(name)}</name>")
        parts.firstOrNull()?.let { appendLine("    <time>${iso(it.first().timeMs)}</time>") }
        appendLine("  </metadata>")
        appendLine("  <trk>")
        appendLine("    <name>${escapeXml(name)}</name>")
        appendLine("    <type>${escapeXml(sport)}</type>")
        parts.forEach { points ->
            appendLine("    <trkseg>")
            points.forEach { appendPoint(it) }
            appendLine("    </trkseg>")
        }
        appendLine("  </trk>")
        appendLine("</gpx>")
    }

    private fun StringBuilder.appendPoint(point: GpxPoint) {
        append("      <trkpt lat=\"${decimal(point.latitude, 7)}\" lon=\"${decimal(point.longitude, 7)}\">")
        point.elevationMeters?.takeIf { it.isFinite() }?.let { append("<ele>${decimal(it, 1)}</ele>") }
        appendLine("<time>${iso(point.timeMs)}</time></trkpt>")
    }

    /** Great-circle distance by the haversine formula. */
    fun haversineMeters(from: GpxPoint, to: GpxPoint): Double {
        val lat1 = Math.toRadians(from.latitude)
        val lat2 = Math.toRadians(to.latitude)
        val dLon = Math.toRadians(to.longitude - from.longitude)
        val h = sin((lat2 - lat1) / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        // Rounding can lift h slightly above 1 for opposite points.
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(min(1.0, h)))
    }

    /** Length of the path through [points]. */
    fun distanceMeters(points: List<GpxPoint>): Double =
        points.zipWithNext().sumOf { (from, to) -> haversineMeters(from, to) }

    /** Leaves out characters that XML 1.0 does not allow, not even escaped. */
    private fun escapeXml(text: String): String = buildString {
        text.forEach {
            when {
                it == '&' -> append("&amp;")
                it == '<' -> append("&lt;")
                it == '>' -> append("&gt;")
                it >= ' ' || it == '\t' || it == '\n' -> append(it)
            }
        }
    }

    /** Always with a decimal point, whatever the phone's language is. */
    private fun decimal(value: Double, digits: Int): String = String.format(Locale.ROOT, "%.${digits}f", value)

    private fun iso(timeMs: Long): String = Instant.ofEpochMilli(timeMs).toString()
}
