package com.meridian.watch.ble

import android.util.Log
import com.meridian.watch.data.db.HeartRateRecord
import com.meridian.watch.data.db.MeridianDatabase
import com.meridian.watch.data.db.SleepSession
import com.meridian.watch.data.db.SpO2Record
import com.meridian.watch.data.db.StepRecord
import com.meridian.watch.data.db.StressRecord
import com.meridian.watch.data.db.WorkoutSession

/**
 * Copies health history from the watch into the database.
 *
 * Firmware differs in which of three history formats it answers, so each reading tries them in turn
 * until one has records. The per-record format comes first because the vendor app uses it on this
 * watch. Records are never deleted from the watch; unique timestamps in the database make repeated
 * syncs harmless.
 */
internal class HealthHistorySync(private val driver: Kw333Driver, private val database: MeridianDatabase) {
    /** Formats the watch did not answer, which are not tried again in this sync to save waiting. */
    private val unanswered = mutableSetOf<Format>()

    private enum class Format(val label: String) {
        RECORDS("single records (5x)"), RANGE("time range (BE)"), PACKED("packed (BD)")
    }

    private class Source<T>(val format: Format, val read: suspend () -> List<T>)

    suspend fun sync(nowMs: Long = System.currentTimeMillis()) {
        val counts = attempt("history counts") { driver.getHistoryCounts() }
        Log.i(TAG, "Watch reports $counts")
        val hrv = counts?.hrv?.let { count -> attempt("HRV records") { driver.getHrvRecords(count) } }.orEmpty()
        val endSeconds = nowMs / 1000
        val startSeconds = endSeconds - RANGE_SECONDS
        fun isPlausible(timestampMs: Long) = isPlausible(timestampMs, nowMs)

        firstNonEmpty(
            "heart rate",
            Source(Format.RECORDS) { driver.getHeartRates(counts?.heartRate ?: 0) },
            Source(Format.RANGE) { driver.getHeartRatesBetween(startSeconds, endSeconds) },
            Source(Format.PACKED) { driver.getPackedHeartRates() },
        ).filter { isPlausible(it.timestampMs) && it.value in 1..MAX_BPM }
            .map { HeartRateRecord(timestampMs = it.timestampMs, bpm = it.value) }
            .let { if (it.isNotEmpty()) database.heartRateDao().insertAll(it) }

        firstNonEmpty(
            "steps",
            Source(Format.RECORDS) { driver.getSteps(counts?.steps ?: 0) },
            Source(Format.RANGE) { driver.getStepsBetween(startSeconds, endSeconds) },
            Source(Format.PACKED) { driver.getPackedSteps() },
        ).filter { isPlausible(it.timestampMs) }
            .map { StepRecord(0, it.timestampMs, it.steps, it.caloriesKcal, it.distanceMeters) }
            .let { if (it.isNotEmpty()) database.stepDao().insertAll(it) }

        firstNonEmpty(
            "sleep",
            Source(Format.RECORDS) { driver.getSleepPoints(counts?.sleep ?: 0) },
            Source(Format.RANGE) { driver.getSleepPointsBetween(startSeconds, endSeconds) },
            Source(Format.PACKED) { driver.getPackedSleepPoints() },
        ).filter { isPlausible(it.timestampMs) }
            .let(SleepAssembler::assemble)
            .let { if (it.isNotEmpty()) database.sleepDao().insertAll(it) }

        firstNonEmpty(
            "SpO2",
            // Records without a reading hold 0, which must not keep the other formats from being tried.
            Source(Format.RECORDS) { hrv.toReadings { it.spO2 } },
            Source(Format.RANGE) { driver.getSpO2Between(startSeconds, endSeconds) },
            Source(Format.PACKED) { driver.getPackedSpO2() },
        ).filter { isPlausible(it.timestampMs) && it.value in 1..100 }
            .map { SpO2Record(timestampMs = it.timestampMs, percent = it.value) }
            .let { if (it.isNotEmpty()) database.spO2Dao().insertAll(it) }

        firstNonEmpty(
            "stress",
            Source(Format.RECORDS) { hrv.toReadings { it.stress } },
            Source(Format.RANGE) { driver.getStressBetween(startSeconds, endSeconds) },
            Source(Format.PACKED) { driver.getPackedStress() },
        ).filter { isPlausible(it.timestampMs) && it.value in 1..100 }
            .map { StressRecord(timestampMs = it.timestampMs, score = it.value) }
            .let { if (it.isNotEmpty()) database.stressDao().insertAll(it) }

        attempt("workouts") { syncWorkouts(nowMs) }
    }

    /**
     * Stores finished workouts and returns how many were new. Workouts stored earlier are left alone,
     * because the user may have added notes to them.
     */
    suspend fun syncWorkouts(nowMs: Long = System.currentTimeMillis()): Int {
        val workouts = driver.getWorkouts(driver.getWorkoutCount())
        Log.i(TAG, "workouts: ${workouts.size} records")
        val sessions = workouts.filter { isPlausible(it.startMs, nowMs) && it.durationSec > 0 }.map { it.toSession() }
        if (sessions.isEmpty()) return 0
        return database.workoutDao().insertNew(sessions).count { it != -1L }
    }

    private fun isPlausible(timestampMs: Long, nowMs: Long) =
        timestampMs in MIN_TIMESTAMP_MS..(nowMs + CLOCK_TOLERANCE_MS)

    private fun List<HrvRecord>.toReadings(value: (HrvRecord) -> Int?): List<TimedValue> =
        mapNotNull { record -> value(record)?.takeIf { it > 0 }?.let { TimedValue(record.timestampMs, it) } }

    private suspend fun <T> firstNonEmpty(name: String, vararg sources: Source<T>): List<T> {
        for (source in sources) {
            if (source.format in unanswered) continue
            val records = attempt("$name as ${source.format.label}", source.format, source.read) ?: continue
            Log.i(TAG, "$name as ${source.format.label}: ${records.size} records")
            if (records.isNotEmpty()) return records
        }
        return emptyList()
    }

    /** Unsupported requests are expected here; a lost connection still propagates. */
    private suspend fun <T> attempt(name: String, format: Format? = null, block: suspend () -> T): T? = try {
        block()
    } catch (e: WatchProtocolException) {
        Log.i(TAG, "No $name from watch: ${e.message}")
        // Each kind of single record has its own command, so one failure says nothing about the others.
        if (e is WatchTimeoutException && format != null && format != Format.RECORDS) unanswered += format
        null
    }

    private companion object {
        const val TAG = "HealthHistorySync"
        const val MIN_TIMESTAMP_MS = 1_577_836_800_000L // 2020-01-01; earlier means an unset watch clock
        const val CLOCK_TOLERANCE_MS = 5 * 60_000L
        const val RANGE_SECONDS = 7 * 24 * 3600L
        const val MAX_BPM = 250
    }
}

internal fun WatchWorkout.toSession() = WorkoutSession(
    startMs = startMs,
    durationSec = durationSec,
    sportType = type,
    sportName = WorkoutTypes.name(type),
    steps = steps,
    caloriesKcal = caloriesKcal,
    distanceMeters = distanceMeters,
    avgHr = averageBpm,
    maxHr = maxBpm,
)

/** Turns the watch's sleep state changes into sessions. Each state lasts until the next point. */
internal object SleepAssembler {
    private const val DEEP = 0
    private const val LIGHT = 1
    private const val AWAKE = 2
    private const val REM = 5
    private const val ENTER = 16
    private const val EXIT = 17
    private const val MAX_GAP_MS = 4 * 3_600_000L

    fun assemble(points: List<SleepPoint>): List<SleepSession> {
        val sessions = mutableListOf<SleepSession>()
        val durations = mutableMapOf<Int, Long>()
        var start: Long? = null
        var previous: SleepPoint? = null

        fun close(endMs: Long) {
            val startMs = start ?: return
            fun minutes(vararg states: Int) = (states.sumOf { durations[it] ?: 0L } / 60_000).toInt()
            val session = SleepSession(
                startMs = startMs,
                endMs = endMs,
                deepMinutes = minutes(DEEP),
                // The stage right after falling asleep is unnamed until the next point; count it as light.
                lightMinutes = minutes(LIGHT, ENTER),
                remMinutes = minutes(REM),
                awakeMinutes = minutes(AWAKE),
            )
            if (session.deepMinutes + session.lightMinutes + session.remMinutes > 0) sessions += session
            start = null
            durations.clear()
        }

        val relevant = setOf(DEEP, LIGHT, AWAKE, REM, ENTER, EXIT)
        for (point in points.filter { it.state in relevant }.sortedBy { it.timestampMs }) {
            val last = previous
            if (start != null && last != null) {
                val elapsed = point.timestampMs - last.timestampMs
                if (elapsed > MAX_GAP_MS) {
                    close(last.timestampMs)
                } else {
                    durations[last.state] = (durations[last.state] ?: 0L) + elapsed
                }
            }
            when {
                point.state == EXIT -> close(point.timestampMs)
                start == null && point.state != AWAKE -> start = point.timestampMs
            }
            previous = point
        }
        previous?.let { close(it.timestampMs) }
        return sessions
    }
}
