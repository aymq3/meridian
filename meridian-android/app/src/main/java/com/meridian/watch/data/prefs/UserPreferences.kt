package com.meridian.watch.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.meridian.watch.ble.ReminderSchedule
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONException

enum class DndSyncMode { OFF, PHONE_TO_WATCH, TWO_WAY }

object TodayCards {
    const val STEPS = "steps"
    const val HEART_RATE = "heart_rate"
    const val SLEEP = "sleep"
    const val SPO2 = "spo2"
    const val BATTERY_HISTORY = "battery_history"

    val ALL: List<String> = listOf(STEPS, HEART_RATE, SLEEP, SPO2, BATTERY_HISTORY)
}

/** Immutable snapshot of every stored preference; the default values are the app defaults. */
data class UserSettings(
    val pairedDeviceAddress: String? = null,
    val pairedDeviceName: String? = null,
    val appNotificationsEnabled: Boolean = true,
    val callNotificationsEnabled: Boolean = true,
    val dndSyncMode: DndSyncMode = DndSyncMode.OFF,
    val quickReplies: List<String> = DEFAULT_QUICK_REPLIES,
    val stepGoal: Int = 8000,
    val visibleTodayCards: List<String> = TodayCards.ALL,
    val weatherEnabled: Boolean = false,
    val weatherCity: String = "",
    val weatherLat: Double = 0.0,
    val weatherLon: Double = 0.0,
    val lowBatteryAlertEnabled: Boolean = true,
    val fullChargeAlertEnabled: Boolean = true,
    /** Watch measurement intervals in minutes; 0 turns the background measurement off. */
    val hrIntervalMin: Int = 10,
    val spo2IntervalMin: Int = 0,
    val stressIntervalMin: Int = 0,
    val autoWorkoutDetect: Boolean = false,
    val sedentarySchedule: ReminderSchedule = ReminderSchedule(enabled = false),
    val drinkWaterSchedule: ReminderSchedule = ReminderSchedule(enabled = false, endHour = 21),
    /** Clock format chosen for the watch, or null to follow the phone. */
    val watchUse24Hour: Boolean? = null,
    /** Epoch milliseconds; 0 means never. */
    val lastSyncTimestampMs: Long = 0L,
    val lastNotificationSentMs: Long = 0L,
) {
    val sedentaryReminder: Boolean get() = sedentarySchedule.enabled
    val drinkWaterReminder: Boolean get() = drinkWaterSchedule.enabled

    companion object {
        val DEFAULT_QUICK_REPLIES: List<String> =
            listOf("On my way", "Call you back", "In a meeting", "OK", "Thanks!")
    }
}

private val Context.meridianDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "meridian_preferences",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

class UserPreferences(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.meridianDataStore)

    val settings: Flow<UserSettings> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { it.toUserSettings() }
        .distinctUntilChanged()

    suspend fun setPairedDevice(address: String, name: String?) = edit {
        it[Keys.PAIRED_ADDRESS] = address
        if (name == null) it.remove(Keys.PAIRED_NAME) else it[Keys.PAIRED_NAME] = name
    }

    suspend fun clearPairedDevice() = edit {
        it.remove(Keys.PAIRED_ADDRESS)
        it.remove(Keys.PAIRED_NAME)
    }

    suspend fun setAppNotificationsEnabled(enabled: Boolean) = edit {
        it[Keys.APP_NOTIFICATIONS_ENABLED] = enabled
    }

    suspend fun setCallNotificationsEnabled(enabled: Boolean) = edit {
        it[Keys.CALL_NOTIFICATIONS_ENABLED] = enabled
    }

    suspend fun setDndSyncMode(mode: DndSyncMode) = edit { it[Keys.DND_SYNC_MODE] = mode.name }

    /** Blank replies are dropped. An empty list is stored as is and does not restore the defaults. */
    suspend fun setQuickReplies(replies: List<String>) = edit {
        it[Keys.QUICK_REPLIES] = encodeList(replies.map(String::trim).filter(String::isNotEmpty))
    }

    suspend fun setStepGoal(steps: Int) {
        require(steps > 0) { "Step goal must be positive" }
        edit { it[Keys.STEP_GOAL] = steps }
    }

    /** Stores the visible cards in display order, ignoring duplicates and unknown IDs. */
    suspend fun setVisibleTodayCards(cardIds: List<String>) = edit {
        it[Keys.VISIBLE_TODAY_CARDS] = encodeList(cardIds.distinct().filter(TodayCards.ALL::contains))
    }

    suspend fun setWeatherEnabled(enabled: Boolean) = edit { it[Keys.WEATHER_ENABLED] = enabled }

    suspend fun setWeatherLocation(city: String, lat: Double, lon: Double) {
        require(lat in -90.0..90.0 && lon in -180.0..180.0) { "Coordinates out of range" }
        edit {
            it[Keys.WEATHER_CITY] = city
            it[Keys.WEATHER_LAT] = lat
            it[Keys.WEATHER_LON] = lon
        }
    }

    suspend fun setLowBatteryAlertEnabled(enabled: Boolean) = edit { it[Keys.LOW_BATTERY_ALERT] = enabled }

    suspend fun setFullChargeAlertEnabled(enabled: Boolean) = edit { it[Keys.FULL_CHARGE_ALERT] = enabled }

    suspend fun setHrIntervalMin(minutes: Int) = setInterval(Keys.HR_INTERVAL, minutes)

    suspend fun setSpo2IntervalMin(minutes: Int) = setInterval(Keys.SPO2_INTERVAL, minutes)

    suspend fun setStressIntervalMin(minutes: Int) = setInterval(Keys.STRESS_INTERVAL, minutes)

    suspend fun setAutoWorkoutDetect(enabled: Boolean) = edit { it[Keys.AUTO_WORKOUT_DETECT] = enabled }

    /** Turns the reminder on or off and keeps its times. */
    suspend fun setSedentaryReminder(enabled: Boolean) = edit { it[Keys.SEDENTARY.enabled] = enabled }

    suspend fun setSedentarySchedule(schedule: ReminderSchedule) = edit { it.put(Keys.SEDENTARY, schedule) }

    /** Turns the reminder on or off and keeps its times. */
    suspend fun setDrinkWaterReminder(enabled: Boolean) = edit { it[Keys.DRINK_WATER.enabled] = enabled }

    suspend fun setDrinkWaterSchedule(schedule: ReminderSchedule) = edit { it.put(Keys.DRINK_WATER, schedule) }

    suspend fun setWatchUse24Hour(use24Hour: Boolean) = edit { it[Keys.WATCH_USE_24_HOUR] = use24Hour }

    suspend fun setLastSyncTimestampMs(timestampMs: Long) = edit { it[Keys.LAST_SYNC] = timestampMs }

    suspend fun setLastNotificationSentMs(timestampMs: Long) = edit { it[Keys.LAST_NOTIFICATION_SENT] = timestampMs }

    private suspend fun setInterval(key: Preferences.Key<Int>, minutes: Int) {
        require(minutes >= 0) { "Interval must not be negative" }
        edit { it[key] = minutes }
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        dataStore.edit { block(it) }
    }

    private fun MutablePreferences.put(keys: ScheduleKeys, schedule: ReminderSchedule) {
        this[keys.enabled] = schedule.enabled
        this[keys.daysMask] = schedule.daysMask
        this[keys.startHour] = schedule.startHour
        this[keys.startMinute] = schedule.startMinute
        this[keys.endHour] = schedule.endHour
        this[keys.endMinute] = schedule.endMinute
        this[keys.intervalMinutes] = schedule.intervalMinutes
    }

    private fun Preferences.schedule(keys: ScheduleKeys, defaults: ReminderSchedule) = ReminderSchedule(
        enabled = this[keys.enabled] ?: defaults.enabled,
        daysMask = this[keys.daysMask] ?: defaults.daysMask,
        startHour = this[keys.startHour] ?: defaults.startHour,
        startMinute = this[keys.startMinute] ?: defaults.startMinute,
        endHour = this[keys.endHour] ?: defaults.endHour,
        endMinute = this[keys.endMinute] ?: defaults.endMinute,
        intervalMinutes = this[keys.intervalMinutes] ?: defaults.intervalMinutes,
    )

    private fun Preferences.toUserSettings(): UserSettings {
        val defaults = UserSettings()
        return UserSettings(
            pairedDeviceAddress = this[Keys.PAIRED_ADDRESS],
            pairedDeviceName = this[Keys.PAIRED_NAME],
            appNotificationsEnabled = this[Keys.APP_NOTIFICATIONS_ENABLED] ?: defaults.appNotificationsEnabled,
            callNotificationsEnabled = this[Keys.CALL_NOTIFICATIONS_ENABLED] ?: defaults.callNotificationsEnabled,
            dndSyncMode = DndSyncMode.entries.firstOrNull { it.name == this[Keys.DND_SYNC_MODE] }
                ?: defaults.dndSyncMode,
            quickReplies = decodeList(this[Keys.QUICK_REPLIES]) ?: defaults.quickReplies,
            stepGoal = this[Keys.STEP_GOAL] ?: defaults.stepGoal,
            visibleTodayCards = decodeList(this[Keys.VISIBLE_TODAY_CARDS]) ?: defaults.visibleTodayCards,
            weatherEnabled = this[Keys.WEATHER_ENABLED] ?: defaults.weatherEnabled,
            weatherCity = this[Keys.WEATHER_CITY] ?: defaults.weatherCity,
            weatherLat = this[Keys.WEATHER_LAT] ?: defaults.weatherLat,
            weatherLon = this[Keys.WEATHER_LON] ?: defaults.weatherLon,
            lowBatteryAlertEnabled = this[Keys.LOW_BATTERY_ALERT] ?: defaults.lowBatteryAlertEnabled,
            fullChargeAlertEnabled = this[Keys.FULL_CHARGE_ALERT] ?: defaults.fullChargeAlertEnabled,
            hrIntervalMin = this[Keys.HR_INTERVAL] ?: defaults.hrIntervalMin,
            spo2IntervalMin = this[Keys.SPO2_INTERVAL] ?: defaults.spo2IntervalMin,
            stressIntervalMin = this[Keys.STRESS_INTERVAL] ?: defaults.stressIntervalMin,
            autoWorkoutDetect = this[Keys.AUTO_WORKOUT_DETECT] ?: defaults.autoWorkoutDetect,
            sedentarySchedule = schedule(Keys.SEDENTARY, defaults.sedentarySchedule),
            drinkWaterSchedule = schedule(Keys.DRINK_WATER, defaults.drinkWaterSchedule),
            watchUse24Hour = this[Keys.WATCH_USE_24_HOUR],
            lastSyncTimestampMs = this[Keys.LAST_SYNC] ?: defaults.lastSyncTimestampMs,
            lastNotificationSentMs = this[Keys.LAST_NOTIFICATION_SENT] ?: defaults.lastNotificationSentMs,
        )
    }

    // Lists are stored as JSON because string-set preferences lose order and replies may contain commas.
    private fun encodeList(values: List<String>): String = JSONArray(values).toString()

    private fun decodeList(json: String?): List<String>? {
        if (json == null) return null
        return try {
            val array = JSONArray(json)
            List(array.length()) { array.getString(it) }
        } catch (_: JSONException) {
            null
        }
    }

    /** Keys of one reminder. The enabled key existed before the others and keeps its name. */
    private class ScheduleKeys(name: String) {
        val enabled = booleanPreferencesKey(name)
        val daysMask = intPreferencesKey("${name}_days_mask")
        val startHour = intPreferencesKey("${name}_start_hour")
        val startMinute = intPreferencesKey("${name}_start_min")
        val endHour = intPreferencesKey("${name}_end_hour")
        val endMinute = intPreferencesKey("${name}_end_min")
        val intervalMinutes = intPreferencesKey("${name}_interval_min")
    }

    private object Keys {
        val PAIRED_ADDRESS = stringPreferencesKey("paired_device_address")
        val PAIRED_NAME = stringPreferencesKey("paired_device_name")
        val APP_NOTIFICATIONS_ENABLED = booleanPreferencesKey("app_notifications_enabled")
        val CALL_NOTIFICATIONS_ENABLED = booleanPreferencesKey("call_notifications_enabled")
        val DND_SYNC_MODE = stringPreferencesKey("dnd_sync_mode")
        val QUICK_REPLIES = stringPreferencesKey("quick_replies")
        val STEP_GOAL = intPreferencesKey("step_goal")
        val VISIBLE_TODAY_CARDS = stringPreferencesKey("visible_today_cards")
        val WEATHER_ENABLED = booleanPreferencesKey("weather_enabled")
        val WEATHER_CITY = stringPreferencesKey("weather_city")
        val WEATHER_LAT = doublePreferencesKey("weather_lat")
        val WEATHER_LON = doublePreferencesKey("weather_lon")
        val LOW_BATTERY_ALERT = booleanPreferencesKey("low_battery_alert_enabled")
        val FULL_CHARGE_ALERT = booleanPreferencesKey("full_charge_alert_enabled")
        val HR_INTERVAL = intPreferencesKey("hr_interval_min")
        val SPO2_INTERVAL = intPreferencesKey("spo2_interval_min")
        val STRESS_INTERVAL = intPreferencesKey("stress_interval_min")
        val AUTO_WORKOUT_DETECT = booleanPreferencesKey("auto_workout_detect")
        val SEDENTARY = ScheduleKeys("sedentary_reminder")
        val DRINK_WATER = ScheduleKeys("drink_water_reminder")
        val WATCH_USE_24_HOUR = booleanPreferencesKey("watch_use_24_hour")
        val LAST_SYNC = longPreferencesKey("last_sync_timestamp_ms")
        val LAST_NOTIFICATION_SENT = longPreferencesKey("last_notification_sent_ms")
    }
}
