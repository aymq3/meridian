package com.meridian.watch.ui.device

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meridian.watch.MeridianApp
import com.meridian.watch.data.export.ExportData
import com.meridian.watch.data.export.ExportRange
import com.meridian.watch.data.health.HealthConnectAvailability
import com.meridian.watch.data.health.HealthDataType
import com.meridian.watch.data.health.HealthWriteResult
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HealthConnectState(
    val availability: HealthConnectAvailability = HealthConnectAvailability.NOT_INSTALLED,
    val granted: Set<HealthDataType> = emptySet(),
)

enum class ExportPeriod(val label: String, val days: Long?) {
    WEEK("7 days", 7), MONTH("30 days", 30), ALL("All", null);

    fun toRange(nowMs: Long): ExportRange =
        if (days == null) ExportRange.ALL else ExportRange(nowMs - Duration.ofDays(days).toMillis(), Long.MAX_VALUE)
}

/** Health Connect and file export. */
class DataViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeridianApp
    private val database = app.database
    private val healthConnect = app.healthConnect

    private val _health = MutableStateFlow(HealthConnectState())
    val health: StateFlow<HealthConnectState> = _health.asStateFlow()

    private val _isHealthSyncing = MutableStateFlow(false)
    val isHealthSyncing: StateFlow<Boolean> = _isHealthSyncing.asStateFlow()

    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    val healthPermissions: Set<String> get() = healthConnect.requiredPermissions
    fun healthPermissionContract() = healthConnect.permissionRequestContract()
    fun healthInstallIntent() = healthConnect.installIntent()

    fun refreshHealthConnect() {
        viewModelScope.launch {
            val availability = withContext(Dispatchers.IO) { healthConnect.availability() }
            _health.value = HealthConnectState(availability, healthConnect.grantedTypes())
        }
    }

    /** Writes the last 30 days. Records keep their IDs, so repeating this creates no duplicates. */
    fun syncToHealthConnect() {
        if (!_isHealthSyncing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val range = ExportPeriod.MONTH.toRange(System.currentTimeMillis())
                val start = range.startMs
                val end = range.endExclusiveMs
                val granted = healthConnect.grantedTypes()
                val results = HealthDataType.entries.filter { it in granted }.associateWith { type ->
                    when (type) {
                        HealthDataType.STEPS -> healthConnect.writeSteps(database.stepDao().getRange(start, end))
                        HealthDataType.HEART_RATE ->
                            healthConnect.writeHeartRate(database.heartRateDao().getRange(start, end))
                        HealthDataType.SLEEP -> healthConnect.writeSleep(database.sleepDao().getRange(start, end))
                        HealthDataType.SPO2 -> healthConnect.writeSpO2(database.spO2Dao().getRange(start, end))
                    }
                }
                showMessage(describe(results))
            } finally {
                _isHealthSyncing.value = false
            }
            refreshHealthConnect()
        }
    }

    private fun describe(results: Map<HealthDataType, HealthWriteResult>): String {
        if (results.isEmpty()) return "Health Connect access has not been granted"
        val written = results.values.filterIsInstance<HealthWriteResult.Success>().sumOf { it.written }
        val failed = results.filterValues { it !is HealthWriteResult.Success }.keys
        return if (failed.isEmpty()) {
            "Wrote $written records to Health Connect"
        } else {
            "Wrote $written records. Failed: ${failed.joinToString { it.displayName }}"
        }
    }

    fun exportCsv(target: Uri, period: ExportPeriod) = export(target, period) { data, range ->
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            app.dataExporter.toCsvFiles(data, range).forEach { (name, csv) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(csv.toByteArray())
                zip.closeEntry()
            }
        }
        bytes.toByteArray()
    }

    fun exportJson(target: Uri, period: ExportPeriod) = export(target, period) { data, range ->
        app.dataExporter.toJson(data, range).toString(2).toByteArray()
    }

    private fun export(target: Uri, period: ExportPeriod, encode: (ExportData, ExportRange) -> ByteArray) {
        if (!_isExporting.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val range = period.toRange(System.currentTimeMillis())
                withContext(Dispatchers.IO) {
                    val bytes = encode(loadExportData(range), range)
                    val stream = app.contentResolver.openOutputStream(target, "wt")
                        ?: throw IOException("The file could not be opened")
                    stream.use { it.write(bytes) }
                }
                showMessage("Export saved")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Storage providers are other apps and may throw anything.
                showMessage("Export failed: ${e.message}")
            } finally {
                _isExporting.value = false
            }
        }
    }

    private suspend fun loadExportData(range: ExportRange): ExportData {
        val start = range.startMs
        val end = range.endExclusiveMs
        return ExportData(
            battery = database.batteryDao().getRange(start, end),
            steps = database.stepDao().getRange(start, end),
            heartRate = database.heartRateDao().getRange(start, end),
            sleep = database.sleepDao().getRange(start, end),
            spO2 = database.spO2Dao().getRange(start, end),
            notifications = database.notificationLogDao().getRange(start, end),
        )
    }

    private fun showMessage(text: String) {
        messageChannel.trySend(text)
    }
}

val HealthDataType.displayName: String
    get() = when (this) {
        HealthDataType.STEPS -> "Steps"
        HealthDataType.HEART_RATE -> "Heart rate"
        HealthDataType.SLEEP -> "Sleep"
        HealthDataType.SPO2 -> "SpO2"
    }
