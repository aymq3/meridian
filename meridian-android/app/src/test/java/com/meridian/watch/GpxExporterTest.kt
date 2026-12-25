package com.meridian.watch

import com.meridian.watch.data.export.GpxExporter
import com.meridian.watch.data.export.GpxPoint
import java.time.Instant
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class GpxExporterTest {
    private val gpxNamespace = "http://www.topografix.com/GPX/1/1"
    private val startMs = Instant.parse("2026-05-01T06:30:00Z").toEpochMilli()

    private fun parse(xml: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml.byteInputStream()).documentElement

    private fun Element.all(name: String): List<Element> =
        getElementsByTagNameNS(gpxNamespace, name).let { nodes -> List(nodes.length) { nodes.item(it) as Element } }

    private fun Element.childNames(): List<String> =
        List(childNodes.length) { childNodes.item(it) }.filterIsInstance<Element>().map { it.localName }

    @Test
    fun writesGpx11WithOneSegmentPerStretch() {
        val gpx = parse(
            GpxExporter.toGpx(
                "Run", "Outdoor running",
                listOf(
                    listOf(GpxPoint(52.5, 13.4, startMs, 34.56), GpxPoint(52.501, 13.401, startMs + 5_000)),
                    emptyList(),
                    listOf(GpxPoint(-33.8688, -151.2093, startMs + 60_500)),
                ),
            ),
        )
        assertEquals("gpx", gpx.localName)
        assertEquals(gpxNamespace, gpx.namespaceURI)
        assertEquals("1.1", gpx.getAttribute("version"))
        assertEquals("Meridian", gpx.getAttribute("creator"))
        // The schema requires this order.
        assertEquals(listOf("metadata", "trk"), gpx.childNames())
        assertEquals(listOf("name", "time"), gpx.all("metadata").single().childNames())
        assertEquals(listOf("name", "type", "trkseg", "trkseg"), gpx.all("trk").single().childNames())
        assertEquals(listOf(2, 1), gpx.all("trkseg").map { it.all("trkpt").size })

        val points = gpx.all("trkpt")
        assertEquals("52.5000000", points[0].getAttribute("lat"))
        assertEquals("13.4000000", points[0].getAttribute("lon"))
        assertEquals(listOf("ele", "time"), points[0].childNames())
        assertEquals("34.6", points[0].all("ele").single().textContent)
        assertEquals("2026-05-01T06:30:00Z", points[0].all("time").single().textContent)
        assertEquals(listOf("time"), points[1].childNames())
        assertEquals("-151.2093000", points[2].getAttribute("lon"))
        assertEquals("2026-05-01T06:31:00.500Z", points[2].all("time").single().textContent)
    }

    @Test
    fun escapesNames() {
        val name = "Tom & \"Jo\" <5 km>"
        val gpx = parse(GpxExporter.toGpx("$name\u0000", "Run", listOf(listOf(GpxPoint(0.0, 0.0, startMs)))))
        assertEquals(listOf(name, name), gpx.all("name").map { it.textContent })
    }

    @Test
    fun writesDecimalPointsInEveryLanguage() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            val xml = GpxExporter.toGpx("Run", "Run", listOf(listOf(GpxPoint(1.5, 2.5, startMs, 3.5))))
            assertTrue(xml, "lat=\"1.5000000\" lon=\"2.5000000\"" in xml && "<ele>3.5</ele>" in xml)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun measuresDistances() {
        fun at(latitude: Double, longitude: Double) = GpxPoint(latitude, longitude, 0)
        val berlin = at(52.5200, 13.4050)
        val paris = at(48.8566, 2.3522)
        assertEquals(0.0, GpxExporter.haversineMeters(berlin, berlin), 0.0)
        assertEquals(111_195.0, GpxExporter.haversineMeters(at(0.0, 0.0), at(1.0, 0.0)), 1.0)
        assertEquals(877_460.0, GpxExporter.haversineMeters(berlin, paris), 1_000.0)
        // Across the date line, not around the world.
        assertEquals(22_239.0, GpxExporter.haversineMeters(at(0.0, 179.9), at(0.0, -179.9)), 1.0)
        assertEquals(20_015_115.0, GpxExporter.haversineMeters(at(0.0, 0.0), at(0.0, 180.0)), 10.0)

        assertEquals(222_390.0, GpxExporter.distanceMeters(listOf(at(0.0, 0.0), at(1.0, 0.0), at(0.0, 0.0))), 2.0)
        assertEquals(0.0, GpxExporter.distanceMeters(listOf(berlin)), 0.0)
    }
}
