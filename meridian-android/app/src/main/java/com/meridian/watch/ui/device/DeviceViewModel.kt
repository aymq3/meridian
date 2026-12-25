package com.meridian.watch.ui.device

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.database.SQLException
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.text.format.DateFormat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.Kw333Protocol
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.ReminderSchedule
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.ble.WatchHardwareSettings
import com.meridian.watch.ble.WatchUserInfo
import com.meridian.watch.data.db.FavoriteContact
import com.meridian.watch.data.db.WatchAlarm
import com.meridian.watch.data.prefs.UserPreferences
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.data.weather.WeatherForecast
import java.text.Collator
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Actions whose buttons are disabled while they run. */
enum class DeviceAction {
    APPLY_HEALTH, SYNC_ALARMS, LOAD_ALARMS, FIND_WATCH, SYNC_CONTACTS, LOAD_CONTACTS, EMERGENCY_CONTACT, WEATHER,
    PROFILE, SYSTEM
}

/** Contents of the open profile dialog. [info] is null if the watch did not report a profile. */
data class ProfileEditor(val info: WatchUserInfo?, val error: String? = null)

class DeviceViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeridianApp
    private val alarmDao = app.database.watchAlarmDao()
    private val contactDao = app.database.favoriteContactDao()

    val connection: StateFlow<WatchConnectionState> = MeridianBleController.connectionState

    /** Null until the stored settings are loaded. */
    val settings: StateFlow<UserSettings?> =
        app.preferences.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val alarms: StateFlow<List<WatchAlarm>> =
        alarmDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val contacts: StateFlow<List<FavoriteContact>> =
        contactDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _forecast = MutableStateFlow<WeatherForecast?>(null)
    val forecast: StateFlow<WeatherForecast?> = _forecast.asStateFlow()

    private val _running = MutableStateFlow<Set<DeviceAction>>(emptySet())

    /** Includes automatic transfers, which also block the buttons for the same list. */
    val running: StateFlow<Set<DeviceAction>> =
        combine(_running, app.alarmSync.isSending, app.contactSync.isSending) { actions, alarms, contacts ->
            buildSet {
                addAll(actions)
                if (alarms) add(DeviceAction.SYNC_ALARMS)
                if (contacts) add(DeviceAction.SYNC_CONTACTS)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _phoneContacts = MutableStateFlow<List<FavoriteContact>?>(null)

    /** Choices of the open import list, or null while it is closed. */
    val phoneContacts: StateFlow<List<FavoriteContact>?> = _phoneContacts.asStateFlow()

    /** Changes on their way to the watch, oldest first. */
    private val pendingChanges = MutableStateFlow<List<(WatchHardwareSettings) -> WatchHardwareSettings>>(emptyList())

    /** What the watch holds plus the changes being sent, so a refused change reverts by itself. */
    val hardware: StateFlow<WatchHardwareSettings> = combine(connection, pendingChanges) { state, pending ->
        pending.fold(state.hardwareSettings) { settings, change -> change(settings) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), connection.value.hardwareSettings)

    /** Each change is written and read back, which must not mix with the next one. */
    private val settingMutex = Mutex()

    private val _profileEditor = MutableStateFlow<ProfileEditor?>(null)
    val profileEditor: StateFlow<ProfileEditor?> = _profileEditor.asStateFlow()

    private var weatherJob: Job? = null

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    fun connect(address: String, name: String?) {
        viewModelScope.launch {
            MeridianBleController.connectToDevice(address, name)
                .onFailure { showMessage(it.message ?: "Could not start the connection") }
        }
    }

    // region Watch settings

    fun setBrightness(percent: Int) =
        changeSetting({ it.copy(brightness = percent) }) { MeridianBleController.setBrightness(percent) }

    fun setDisplayDuration(seconds: Int) =
        changeSetting({ it.copy(displayDurationSec = seconds) }) { MeridianBleController.setDisplayDuration(seconds) }

    fun setUse24Hour(use24Hour: Boolean) =
        changeSetting({ it.copy(use24Hour = use24Hour) }) { MeridianBleController.setUse24Hour(use24Hour) }

    fun setImperialUnits(imperial: Boolean) =
        changeSetting({ it.copy(useImperialUnits = imperial) }) { MeridianBleController.setImperialUnits(imperial) }

    fun setFahrenheit(fahrenheit: Boolean) =
        changeSetting({ it.copy(useFahrenheit = fahrenheit) }) { MeridianBleController.setFahrenheit(fahrenheit) }

    /** Keeps the watch's lower limit, which must stay below [highBpm]. */
    fun setHeartRateAlarm(enabled: Boolean, highBpm: Int) {
        val lowBpm = hardware.value.hrAlarmLowBpm?.takeIf { it < highBpm } ?: DEFAULT_LOW_BPM
        changeSetting({ it.copy(hrAlarmEnabled = enabled, hrAlarmHighBpm = highBpm, hrAlarmLowBpm = lowBpm) }) {
            MeridianBleController.setHeartRateAlarm(enabled, maxBpm = highBpm, minBpm = lowBpm)
        }
    }

    fun setWearRightWrist(rightWrist: Boolean) =
        changeSetting({ it.copy(wearRightWrist = rightWrist) }) { MeridianBleController.setWearRightWrist(rightWrist) }

    fun setVibrationLevel(level: Int) =
        changeSetting({ it.copy(vibrationLevel = level) }) { MeridianBleController.setVibrationLevel(level) }

    fun setVolume(level: Int) =
        changeSetting({ it.copy(volumeLevel = level) }) { MeridianBleController.setVolume(level) }

    /** [code] is one of [com.meridian.watch.ble.WatchLanguages]. */
    fun setLanguage(code: Int) =
        changeSetting({ it.copy(languageCode = code) }) { MeridianBleController.setLanguage(code) }

    /** [pin] may be empty when turning the lock off. */
    fun setPasscode(enabled: Boolean, pin: String) =
        changeSetting({ it.copy(passcodeEnabled = enabled) }) { MeridianBleController.setPasscode(enabled, pin) }

    /** Shows [preview] at once and reports only failures, since the control itself shows success. */
    private fun changeSetting(
        preview: (WatchHardwareSettings) -> WatchHardwareSettings,
        send: suspend () -> Result<Unit>,
    ) {
        pendingChanges.update { it + preview }
        viewModelScope.launch {
            try {
                settingMutex.withLock { send() }
                    .onFailure { showMessage(it.message ?: "The watch did not respond") }
            } finally {
                pendingChanges.update { it - preview }
            }
        }
    }

    /** Opens the profile dialog with what the watch holds. */
    fun editProfile() = runAction(DeviceAction.PROFILE) {
        _profileEditor.value = ProfileEditor(MeridianBleController.getUserInfo().getOrNull())
    }

    fun closeProfile() {
        _profileEditor.value = null
    }

    /** The app takes over the goal once the watch has it, so both count towards the same number. */
    fun saveProfile(info: WatchUserInfo, stepGoal: Int) = runAction(DeviceAction.PROFILE) {
        val goal = Kw333Protocol.roundStepGoal(stepGoal)
        settingMutex.withLock {
            MeridianBleController.setUserInfo(info)
                .fold({ MeridianBleController.setStepGoal(goal) }, { Result.failure(it) })
        }.onSuccess {
            app.preferences.setStepGoal(goal)
            closeProfile()
            showMessage("Profile sent to the watch")
        }.onFailure { error ->
            val message = error.message ?: "The watch did not respond"
            // Null if the dialog was closed in the meantime.
            if (_profileEditor.value == null) showMessage(message)
            _profileEditor.update { it?.copy(error = message) }
        }
    }

    // endregion
    // region Watch system

    fun rebootWatch() = runAction(DeviceAction.SYSTEM) {
        report(MeridianBleController.rebootWatch(), "The watch is restarting")
    }

    fun resetWatch() = runAction(DeviceAction.SYSTEM) {
        report(MeridianBleController.resetWatch(), "The watch is being reset")
    }

    // endregion
    // region Monitoring

    fun editPreferences(block: suspend UserPreferences.() -> Unit) {
        viewModelScope.launch { app.preferences.block() }
    }

    fun applyHealthSettings() = runAction(DeviceAction.APPLY_HEALTH) {
        report(MeridianBleController.syncHealthSettings(), "Settings applied to the watch")
    }

    fun saveSedentarySchedule(schedule: ReminderSchedule) =
        saveSchedule({ setSedentarySchedule(schedule) }) { MeridianBleController.setSedentaryReminder(schedule) }

    fun saveDrinkWaterSchedule(schedule: ReminderSchedule) =
        saveSchedule({ setDrinkWaterSchedule(schedule) }) { MeridianBleController.setDrinkWaterReminder(schedule) }

    /** Stored first, so that a schedule edited while the watch is away is not lost. */
    private fun saveSchedule(store: suspend UserPreferences.() -> Unit, send: suspend () -> Result<Unit>) {
        viewModelScope.launch {
            app.preferences.store()
            if (connection.value.isConnected) {
                report(settingMutex.withLock { send() }, "Schedule sent to the watch")
            } else {
                showMessage("Schedule saved. Apply it once the watch is connected.")
            }
        }
    }

    // endregion
    // region Alarms

    fun saveAlarm(alarm: WatchAlarm) {
        viewModelScope.launch {
            alarmDao.upsert(alarm)
            autoSyncAlarms()
        }
    }

    fun deleteAlarm(alarm: WatchAlarm) {
        viewModelScope.launch {
            alarmDao.delete(alarm)
            autoSyncAlarms()
        }
    }

    private fun autoSyncAlarms() = app.alarmSync.requestSend(::showFailure)

    /** Copies the phone's next alarm as a one-time alarm. Android does not reveal any later ones. */
    fun importNextPhoneAlarm() {
        val triggerMs = app.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime
        if (triggerMs == null) {
            showMessage("No upcoming phone alarm found — Android only exposes the next scheduled alarm")
            return
        }
        val trigger = LocalDateTime.ofInstant(Instant.ofEpochMilli(triggerMs), ZoneId.systemDefault())
        val time = DateFormat.getTimeFormat(app).format(Date(triggerMs))
        viewModelScope.launch {
            val stored = alarmDao.getAll()
            val dayBit = 1 shl (trigger.dayOfWeek.value - 1)
            val duplicate = stored.firstOrNull {
                it.hour == trigger.hour && it.minute == trigger.minute &&
                    (it.daysMask == 0 || (it.enabled && it.daysMask and dayBit != 0))
            }
            val usedSlots = stored.map { it.slotIndex }.toSet()
            val freeSlot = (0 until Kw333Protocol.MAX_ALARMS).firstOrNull { it !in usedSlots }
            val result = when {
                duplicate != null -> {
                    // Sent again as well, because a one-time alarm may already have rung on the watch.
                    alarmDao.upsert(duplicate.copy(enabled = true))
                    "The $time alarm is already in the list"
                }
                freeSlot == null -> {
                    showMessage("All ${Kw333Protocol.MAX_ALARMS} alarms are in use. Delete one first.")
                    return@launch
                }
                else -> {
                    alarmDao.upsert(WatchAlarm(freeSlot, trigger.hour, trigger.minute, label = "Phone alarm"))
                    "Phone alarm added: $time"
                }
            }
            autoSyncAlarms()
            // The watch knows no dates: a one-time alarm rings the next time the clock shows its time.
            val isOneTime = duplicate == null || duplicate.daysMask == 0
            val ringsEarly = isOneTime && trigger.minusDays(1).isAfter(LocalDateTime.now())
            val warning = if (ringsEarly) ". The watch will ring at the next $time, before the phone does" else ""
            showMessage(result + warning + offlineHint())
        }
    }

    fun syncAlarms() = runAction(DeviceAction.SYNC_ALARMS) {
        report(app.alarmSync.sendNow(), "Alarms sent to the watch")
    }

    /** Replaces the app's alarms with those on the watch. */
    fun loadAlarms() = runAction(DeviceAction.LOAD_ALARMS) {
        // Neither the watch's list nor the app's may be sent or read while it is half replaced.
        app.alarmSync.withoutSending {
            MeridianBleController.pullAlarmsFromWatch().onSuccess { loaded ->
                val slots = loaded.map { it.slotIndex }.toSet()
                alarmDao.upsertAll(loaded)
                alarmDao.getAll().filter { it.slotIndex !in slots }.forEach { alarmDao.delete(it) }
                showMessage(if (loaded.isEmpty()) "The watch has no alarms" else "Alarms loaded: ${loaded.size}")
            }
        }.onFailure(::showFailure)
    }

    // endregion
    // region Find watch

    fun findWatch(start: Boolean) = runAction(DeviceAction.FIND_WATCH) {
        val success = if (start) "The watch is ringing" else "The watch stopped ringing"
        report(MeridianBleController.findWatch(start), success)
    }

    // endregion
    // region Contacts

    /** [uri] is a phone number chosen in the contacts app, which grants access to that entry only. */
    fun addContact(uri: Uri) {
        viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) { readContact(uri) }
            if (picked == null) {
                showMessage("The contact could not be read")
                return@launch
            }
            val phone = Kw333Protocol.normalizePhone(picked.phoneNumber)
            val existing = contactDao.getAll()
            when {
                !fitsWatch(phone) -> showMessage("The watch cannot store the number of ${picked.name}")
                existing.any { Kw333Protocol.normalizePhone(it.phoneNumber) == phone } ->
                    showMessage("${picked.name} is already a favorite")
                existing.size >= Kw333Protocol.MAX_CONTACTS ->
                    showMessage("You can have up to ${Kw333Protocol.MAX_CONTACTS} favorites. Remove one first.")
                else -> {
                    contactDao.upsert(picked)
                    autoSyncContacts()
                }
            }
        }
    }

    private fun readContact(uri: Uri): FavoriteContact? = queryContacts(uri)?.firstOrNull()

    /** Phone numbers behind [uri], or null if they cannot be read. */
    private fun queryContacts(uri: Uri): List<FavoriteContact>? = try {
        app.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val number = cursor.getString(1)?.trim().orEmpty()
                    if (number.isEmpty()) continue
                    val name = cursor.getString(0)?.trim().orEmpty().ifEmpty { number }
                    add(FavoriteContact(name = name, phoneNumber = number))
                }
            }
        }
    } catch (_: SecurityException) {
        null
    } catch (_: SQLException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Opens the import list. Needs the contacts permission. */
    fun openContactImport() = runAction(DeviceAction.LOAD_CONTACTS) {
        val found = withContext(Dispatchers.IO) { loadPhoneContacts() }
        when {
            found == null -> showMessage("The phone's contacts could not be read")
            found.isEmpty() -> showMessage("No contacts with a phone number found")
            else -> _phoneContacts.value = found
        }
    }

    fun closeContactImport() {
        _phoneContacts.value = null
    }

    /** One entry per number, by name. Leaves out numbers the watch cannot store, which would block every sync. */
    private fun loadPhoneContacts(): List<FavoriteContact>? = queryContacts(Phone.CONTENT_URI)
        ?.map { it.copy(phoneNumber = Kw333Protocol.normalizePhone(it.phoneNumber)) }
        ?.filter { fitsWatch(it.phoneNumber) }
        ?.distinctBy { it.phoneNumber }
        ?.sortedWith(compareBy(Collator.getInstance()) { it.name })

    private fun fitsWatch(normalizedPhone: String) = normalizedPhone.length in 1..Kw333Protocol.MAX_CONTACT_PHONE_LENGTH

    fun importContacts(selected: List<FavoriteContact>) {
        closeContactImport()
        viewModelScope.launch {
            val existing = contactDao.getAll()
            val known = existing.map { Kw333Protocol.normalizePhone(it.phoneNumber) }.toSet()
            val added = selected.filter { it.phoneNumber !in known }
                .take((Kw333Protocol.MAX_CONTACTS - existing.size).coerceAtLeast(0))
            if (added.isEmpty()) return@launch
            contactDao.upsertAll(added)
            autoSyncContacts()
            val count = if (added.size == 1) "1 contact" else "${added.size} contacts"
            showMessage("$count imported" + offlineHint())
        }
    }

    private fun autoSyncContacts() = app.contactSync.requestSend(::showFailure)

    fun deleteContact(contact: FavoriteContact) {
        viewModelScope.launch {
            contactDao.delete(contact)
            autoSyncContacts()
        }
    }

    fun syncContacts() = runAction(DeviceAction.SYNC_CONTACTS) {
        report(app.contactSync.sendNow(), "Contacts sent to the watch")
    }

    /** Reads the picked phone number for the emergency contact dialog. */
    fun readPickedContact(uri: Uri, onPicked: (FavoriteContact) -> Unit) {
        viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) { readContact(uri) }
            if (picked == null) showMessage("The contact could not be read") else onPicked(picked)
        }
    }

    /** An empty [phone] removes the contact from the watch. */
    fun setEmergencyContact(name: String, phone: String) = runAction(DeviceAction.EMERGENCY_CONTACT) {
        report(
            MeridianBleController.setEmergencyContact(name, phone),
            if (phone.isBlank()) "Emergency contact removed" else "Emergency contact sent to the watch",
        )
    }

    // endregion
    // region Weather

    fun setWeatherEnabled(enabled: Boolean) {
        if (!enabled) {
            weatherJob?.cancel()
            _forecast.value = null
        }
        viewModelScope.launch { app.preferences.setWeatherEnabled(enabled) }
    }

    /**
     * Saves the location rounded to about 1 km, shows its forecast and sends that to the watch. A new
     * choice replaces one that is still loading.
     */
    fun setWeatherLocation(city: String, latitude: Double, longitude: Double) {
        val previous = weatherJob
        previous?.cancel()
        weatherJob = viewModelScope.launch {
            val lat = coarse(latitude)
            val lon = coarse(longitude)
            app.preferences.setWeatherLocation(city, lat, lon)
            _forecast.value = null
            previous?.join()
            _running.update { it + DeviceAction.WEATHER }
            try {
                if (app.preferences.settings.first().weatherEnabled) loadWeather(city, lat, lon)
            } finally {
                _running.update { it - DeviceAction.WEATHER }
            }
        }
    }

    private suspend fun loadWeather(city: String, lat: Double, lon: Double) {
        app.weatherClient.fetchForecast(lat, lon)
            .onSuccess { forecast ->
                _forecast.value = forecast
                MeridianBleController.syncWeather(city, forecast)
                    .onSuccess { showMessage("Weather sent to the watch") }
                    .onFailure { showMessage("Forecast loaded, but not sent: ${it.message}") }
            }
            .onFailure { showMessage("Forecast could not be loaded: ${it.message}") }
    }

    private fun coarse(coordinate: Double): Double = (coordinate * 100).roundToInt() / 100.0

    // endregion

    fun showMessage(text: String) {
        messageChannel.trySend(text)
    }

    private fun showFailure(error: Throwable) = showMessage(error.message ?: "The watch did not respond")

    /** Nothing is sent by itself while the watch is away, so the user has to know. */
    private fun offlineHint() = if (connection.value.isConnected) "" else ". Sync once the watch is connected."

    private fun report(result: Result<Unit>, success: String) =
        showMessage(result.fold({ success }, { it.message ?: "The watch did not respond" }))

    private fun runAction(action: DeviceAction, block: suspend () -> Unit) {
        if (action in _running.value) return
        _running.update { it + action }
        viewModelScope.launch {
            try {
                block()
            } finally {
                _running.update { it - action }
            }
        }
    }

    companion object {
        private const val DEFAULT_LOW_BPM = 40

        /** Opens the phone-number picker. Its result can be read without the contacts permission. */
        fun pickContactIntent(): Intent = Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)
    }
}
