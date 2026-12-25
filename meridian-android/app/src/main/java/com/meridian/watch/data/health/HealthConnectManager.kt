package com.meridian.watch.data.health

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Percentage
import com.meridian.watch.data.db.SleepSession
import com.meridian.watch.data.db.SpO2Record
import com.meridian.watch.data.db.StepRecord
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.reflect.KClass
import kotlinx.coroutines.CancellationException
import com.meridian.watch.data.db.HeartRateRecord as HeartRateEntity

enum class HealthConnectAvailability { AVAILABLE, NOT_INSTALLED, UPDATE_REQUIRED }

enum class HealthDataType(recordType: KClass<out Record>) {
    STEPS(StepsRecord::class),
    HEART_RATE(HeartRateRecord::class),
    SLEEP(SleepSessionRecord::class),
    SPO2(OxygenSaturationRecord::class);

    val writePermission: String = HealthPermission.getWritePermission(recordType)
}

sealed interface HealthWriteResult {
    /** [skipped] counts rows left out because they are empty, implausible or dated in the future. */
    data class Success(val written: Int, val skipped: Int) : HealthWriteResult
    data object Unavailable : HealthWriteResult
    data object PermissionMissing : HealthWriteResult
    data class Failure(val cause: Exception) : HealthWriteResult
}

/**
 * Writes watch data to Health Connect. No method throws when Health Connect is missing, outdated or
 * not permitted, which is common on Android 13 and lower where it is a separate app.
 *
 * Every record has a client record ID derived from its timestamp, so writing the same data again
 * updates it in place. Gaps in the source data are never filled in.
 */
class HealthConnectManager(context: Context) {
    private val appContext = context.applicationContext

    val requiredPermissions: Set<String> = HealthDataType.entries.mapTo(linkedSetOf()) { it.writePermission }

    fun availability(): HealthConnectAvailability {
        val status = try {
            HealthConnectClient.getSdkStatus(appContext)
        } catch (_: RuntimeException) {
            HealthConnectClient.SDK_UNAVAILABLE
        }
        return when (status) {
            HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthConnectAvailability.UPDATE_REQUIRED
            else -> HealthConnectAvailability.NOT_INSTALLED
        }
    }

    /** Contract for requesting [requiredPermissions]; launch it only while [availability] is AVAILABLE. */
    fun permissionRequestContract(): ActivityResultContract<Set<String>, Set<String>> =
        PermissionController.createRequestPermissionResultContract()

    /** Opens the store page for installing or updating Health Connect on Android 13 and lower. */
    fun installIntent(): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PROVIDER_PACKAGE"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Returns the data types that may be written; empty if Health Connect cannot be reached. */
    suspend fun grantedTypes(): Set<HealthDataType> {
        val client = clientOrNull() ?: return emptySet()
        return try {
            client.grantedTypes()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptySet()
        }
    }

    suspend fun isGranted(type: HealthDataType): Boolean = type in grantedTypes()

    /**
     * Each row covers up to [sampleWindow] before its timestamp. The interval is shortened if the
     * previous row falls inside it, so steps never overlap.
     */
    suspend fun writeSteps(
        records: List<StepRecord>,
        sampleWindow: Duration = DEFAULT_STEP_WINDOW,
    ): HealthWriteResult {
        require(!sampleWindow.isNegative && !sampleWindow.isZero) { "Sample window must be positive" }
        return write(HealthDataType.STEPS, records.size) { now ->
            var previousEnd = Instant.MIN
            records.distinctBy { it.timestampMs }.sortedBy { it.timestampMs }.mapNotNull { row ->
                val end = Instant.ofEpochMilli(row.timestampMs)
                val start = maxOf(end - sampleWindow, previousEnd)
                previousEnd = end
                if (row.steps !in 1..MAX_STEPS || end > now) return@mapNotNull null
                StepsRecord(
                    startTime = start,
                    startZoneOffset = offsetAt(start),
                    endTime = end,
                    endZoneOffset = offsetAt(end),
                    count = row.steps.toLong(),
                    metadata = metadata("steps", row.timestampMs, version = row.steps.toLong()),
                )
            }
        }
    }

    suspend fun writeHeartRate(records: List<HeartRateEntity>): HealthWriteResult =
        write(HealthDataType.HEART_RATE, records.size) { now ->
            records.distinctBy { it.timestampMs }.mapNotNull { row ->
                val time = Instant.ofEpochMilli(row.timestampMs)
                // Heart rate is an interval type, so a single reading gets the shortest valid interval.
                val end = time.plusMillis(1)
                if (row.bpm !in 1..MAX_BPM || end > now) return@mapNotNull null
                HeartRateRecord(
                    startTime = time,
                    startZoneOffset = offsetAt(time),
                    endTime = end,
                    endZoneOffset = offsetAt(end),
                    samples = listOf(HeartRateRecord.Sample(time = time, beatsPerMinute = row.bpm.toLong())),
                    metadata = metadata("heart-rate", row.timestampMs),
                )
            }
        }

    /**
     * Writes sessions without a stage timeline: the watch reports stage totals only, and placing them
     * on a timeline would be made-up data. The totals are kept in the session notes.
     */
    suspend fun writeSleep(sessions: List<SleepSession>): HealthWriteResult =
        write(HealthDataType.SLEEP, sessions.size) { now ->
            sessions.distinctBy { it.startMs }.mapNotNull { row ->
                val start = Instant.ofEpochMilli(row.startMs)
                val end = Instant.ofEpochMilli(row.endMs)
                if (start >= end || end > now) return@mapNotNull null
                SleepSessionRecord(
                    startTime = start,
                    startZoneOffset = offsetAt(start),
                    endTime = end,
                    endZoneOffset = offsetAt(end),
                    notes = "Deep ${row.deepMinutes} min, light ${row.lightMinutes} min, " +
                        "REM ${row.remMinutes} min, awake ${row.awakeMinutes} min",
                    metadata = metadata("sleep", row.startMs, version = row.endMs),
                )
            }
        }

    suspend fun writeSpO2(records: List<SpO2Record>): HealthWriteResult =
        write(HealthDataType.SPO2, records.size) { now ->
            records.distinctBy { it.timestampMs }.mapNotNull { row ->
                val time = Instant.ofEpochMilli(row.timestampMs)
                if (row.percent !in 1..100 || time > now) return@mapNotNull null
                OxygenSaturationRecord(
                    time = time,
                    zoneOffset = offsetAt(time),
                    percentage = Percentage(row.percent.toDouble()),
                    metadata = metadata("spo2", row.timestampMs),
                )
            }
        }

    private suspend fun write(
        type: HealthDataType,
        inputCount: Int,
        buildRecords: (now: Instant) -> List<Record>,
    ): HealthWriteResult {
        val client = clientOrNull() ?: return HealthWriteResult.Unavailable
        return try {
            if (type !in client.grantedTypes()) return HealthWriteResult.PermissionMissing
            val records = buildRecords(Instant.now())
            records.chunked(MAX_RECORDS_PER_INSERT).forEach { client.insertRecords(it) }
            HealthWriteResult.Success(written = records.size, skipped = inputCount - records.size)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            HealthWriteResult.PermissionMissing
        } catch (e: Exception) {
            HealthWriteResult.Failure(e)
        }
    }

    private fun clientOrNull(): HealthConnectClient? {
        if (availability() != HealthConnectAvailability.AVAILABLE) return null
        return try {
            HealthConnectClient.getOrCreate(appContext)
        } catch (_: RuntimeException) {
            null
        }
    }

    private suspend fun HealthConnectClient.grantedTypes(): Set<HealthDataType> {
        val granted = permissionController.getGrantedPermissions()
        return HealthDataType.entries.filterTo(mutableSetOf()) { it.writePermission in granted }
    }

    /** When the ID already exists, a higher [version] makes Health Connect replace the stored record. */
    private fun metadata(kind: String, timestampMs: Long, version: Long = 0): Metadata = Metadata(
        clientRecordId = "meridian-$kind-$timestampMs",
        clientRecordVersion = version,
        device = Device(type = Device.TYPE_WATCH),
        recordingMethod = Metadata.RECORDING_METHOD_AUTOMATICALLY_RECORDED,
    )

    private fun offsetAt(instant: Instant): ZoneOffset = ZoneId.systemDefault().rules.getOffset(instant)

    companion object {
        const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"
        val DEFAULT_STEP_WINDOW: Duration = Duration.ofMinutes(1)

        private const val MAX_RECORDS_PER_INSERT = 500
        private const val MAX_STEPS = 1_000_000
        private const val MAX_BPM = 300
    }
}
