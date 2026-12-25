package com.meridian.watch

import com.meridian.watch.data.db.BatterySample
import com.meridian.watch.data.db.HeartRateRecord
import com.meridian.watch.data.db.NotificationLogEntry
import com.meridian.watch.data.db.SleepSession
import com.meridian.watch.data.db.SpO2Record
import com.meridian.watch.data.db.StepRecord
import com.meridian.watch.data.export.DataExporter
import com.meridian.watch.data.export.ExportData
import com.meridian.watch.data.export.ExportRange
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DataExporterTest {
    private fun notification(title: String, preview: String = "Hi") = NotificationLogEntry(
        timestampMs = 0,
        packageName = "com.example.chat",
        appLabel = "Chat",
        title = title,
        preview = preview,
        status = "ALLOWED",
        reason = "Passed all rules",
    )

    private val fullData = ExportData(
        battery = listOf(BatterySample(timestampMs = 1000, levelPercent = 80, isCharging = true)),
        steps = listOf(StepRecord(timestampMs = 1000, steps = 120, caloriesKcal = 4.5, distanceMeters = 90.25)),
        heartRate = listOf(HeartRateRecord(timestampMs = 1000, bpm = 64)),
        sleep = listOf(
            SleepSession(
                startMs = 500, endMs = 1000,
                deepMinutes = 90, lightMinutes = 240, remMinutes = 80, awakeMinutes = 10,
            ),
        ),
        spO2 = listOf(SpO2Record(timestampMs = 1000, percent = 97)),
        notifications = listOf(notification("Alice").copy(timestampMs = 1000)),
    )

    @Test
    fun `each data type exports its columns`() {
        val time = "1000,1970-01-01T00:00:01Z"
        val expected = mapOf(
            "battery.csv" to "timestamp_ms,timestamp_utc,level_percent,is_charging\r\n$time,80,true\r\n",
            "steps.csv" to
                "timestamp_ms,timestamp_utc,steps,calories_kcal,distance_meters\r\n$time,120,4.5,90.25\r\n",
            "heart_rate.csv" to "timestamp_ms,timestamp_utc,bpm\r\n$time,64\r\n",
            "sleep.csv" to
                "start_ms,start_utc,end_ms,end_utc,deep_minutes,light_minutes,rem_minutes,awake_minutes\r\n" +
                "500,1970-01-01T00:00:00.500Z,$time,90,240,80,10\r\n",
            "spo2.csv" to "timestamp_ms,timestamp_utc,percent\r\n$time,97\r\n",
            "notifications.csv" to
                "timestamp_ms,timestamp_utc,package_name,app_label,title,preview,status,reason\r\n" +
                "$time,com.example.chat,Chat,Alice,Hi,ALLOWED,Passed all rules\r\n",
        )
        assertEquals(expected, DataExporter.toCsvFiles(fullData))
    }

    @Test
    fun `commas quotes and line breaks are quoted`() {
        val csv = DataExporter.notificationsCsv(listOf(notification("Hi, \"Bob\"", "one\ntwo\r\nthree")))
        assertTrue(csv.contains(",\"Hi, \"\"Bob\"\"\",\"one\ntwo\r\nthree\",ALLOWED,"))
    }

    @Test
    fun `plain and unicode text is left alone`() {
        for (text in listOf("", "Hello", "Grüße 👋", "a-b=c")) {
            assertEquals(text, DataExporter.escapeCsvText(text))
        }
    }

    @Test
    fun `text that looks like a formula is neutralised`() {
        assertEquals("'=1+1", DataExporter.escapeCsvText("=1+1"))
        assertEquals("'+1 555 0100", DataExporter.escapeCsvText("+1 555 0100"))
        assertEquals("'-5", DataExporter.escapeCsvText("-5"))
        assertEquals("'@SUM(A1)", DataExporter.escapeCsvText("@SUM(A1)"))
        assertEquals("'  =1+1", DataExporter.escapeCsvText("  =1+1"))
        assertEquals("\"'=A1,\"\"x\"\"\"", DataExporter.escapeCsvText("=A1,\"x\""))
    }

    @Test
    fun `negative numbers are not treated as formulas`() {
        val csv = DataExporter.batteryCsv(listOf(BatterySample(timestampMs = -1000, levelPercent = 5, isCharging = false)))
        assertTrue(csv.endsWith("\r\n-1000,1969-12-31T23:59:59Z,5,false\r\n"))
    }

    @Test
    fun `json contains every section with its values`() {
        val json = JSONObject(DataExporter.toJson(fullData, exportedAtMs = 42).toString())

        assertEquals(DataExporter.SCHEMA_VERSION, json.getInt("schemaVersion"))
        assertEquals(42L, json.getLong("exportedAtMs"))
        assertTrue(json.first("battery").getBoolean("isCharging"))
        assertEquals(80, json.first("battery").getInt("levelPercent"))
        assertEquals(120, json.first("steps").getInt("steps"))
        assertEquals(4.5, json.first("steps").getDouble("caloriesKcal"), 0.0)
        assertEquals(90.25, json.first("steps").getDouble("distanceMeters"), 0.0)
        assertEquals(64, json.first("heartRate").getInt("bpm"))
        assertEquals(500L, json.first("sleep").getLong("startMs"))
        assertEquals(1000L, json.first("sleep").getLong("endMs"))
        assertEquals(90, json.first("sleep").getInt("deepMinutes"))
        assertEquals(97, json.first("spO2").getInt("percent"))
        assertEquals("Alice", json.first("notifications").getString("title"))
        assertEquals("com.example.chat", json.first("notifications").getString("packageName"))
    }

    @Test
    fun `json keeps special characters`() {
        val title = "=\"quoted\", \\ and\nnew line"
        val json = DataExporter.toJson(ExportData(notifications = listOf(notification(title)))).toString()
        assertEquals(title, JSONObject(json).first("notifications").getString("title"))
    }

    @Test
    fun `non-finite numbers become empty cells and json nulls`() {
        val steps = listOf(
            StepRecord(timestampMs = 0, steps = 1, caloriesKcal = Double.NaN, distanceMeters = Double.POSITIVE_INFINITY),
        )
        assertTrue(DataExporter.stepsCsv(steps).endsWith(",1,,\r\n"))
        val row = DataExporter.toJson(ExportData(steps = steps)).first("steps")
        assertTrue(row.isNull("caloriesKcal"))
        assertTrue(row.isNull("distanceMeters"))
    }

    @Test
    fun `empty data gives header-only csv and empty json arrays`() {
        val files = DataExporter.toCsvFiles(ExportData())
        assertEquals(6, files.size)
        files.values.forEach { assertEquals(it.indexOf("\r\n"), it.length - 2) }

        val json = DataExporter.toJson(ExportData())
        for (section in listOf("battery", "steps", "heartRate", "sleep", "spO2", "notifications")) {
            assertEquals(section, 0, json.getJSONArray(section).length())
        }
    }

    @Test
    fun `range includes start, excludes end and sorts oldest first`() {
        val rows = listOf(300L, 200L, 100L, 99L).map { HeartRateRecord(timestampMs = it, bpm = 60) }
        val range = ExportRange(100, 300)

        val csvTimes = DataExporter.heartRateCsv(rows, range).trim().lines().drop(1).map { it.substringBefore(',') }
        assertEquals(listOf("100", "200"), csvTimes)

        val array = DataExporter.toJson(ExportData(heartRate = rows), range).getJSONArray("heartRate")
        assertEquals(listOf(100L, 200L), List(array.length()) { array.getJSONObject(it).getLong("timestampMs") })
    }

    @Test
    fun `range applies to every data type`() {
        val files = DataExporter.toCsvFiles(fullData, ExportRange(1001, 2000))
        files.values.forEach { assertEquals(1, it.trim().lines().size) }
    }

    @Test
    fun `sleep belongs to the range containing its end`() {
        assertEquals(2, DataExporter.sleepCsv(fullData.sleep, ExportRange(900, 1100)).trim().lines().size)
        assertEquals(1, DataExporter.sleepCsv(fullData.sleep, ExportRange(400, 600)).trim().lines().size)
    }

    @Test
    fun `reversed range is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { ExportRange(2, 1) }
    }

    private fun JSONObject.first(section: String): JSONObject = getJSONArray(section).getJSONObject(0)
}
