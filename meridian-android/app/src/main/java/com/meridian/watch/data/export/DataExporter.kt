package com.meridian.watch.data.export

import com.meridian.watch.data.db.BatterySample
import com.meridian.watch.data.db.HeartRateRecord
import com.meridian.watch.data.db.NotificationLogEntry
import com.meridian.watch.data.db.SleepSession
import com.meridian.watch.data.db.SpO2Record
import com.meridian.watch.data.db.StepRecord
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** Half-open time range: [startMs] is included and [endExclusiveMs] is not. */
data class ExportRange(val startMs: Long, val endExclusiveMs: Long) {
    init {
        require(startMs <= endExclusiveMs) { "Range start must not be after its end" }
    }

    operator fun contains(timestampMs: Long): Boolean = timestampMs in startMs until endExclusiveMs

    companion object {
        val ALL = ExportRange(Long.MIN_VALUE, Long.MAX_VALUE)
    }
}

data class ExportData(
    val battery: List<BatterySample> = emptyList(),
    val steps: List<StepRecord> = emptyList(),
    val heartRate: List<HeartRateRecord> = emptyList(),
    val sleep: List<SleepSession> = emptyList(),
    val spO2: List<SpO2Record> = emptyList(),
    val notifications: List<NotificationLogEntry> = emptyList(),
)

/**
 * Exports watch data as CSV (RFC 4180, CRLF line endings) or JSON, oldest rows first.
 * Sleep sessions are matched against the range by wake-up time, as in the database queries.
 */
object DataExporter {
    const val SCHEMA_VERSION = 1

    private const val LINE_END = "\r\n"
    private const val FORMULA_TRIGGERS = "=+-@\t\r\n"

    fun batteryCsv(items: List<BatterySample>, range: ExportRange = ExportRange.ALL): String =
        csv(
            listOf("timestamp_ms", "timestamp_utc", "level_percent", "is_charging"),
            items.select(range) { it.timestampMs },
        ) { listOf(it.timestampMs, iso(it.timestampMs), it.levelPercent, it.isCharging) }

    fun stepsCsv(items: List<StepRecord>, range: ExportRange = ExportRange.ALL): String =
        csv(
            listOf("timestamp_ms", "timestamp_utc", "steps", "calories_kcal", "distance_meters"),
            items.select(range) { it.timestampMs },
        ) { listOf(it.timestampMs, iso(it.timestampMs), it.steps, it.caloriesKcal, it.distanceMeters) }

    fun heartRateCsv(items: List<HeartRateRecord>, range: ExportRange = ExportRange.ALL): String =
        csv(
            listOf("timestamp_ms", "timestamp_utc", "bpm"),
            items.select(range) { it.timestampMs },
        ) { listOf(it.timestampMs, iso(it.timestampMs), it.bpm) }

    fun sleepCsv(items: List<SleepSession>, range: ExportRange = ExportRange.ALL): String =
        csv(
            listOf(
                "start_ms", "start_utc", "end_ms", "end_utc",
                "deep_minutes", "light_minutes", "rem_minutes", "awake_minutes",
            ),
            items.select(range) { it.endMs },
        ) {
            listOf(
                it.startMs, iso(it.startMs), it.endMs, iso(it.endMs),
                it.deepMinutes, it.lightMinutes, it.remMinutes, it.awakeMinutes,
            )
        }

    fun spO2Csv(items: List<SpO2Record>, range: ExportRange = ExportRange.ALL): String =
        csv(
            listOf("timestamp_ms", "timestamp_utc", "percent"),
            items.select(range) { it.timestampMs },
        ) { listOf(it.timestampMs, iso(it.timestampMs), it.percent) }

    fun notificationsCsv(items: List<NotificationLogEntry>, range: ExportRange = ExportRange.ALL): String =
        csv(
            listOf(
                "timestamp_ms", "timestamp_utc", "package_name", "app_label",
                "title", "preview", "status", "reason",
            ),
            items.select(range) { it.timestampMs },
        ) {
            listOf(
                it.timestampMs, iso(it.timestampMs), it.packageName, it.appLabel,
                it.title, it.preview, it.status, it.reason,
            )
        }

    /** Returns one CSV document per data type, keyed by file name. */
    fun toCsvFiles(data: ExportData, range: ExportRange = ExportRange.ALL): Map<String, String> = linkedMapOf(
        "battery.csv" to batteryCsv(data.battery, range),
        "steps.csv" to stepsCsv(data.steps, range),
        "heart_rate.csv" to heartRateCsv(data.heartRate, range),
        "sleep.csv" to sleepCsv(data.sleep, range),
        "spo2.csv" to spO2Csv(data.spO2, range),
        "notifications.csv" to notificationsCsv(data.notifications, range),
    )

    fun toJson(
        data: ExportData,
        range: ExportRange = ExportRange.ALL,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): JSONObject = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("exportedAtMs", exportedAtMs)
        .put("battery", data.battery.select(range) { it.timestampMs }.toJsonArray {
            JSONObject()
                .put("timestampMs", it.timestampMs)
                .put("levelPercent", it.levelPercent)
                .put("isCharging", it.isCharging)
        })
        .put("steps", data.steps.select(range) { it.timestampMs }.toJsonArray {
            JSONObject()
                .put("timestampMs", it.timestampMs)
                .put("steps", it.steps)
                .put("caloriesKcal", it.caloriesKcal.orJsonNull())
                .put("distanceMeters", it.distanceMeters.orJsonNull())
        })
        .put("heartRate", data.heartRate.select(range) { it.timestampMs }.toJsonArray {
            JSONObject()
                .put("timestampMs", it.timestampMs)
                .put("bpm", it.bpm)
        })
        .put("sleep", data.sleep.select(range) { it.endMs }.toJsonArray {
            JSONObject()
                .put("startMs", it.startMs)
                .put("endMs", it.endMs)
                .put("deepMinutes", it.deepMinutes)
                .put("lightMinutes", it.lightMinutes)
                .put("remMinutes", it.remMinutes)
                .put("awakeMinutes", it.awakeMinutes)
        })
        .put("spO2", data.spO2.select(range) { it.timestampMs }.toJsonArray {
            JSONObject()
                .put("timestampMs", it.timestampMs)
                .put("percent", it.percent)
        })
        .put("notifications", data.notifications.select(range) { it.timestampMs }.toJsonArray {
            JSONObject()
                .put("timestampMs", it.timestampMs)
                .put("packageName", it.packageName)
                .put("appLabel", it.appLabel)
                .put("title", it.title)
                .put("preview", it.preview)
                .put("status", it.status)
                .put("reason", it.reason)
        })

    /**
     * Quotes a text cell where needed. Text that a spreadsheet would run as a formula gets a leading
     * apostrophe, because notification content is controlled by whoever sent it.
     */
    internal fun escapeCsvText(value: String): String {
        val firstVisible = value.trimStart(' ').firstOrNull()
        val safe = if (firstVisible != null && firstVisible in FORMULA_TRIGGERS) "'$value" else value
        val needsQuotes = safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
            safe != safe.trim()
        return if (needsQuotes) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    private fun <T> csv(header: List<String>, items: List<T>, toCells: (T) -> List<Any>): String = buildString {
        append(header.joinToString(",")).append(LINE_END)
        items.forEach { item ->
            append(toCells(item).joinToString(",", transform = ::formatCell)).append(LINE_END)
        }
    }

    private fun formatCell(cell: Any): String = when (cell) {
        is String -> escapeCsvText(cell)
        is Double -> if (cell.isFinite()) cell.toString() else ""
        else -> cell.toString()
    }

    private inline fun <T> List<T>.select(range: ExportRange, crossinline timestamp: (T) -> Long): List<T> =
        filter { timestamp(it) in range }.sortedBy { timestamp(it) }

    private inline fun <T> List<T>.toJsonArray(transform: (T) -> JSONObject): JSONArray =
        JSONArray().also { array -> forEach { array.put(transform(it)) } }

    // JSON has no NaN or infinity, and JSONObject.put throws on them.
    private fun Double.orJsonNull(): Any = if (isFinite()) this else JSONObject.NULL

    private fun iso(timestampMs: Long): String = Instant.ofEpochMilli(timestampMs).toString()
}
