package com.meridian.watch.ui.today

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.data.db.BatterySample
import com.meridian.watch.data.db.HeartRateRecord
import com.meridian.watch.data.db.SleepSession
import com.meridian.watch.data.db.SpO2Record
import com.meridian.watch.data.prefs.UserSettings
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TodayMetrics(
    val steps: Int = 0,
    val latestHeartRate: HeartRateRecord? = null,
    val minBpm: Int? = null,
    val maxBpm: Int? = null,
    /** Today's readings, oldest first. */
    val heartRates: List<HeartRateRecord> = emptyList(),
    val sleep: SleepSession? = null,
    val spO2: SpO2Record? = null,
    /** Oldest first. */
    val battery: List<BatterySample> = emptyList(),
) {
    val batteryDaysLeft: Double? get() = estimateBatteryDays(battery)
}

/**
 * Extrapolates the current discharge to zero, or returns null without enough data. [samples] are oldest
 * first. Only samples since the last charge count, because older ones say nothing about this one.
 */
internal fun estimateBatteryDays(samples: List<BatterySample>): Double? {
    val discharge = ArrayDeque<BatterySample>()
    for (sample in samples.asReversed()) {
        val next = discharge.firstOrNull()
        // A level that rises over time means the watch was charged between two samples.
        if (sample.isCharging || (next != null && sample.levelPercent < next.levelPercent)) break
        discharge.addFirst(sample)
    }
    if (discharge.size < 2) return null
    val first = discharge.first()
    val last = discharge.last()
    val drop = first.levelPercent - last.levelPercent
    val elapsedMs = last.timestampMs - first.timestampMs
    if (drop <= 0 || elapsedMs <= 0) return null
    val msPerPercent = elapsedMs.toDouble() / drop
    return last.levelPercent * msPerPercent / Duration.ofDays(1).toMillis()
}

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeridianApp
    private val database = app.database

    val connection: StateFlow<WatchConnectionState> = MeridianBleController.connectionState

    /** Null until the stored settings are loaded. */
    val settings: StateFlow<UserSettings?> =
        app.preferences.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val today: Flow<LocalDate> = flow {
        while (true) {
            emit(LocalDate.now())
            delay(60_000)
        }
    }.distinctUntilChanged()

    val metrics: StateFlow<TodayMetrics> = today.flatMapLatest(::metricsFor)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TodayMetrics())

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    /** Whether the watch rings because of [findWatch]. */
    private val _isFinding = MutableStateFlow(false)
    val isFinding: StateFlow<Boolean> = _isFinding.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private fun metricsFor(date: LocalDate): Flow<TodayMetrics> {
        val zone = ZoneId.systemDefault()
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val batteryStart = date.minusDays(BATTERY_HISTORY_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
        val heartRate = combine(
            database.heartRateDao().observeLatest(),
            database.heartRateDao().observeRange(start, end),
        ) { latest, range -> latest to range }
        return combine(
            database.stepDao().observeTotalSteps(start, end),
            heartRate,
            database.sleepDao().observeLatest(),
            database.spO2Dao().observeLatest(),
            database.batteryDao().observeRange(batteryStart, Long.MAX_VALUE),
        ) { steps, (latestHr, hrRange), sleep, spO2, battery ->
            TodayMetrics(
                steps = steps,
                latestHeartRate = latestHr,
                minBpm = hrRange.minOfOrNull { it.bpm },
                maxBpm = hrRange.maxOfOrNull { it.bpm },
                heartRates = hrRange,
                sleep = sleep,
                spO2 = spO2,
                battery = battery,
            )
        }
    }

    fun connect(address: String, name: String?) {
        viewModelScope.launch {
            MeridianBleController.connectToDevice(address, name)
                .onFailure { showMessage(it.message ?: "Could not start the connection") }
        }
    }

    fun syncNow() {
        if (!_isSyncing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                MeridianBleController.syncNow()
                    .onSuccess { showMessage("Watch synced") }
                    .onFailure { showMessage("Sync failed: ${it.message}") }
            } finally {
                _isSyncing.value = false
            }
        }
    }

    fun findWatch(start: Boolean) {
        viewModelScope.launch {
            MeridianBleController.findWatch(start)
                .onSuccess {
                    _isFinding.value = start
                    showMessage(if (start) "The watch is ringing" else "The watch stopped ringing")
                }
                .onFailure {
                    // Without a connection there is nothing left to stop.
                    if (!connection.value.isConnected) _isFinding.value = false
                    showMessage(it.message ?: "The watch did not respond")
                }
        }
    }

    fun setVisibleCards(cardIds: List<String>) {
        viewModelScope.launch { app.preferences.setVisibleTodayCards(cardIds) }
    }

    fun setStepGoal(steps: Int) {
        viewModelScope.launch { app.preferences.setStepGoal(steps) }
    }

    private fun showMessage(text: String) {
        messageChannel.trySend(text)
    }

    private companion object {
        const val BATTERY_HISTORY_DAYS = 7L
    }
}
