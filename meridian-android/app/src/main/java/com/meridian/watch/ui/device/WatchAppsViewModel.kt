package com.meridian.watch.ui.device

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.FeatureSwitch
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.WatchConnectionState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Every [FeatureSwitch] belongs to exactly one category. */
enum class WatchFeatureCategory(val title: String, val features: List<FeatureSwitch>) {
    HEALTH(
        "Health & Sensors",
        listOf(
            FeatureSwitch.HR_MONITOR, FeatureSwitch.REALTIME_HR, FeatureSwitch.SPO2_MONITOR,
            FeatureSwitch.FATIGUE_MONITOR, FeatureSwitch.STRESS_MONITOR, FeatureSwitch.SLEEP,
            FeatureSwitch.AUTO_SLEEP, FeatureSwitch.THREE_AXIS_SENSOR, FeatureSwitch.AUTO_SYNC,
        ),
    ),
    FITNESS(
        "Fitness & Activity",
        listOf(
            FeatureSwitch.SPORT_MODE, FeatureSwitch.MOVEMENT_NOTIFY, FeatureSwitch.LONG_SIT_REMIND,
            FeatureSwitch.GOAL_REMIND,
        ),
    ),
    ALERTS(
        "Notifications & Alerts",
        listOf(
            FeatureSwitch.CALLS_REMIND, FeatureSwitch.MISSED_CALLS_REMIND, FeatureSwitch.MESSAGE_REMIND,
            FeatureSwitch.SOCIAL_REMIND, FeatureSwitch.EMAIL_REMIND, FeatureSwitch.CALENDAR_REMIND,
            FeatureSwitch.REMIND_BELL, FeatureSwitch.REMIND_TWICE, FeatureSwitch.SUPER_ALARM,
            FeatureSwitch.ANTI_LOST, FeatureSwitch.LOW_BATTERY_REMINDER,
        ),
    ),
    DISPLAY(
        "Display & Haptics",
        listOf(
            FeatureSwitch.RAISE_TO_WAKE, FeatureSwitch.SCREEN_ALWAYS_ON, FeatureSwitch.OFF_SCREEN_DISPLAY,
            FeatureSwitch.DOUBLE_CLICK_BACK, FeatureSwitch.TOUCH_VIBRATION, FeatureSwitch.PAN_VIBRATION,
            FeatureSwitch.ENERGY_SAVING,
        ),
    ),
}

/** Background features that the watch works without. */
val UNUSED_FEATURES: Set<FeatureSwitch> = setOf(
    FeatureSwitch.STRESS_MONITOR, FeatureSwitch.FATIGUE_MONITOR, FeatureSwitch.SPO2_MONITOR, FeatureSwitch.SLEEP,
    FeatureSwitch.AUTO_SLEEP, FeatureSwitch.SPORT_MODE, FeatureSwitch.LONG_SIT_REMIND, FeatureSwitch.GOAL_REMIND,
    FeatureSwitch.MOVEMENT_NOTIFY, FeatureSwitch.ANTI_LOST, FeatureSwitch.SUPER_ALARM, FeatureSwitch.REMIND_TWICE,
)

class WatchAppsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeridianApp

    /** All switches travel in one mask, so overlapping changes would undo each other. */
    private val watchMutex = Mutex()

    val connection: StateFlow<WatchConnectionState> = MeridianBleController.connectionState

    /** Requested switch positions that the watch has not confirmed yet. */
    private val _pending = MutableStateFlow<Map<FeatureSwitch, Boolean>>(emptyMap())
    val pending: StateFlow<Map<FeatureSwitch, Boolean>> = _pending.asStateFlow()

    /** Whether a refresh or a deletion runs. */
    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    fun setFeature(feature: FeatureSwitch, enabled: Boolean) =
        change(mapOf(feature to enabled), "${feature.label} turned ${if (enabled) "on" else "off"}")

    /** Turns off [UNUSED_FEATURES] in a single write. */
    fun disableUnused() = change(UNUSED_FEATURES.associateWith { false }, "Unused features are off")

    private fun change(changes: Map<FeatureSwitch, Boolean>, success: String) {
        if (changes.keys.any(_pending.value::containsKey)) return
        _pending.update { it + changes }
        viewModelScope.launch {
            try {
                watchMutex.withLock {
                    val result = MeridianBleController.applyDebloatSettings(changes)
                    // The watch may accept only some of the changes, so go by what it reports.
                    val reported = connection.value.debloatSwitches
                    saveIntervals(changes.filter { (feature, enabled) -> reported[feature] == enabled })
                    showMessage(result.fold({ success }, { it.message ?: "The watch did not respond" }))
                }
            } finally {
                _pending.update { it - changes.keys }
            }
        }
    }

    /**
     * "Apply to Watch" on Display & Preferences derives these three switches from the saved intervals.
     * Without this, it would silently revert a change made here.
     */
    private suspend fun saveIntervals(confirmed: Map<FeatureSwitch, Boolean>) {
        val settings = app.preferences.settings.first()
        suspend fun save(feature: FeatureSwitch, current: Int, store: suspend (Int) -> Unit) {
            val enabled = confirmed[feature] ?: return
            if (enabled != (current > 0)) store(if (enabled) DEFAULT_INTERVAL_MIN else 0)
        }
        save(FeatureSwitch.HR_MONITOR, settings.hrIntervalMin, app.preferences::setHrIntervalMin)
        save(FeatureSwitch.SPO2_MONITOR, settings.spo2IntervalMin, app.preferences::setSpo2IntervalMin)
        save(FeatureSwitch.FATIGUE_MONITOR, settings.stressIntervalMin, app.preferences::setStressIntervalMin)
    }

    /** Reads the switches and the installed watchfaces again. */
    fun refresh() = runBusy {
        // Changing nothing makes the controller read and publish the current switches.
        MeridianBleController.applyDebloatSettings(emptyMap()).exceptionOrNull()?.let { return@runBusy failure(it) }
        MeridianBleController.refreshWatchfaces().fold({ "Updated from the watch" }, ::failure)
    }

    fun deleteWatchface(name: String) = runBusy {
        val result = MeridianBleController.deleteWatchface(name)
        when {
            result.isFailure -> failure(result.exceptionOrNull())
            name in connection.value.watchfaceNames -> "The watch kept $name. It may be built in."
            else -> "Deleted $name"
        }
    }

    private fun runBusy(block: suspend () -> String) {
        if (!_isBusy.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                showMessage(watchMutex.withLock { block() })
            } finally {
                _isBusy.value = false
            }
        }
    }

    private fun failure(error: Throwable?): String = error?.message ?: "The watch did not respond"

    private fun showMessage(text: String) {
        messageChannel.trySend(text)
    }

    private companion object {
        const val DEFAULT_INTERVAL_MIN = 30
    }
}
