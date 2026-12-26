package com.meridian.watch.ble

import android.content.Context
import android.graphics.Bitmap
import com.meridian.watch.data.db.FavoriteContact
import com.meridian.watch.data.db.WatchAlarm
import com.meridian.watch.data.prefs.UserPreferences
import com.meridian.watch.data.weather.OpenMeteoClient
import com.meridian.watch.data.weather.WeatherForecast
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Entry point for everything that talks to the watch. Commands return a failed [Result] with a
 * readable message when the watch is not connected or rejects the request.
 *
 * Call [initialize] from Application.onCreate.
 */
object MeridianBleController {
    /** Starts at the current time so that IDs do not repeat after the app restarts either. */
    private val nextTestNotificationId = AtomicInteger(System.currentTimeMillis().toInt())

    @Volatile
    private var appContext: Context? = null

    val connectionState: StateFlow<WatchConnectionState> get() = MeridianBleService.connectionState
    val watchEvents: SharedFlow<WatchEvent> get() = MeridianBleService.watchEvents

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    // region Connection

    /** Saves the watch as paired and starts connecting; follow [connectionState] for the outcome. */
    suspend fun connectToDevice(address: String, name: String?): Result<Unit> = attempt {
        val context = requireContext()
        UserPreferences(context).setPairedDevice(address, name)
        MeridianBleService.start(context)
    }

    /** Disconnects until [connectToDevice], a reboot or Bluetooth being turned on. Keeps the pairing. */
    fun disconnect() {
        MeridianBleService.active?.shutDown()
    }

    suspend fun syncNow(): Result<Unit> = command { syncAll() }

    // endregion
    // region Notifications and media

    suspend fun sendNotification(
        id: Int,
        packageName: String,
        title: String,
        text: String,
        postedAtMs: Long = System.currentTimeMillis(),
        type: SocialType = SocialType.forPackage(packageName),
        phone: String? = null,
    ): Result<Unit> = command {
        val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(postedAtMs), ZoneId.systemDefault())
        driver.pushMessage(id, type, title, text, time, phone)
    }

    /** Every call uses a new ID, because the watch ignores a message whose ID it already has. */
    suspend fun sendTestNotification(): Result<Unit> = sendNotification(
        id = nextTestNotificationId.getAndIncrement() and Int.MAX_VALUE,
        packageName = "com.meridian.watch",
        title = "Meridian",
        text = "Test notification. Your watch is connected.",
    )

    suspend fun syncQuickReplies(replies: List<String>): Result<Unit> = command { driver.setQuickReplies(replies) }

    suspend fun setMusicInfo(info: WatchMusicInfo): Result<Unit> = command { driver.setMusicInfo(info) }

    /**
     * Holds back notifications while [enabled]. The watch protocol has no Do Not Disturb command, so
     * this keeps the watch quiet from the phone's side and does not change the watch's own setting.
     */
    fun setDndOnWatch(enabled: Boolean) {
        MeridianBleService.setDndActive(enabled)
    }

    // endregion
    // region Device control

    suspend fun findWatch(start: Boolean = true): Result<Unit> = command {
        driver.control(if (start) WatchControl.FIND_WATCH else WatchControl.STOP_FINDING_WATCH)
    }

    /** Tells the watch that the phone was found, which ends the search on the watch. */
    suspend fun acknowledgePhoneFound(): Result<Unit> = command { driver.control(WatchControl.PHONE_FOUND) }

    /** Opens or closes the remote shutter screen on the watch. */
    suspend fun setCameraMode(enabled: Boolean): Result<Unit> = command {
        driver.control(if (enabled) WatchControl.ENTER_CAMERA else WatchControl.EXIT_CAMERA)
    }

    /** Changes the given switches, leaves the others alone, and returns the state the watch reports. */
    suspend fun applyDebloatSettings(changes: Map<FeatureSwitch, Boolean>): Result<Map<FeatureSwitch, Boolean>> =
        command {
            val switches = onFeatureMask(driver.updateFeatureSwitches(changes))
            val refused = changes.filter { (switch, enabled) -> switches[switch] != enabled }.keys
            if (refused.isNotEmpty()) {
                if (refused == setOf(FeatureSwitch.RAISE_TO_WAKE) && changes[FeatureSwitch.RAISE_TO_WAKE] == true) {
                    val blockers = buildList {
                        val dnd = readBack { driver.getDoNotDisturb() }
                        if (dnd != null && dnd.isActiveAt()) add("Do Not Disturb")
                        val common = readBack { driver.getCommonSwitches() }
                        if (common?.theatreMode == true) add("Theatre Mode")
                        if (common?.energySaving == true) add("Energy Saving")
                    }
                    val reason = if (blockers.isNotEmpty()) {
                        "Raise to wake is saved, but paused by ${blockers.joinToString(" & ")} on the watch"
                    } else {
                        "Raise to wake is saved, but paused by an active mode on the watch (check Do Not Disturb, Theatre Mode, or Pomodoro)"
                    }
                    throw WatchProtocolException(reason)
                }
                throw WatchProtocolException("Watch did not change: ${refused.joinToString { it.label }}")
            }
            switches
        }

    /** Sends the measurement intervals and reminders from [UserPreferences] to the watch. */
    suspend fun syncHealthSettings(): Result<Unit> = command {
        val settings = UserPreferences(this).settings.first()
        // An interval of 0 means off, which the watch expresses through the feature switches.
        if (settings.hrIntervalMin > 0) driver.setHeartrateMonitorInterval(settings.hrIntervalMin)
        if (settings.spo2IntervalMin > 0) driver.setSpO2MonitorInterval(settings.spo2IntervalMin)
        if (settings.stressIntervalMin > 0) driver.setStressMonitorInterval(settings.stressIntervalMin)
        val mask = driver.updateFeatureSwitches(
            mapOf(
                FeatureSwitch.HR_MONITOR to (settings.hrIntervalMin > 0),
                FeatureSwitch.SPO2_MONITOR to (settings.spo2IntervalMin > 0),
                FeatureSwitch.FATIGUE_MONITOR to (settings.stressIntervalMin > 0),
            ),
        )
        onFeatureMask(mask)
        driver.setAutoDetectWorkouts(settings.autoWorkoutDetect)
        driver.setSedentaryReminder(settings.sedentarySchedule)
        driver.setDrinkWaterReminder(settings.drinkWaterSchedule)
        updateHardwareSettings {
            it.copy(sedentarySchedule = settings.sedentarySchedule, drinkWaterSchedule = settings.drinkWaterSchedule)
        }
    }

    // endregion
    // region Hardware settings

    // Each of these fails with a readable message if the firmware lacks the setting or ignores the
    // change. The values the watch then holds are in [WatchConnectionState.hardwareSettings].

    /** The watch may round [percent]; the resulting value is in the connection state. */
    suspend fun setBrightness(percent: Int): Result<Unit> = command {
        driver.setBrightness(percent)
        val actual = readBack { driver.getBrightness() } ?: percent
        updateHardwareSettings { it.copy(brightness = actual) }
    }

    /** Use [Kw333Protocol.DISPLAY_ALWAYS_ON] to keep the screen on. */
    suspend fun setDisplayDuration(seconds: Int): Result<Unit> = command {
        change("display duration", seconds, { driver.setDisplayDuration(it) }, { driver.getDisplayDuration() }) {
            copy(displayDurationSec = it)
        }
    }

    /** 0 turns vibration off. */
    suspend fun setVibrationLevel(level: Int): Result<Unit> = command {
        driver.setVibrationSettings(VibrationSettings(enabled = level > 0, intensity = level))
        // Some firmware acknowledges this setting without having it, so it must be read back.
        val actual = try {
            driver.getVibrationSettings().level
        } catch (_: WatchUnsupportedException) {
            throw WatchUnsupportedException("This watch's firmware has no vibration setting")
        }
        updateHardwareSettings { it.copy(vibrationLevel = actual) }
        if (actual != level) throw WatchProtocolException("Watch did not change the vibration")
    }

    suspend fun setVolume(level: Int): Result<Unit> = command {
        change("volume", level, { driver.setVolume(it) }, { driver.getVolume() }) { copy(volumeLevel = it) }
    }

    suspend fun setWearRightWrist(rightWrist: Boolean): Result<Unit> = command {
        change("wrist", rightWrist, { driver.setWearHabit(it) }, { driver.getWearHabit() }) { copy(wearRightWrist = it) }
    }

    suspend fun setImperialUnits(imperial: Boolean): Result<Unit> = command {
        change("unit", imperial, { driver.setUnit(it) }, { driver.getUnit() }) { copy(useImperialUnits = it) }
    }

    suspend fun setFahrenheit(fahrenheit: Boolean): Result<Unit> = command {
        change("temperature unit", fahrenheit, { driver.setWeatherUnit(it) }, { driver.getWeatherUnit() }) {
            copy(useFahrenheit = it)
        }
    }

    /** Also remembers the choice, because every time sync sends the clock format again. */
    suspend fun setUse24Hour(use24Hour: Boolean): Result<Unit> = command {
        change("time format", use24Hour, { driver.setTimeFormat(it) }, { driver.getTimeFormat() }) {
            copy(use24Hour = it)
        }
        UserPreferences(this).setWatchUse24Hour(use24Hour)
    }

    /** The watch stores hundreds of steps, so [steps] is rounded. Does not change the goal in the app. */
    suspend fun setStepGoal(steps: Int): Result<Unit> = command {
        change("step goal", Kw333Protocol.roundStepGoal(steps), { driver.setStepGoal(it) }, { driver.getGoals().steps }) {
            copy(stepGoal = it)
        }
    }

    /** [value] is the watch's raw number, whose unit is unconfirmed. Use [setStepGoal] for steps. */
    suspend fun setGoal(type: GoalType, value: Int): Result<Unit> = command {
        require(type != GoalType.STEPS) { "Use setStepGoal for steps" }
        driver.setGoal(type, value)
    }

    suspend fun getGoals(): Result<WatchGoals> = command { driver.getGoals() }

    suspend fun setUserInfo(info: WatchUserInfo): Result<Unit> = command { driver.setUserInfo(info) }

    suspend fun getUserInfo(): Result<WatchUserInfo> = command { driver.getUserInfo() }

    /** [maxBpm] must be above [minBpm] even when turning the alarm off. */
    suspend fun setHeartRateAlarm(enabled: Boolean, maxBpm: Int, minBpm: Int): Result<Unit> = command {
        val alarm = HeartRateAlarm(enabled, maxBpm, minBpm)
        change("heart rate alarm", alarm, { driver.setHeartRateAlarm(it) }, { driver.getHeartRateAlarm() }) {
            copy(hrAlarmEnabled = it.enabled, hrAlarmHighBpm = it.maxBpm, hrAlarmLowBpm = it.minBpm)
        }
    }

    /** [code] is one of [WatchLanguages]; the watch lists its own in [WatchHardwareSettings.supportedLanguages]. */
    suspend fun setLanguage(code: Int): Result<Unit> = command {
        change("language", code, { driver.setLanguage(it) }, { driver.getLanguage() }) { copy(languageCode = it) }
    }

    /**
     * Turns the lock on with the [Kw333Protocol.PASSCODE_LENGTH] digits of [pin], or off. [pin] may be
     * empty when turning it off.
     */
    suspend fun setPasscode(enabled: Boolean, pin: String): Result<Unit> = command {
        driver.setPasscodeAndSwitch(enabled, pin)
        val actual = readBack { driver.getPasscodeAndSwitch() } ?: WatchPasscode(enabled, pin)
        updateHardwareSettings { it.copy(passcodeEnabled = actual.enabled, passcode = actual.passcode) }
        if (actual.enabled != enabled || (enabled && actual.passcode != pin)) {
            throw WatchProtocolException("Watch did not change the passcode")
        }
    }

    /** Also remembers the schedule, because [syncHealthSettings] sends it again. */
    suspend fun setSedentaryReminder(schedule: ReminderSchedule): Result<Unit> = command {
        changeReminder("sedentary reminder", schedule, driver::setSedentaryReminder, driver::getSedentaryReminder) {
            copy(sedentarySchedule = it)
        }
        UserPreferences(this).setSedentarySchedule(schedule)
    }

    /** Also remembers the schedule, because [syncHealthSettings] sends it again. */
    suspend fun setDrinkWaterReminder(schedule: ReminderSchedule): Result<Unit> = command {
        changeReminder("drink water reminder", schedule, driver::setDrinkWaterReminder, driver::getDrinkWaterReminder) {
            copy(drinkWaterSchedule = it)
        }
        UserPreferences(this).setDrinkWaterSchedule(schedule)
    }

    /** Like [change], but the times of a reminder that is off do not matter. */
    private suspend fun MeridianBleService.changeReminder(
        name: String,
        wanted: ReminderSchedule,
        write: suspend (ReminderSchedule) -> Unit,
        read: suspend () -> ReminderSchedule,
        store: WatchHardwareSettings.(ReminderSchedule) -> WatchHardwareSettings,
    ) {
        write(wanted)
        val actual = readBack(read) ?: wanted
        updateHardwareSettings { it.store(actual) }
        val isAccepted = if (wanted.enabled) actual == wanted else !actual.enabled
        if (!isAccepted) throw WatchProtocolException("Watch did not change the $name")
    }

    suspend fun rebootWatch(): Result<Unit> = command { restart { driver.reboot() } }

    /** Factory reset: erases everything on the watch. Ask the user before calling this. */
    suspend fun resetWatch(): Result<Unit> = command { restart { driver.reset() } }

    /** The watch may go down before it acknowledges, which is not a failure. */
    private suspend fun restart(send: suspend () -> Unit) {
        try {
            send()
        } catch (e: WatchTimeoutException) {
            if (connectionState.value.isConnected) throw e
        }
    }

    /** Writes a setting, stores what the watch holds afterwards, and fails if that is not [wanted]. */
    private suspend fun <T : Any> MeridianBleService.change(
        name: String,
        wanted: T,
        write: suspend (T) -> Unit,
        read: suspend () -> T,
        store: WatchHardwareSettings.(T) -> WatchHardwareSettings,
    ) {
        write(wanted)
        val actual = readBack(read) ?: wanted
        updateHardwareSettings { it.store(actual) }
        if (actual != wanted) throw WatchProtocolException("Watch did not change the $name")
    }

    /** Null if the firmware can write a setting but not report it. */
    private suspend fun <T> readBack(read: suspend () -> T): T? = try {
        read()
    } catch (_: WatchProtocolException) {
        null
    }

    // endregion
    // region Alarms, weather, contacts

    /** Replaces all alarms on the watch. */
    suspend fun syncAlarms(alarms: List<WatchAlarm>): Result<Unit> = command { driver.setAlarms(alarms) }

    /** Alarms on the watch, numbered from slot 0. Does not change the app's own list. */
    suspend fun pullAlarmsFromWatch(): Result<List<WatchAlarm>> = command {
        driver.getAlarms().mapIndexed { index, alarm -> alarm.toWatchAlarm(slotIndex = index) }
    }

    suspend fun deleteAllAlarms(): Result<Unit> = command { driver.deleteAllAlarms() }

    /** Replaces all contacts on the watch. */
    suspend fun syncContacts(contacts: List<FavoriteContact>): Result<Unit> = command { driver.setContacts(contacts) }

    /** Contacts on the watch. Does not change the app's own list. Some firmware cannot report them. */
    suspend fun pullContactsFromWatch(): Result<List<FavoriteContact>> = command {
        try {
            driver.getContacts()
        } catch (_: WatchUnsupportedException) {
            throw WatchUnsupportedException("This watch's firmware cannot send its contacts to the phone")
        }
    }

    /** An empty [phone] clears the contact. */
    suspend fun setEmergencyContact(name: String, phone: String): Result<Unit> = command {
        driver.setEmergencyContact(name, phone)
        val isCleared = phone.isBlank()
        updateHardwareSettings {
            it.copy(
                emergencyContactName = if (isCleared) null else name.trim(),
                emergencyContactPhone = if (isCleared) null else Kw333Protocol.normalizePhone(phone),
            )
        }
    }

    suspend fun syncWeather(city: String, forecast: WeatherForecast): Result<Unit> = command {
        driver.setWeather(
            WatchWeather(
                city = city,
                type = Kw333Protocol.weatherTypeFromWmo(forecast.weatherCode),
                currentC = forecast.tempC.roundToInt(),
                minC = forecast.minC.roundToInt(),
                maxC = forecast.maxC.roundToInt(),
                // The first day is today, which the fields above already describe.
                forecast = forecast.daily.drop(1).map {
                    WatchForecastDay(
                        type = Kw333Protocol.weatherTypeFromWmo(it.weatherCode),
                        minC = it.minC.roundToInt(),
                        maxC = it.maxC.roundToInt(),
                    )
                },
            ),
        )
    }

    /** Downloads the forecast for the saved location and sends it. Fails if weather is turned off. */
    suspend fun syncWeather(): Result<Unit> {
        val settings = attempt { UserPreferences(requireContext()).settings.first() }
            .getOrElse { return Result.failure(it) }
        if (!settings.weatherEnabled) return Result.failure(IOException("Weather is turned off"))
        val forecast = OpenMeteoClient().fetchForecast(settings.weatherLat, settings.weatherLon)
            .getOrElse { return Result.failure(it) }
        return syncWeather(settings.weatherCity, forecast)
    }

    // endregion
    // region Watchfaces

    suspend fun refreshWatchfaces(): Result<List<String>> = command { refreshWatchfaces() }

    suspend fun switchWatchface(name: String): Result<Unit> = command { driver.switchWatchface(name) }

    suspend fun deleteWatchface(name: String): Result<Unit> = command {
        if (SifliPushDriver.isDeletableWatchfaceName(name)) {
            pushDriver.deleteWatchface(name)
            val remaining = refreshWatchfaces()
            if (name in remaining) {
                throw WatchProtocolException("Watch still lists \"$name\" after delete")
            }
        } else {
            driver.deleteWatchface(name)
            refreshWatchfaces()
        }
    }

    /**
     * Validates and uploads a watchface archive. Cancelling the caller aborts the transfer.
     * [onProgress] is called from a background thread.
     */
    suspend fun pushWatchfaceZip(bytes: ByteArray, onProgress: (TransferProgress) -> Unit = {}): Result<Unit> =
        command {
            pushDriver.push(bytes, onProgress)
            try {
                refreshWatchfaces()
            } catch (_: WatchProtocolException) {
                // The upload itself succeeded; the list is read again on the next sync.
            }
        }

    // endregion
    // region Photo album

    /** Reads the photo IDs and the free space, which are then also in the connection state. */
    suspend fun refreshAlbum(): Result<List<String>> = command { refreshAlbum().map(Int::toString) }

    /**
     * Crops the picture file [bytes] to the screen, converts it and adds it to the album. Returns the ID
     * of the new photo. Cancelling the caller aborts the transfer. [onProgress] is called from a
     * background thread.
     */
    suspend fun pushAlbumPhoto(bytes: ByteArray, onProgress: (TransferProgress) -> Unit = {}): Result<String> =
        command { addPhoto(onProgress) { AlbumPhotoEncoder.encode(bytes) } }

    /** Like the variant for files. [bitmap] must not be recycled before this returns. */
    suspend fun pushAlbumPhoto(bitmap: Bitmap, onProgress: (TransferProgress) -> Unit = {}): Result<String> =
        command { addPhoto(onProgress) { AlbumPhotoEncoder.encode(bitmap) } }

    private suspend fun MeridianBleService.addPhoto(
        onProgress: (TransferProgress) -> Unit,
        encode: () -> EncodedPhoto,
    ): String {
        // Read right before the upload, because a wrong guess would overwrite another photo.
        val id = AlbumPhotos.freeId(refreshAlbum())
            ?: throw IOException("The album is full. The watch holds at most ${AlbumPhotos.MAX_PHOTOS} photos")
        val photo = withContext(Dispatchers.Default) { encode() }
        val freeBytes = connectionState.value.hardwareSettings.albumFreeBytes
        if (freeBytes != null && photo.photo.size + photo.preview.size > freeBytes) {
            throw IOException("There is not enough space on the watch for this photo")
        }
        pushDriver.pushAlbumPhoto(id, photo, onProgress)
        try {
            refreshAlbum()
        } catch (_: WatchProtocolException) {
            // The upload itself succeeded; the list is read again on the next sync.
        }
        return id.toString()
    }

    /** [id] is one of [WatchHardwareSettings.albumIds]. */
    suspend fun deleteAlbumPhoto(id: String): Result<Unit> = command {
        val number = requireNotNull(id.toIntOrNull()) { "Invalid photo ID $id" }
        driver.deleteAlbumFiles(listOf(number))
        if (readBack { refreshAlbum() }?.contains(number) == true) {
            throw WatchProtocolException("Watch did not delete the photo")
        }
    }

    // endregion
    // region Workouts

    /** Copies finished workouts into the database and returns how many were new. They stay on the watch. */
    suspend fun syncWorkouts(): Result<Int> = command { syncWorkouts() }

    /** Starts a workout on the watch. [type] is one of [WorkoutTypes], up to 255. */
    suspend fun startWorkout(type: Int): Result<Unit> = command { driver.startWorkout(type) }

    suspend fun pauseWorkout(): Result<Unit> = command { driver.controlWorkout(WorkoutAction.PAUSE) }
    suspend fun resumeWorkout(): Result<Unit> = command { driver.controlWorkout(WorkoutAction.RESUME) }

    /** The finished workout is stored on the watch; read it with [syncWorkouts]. */
    suspend fun stopWorkout(): Result<Unit> = command { driver.controlWorkout(WorkoutAction.STOP) }

    suspend fun isWorkoutRunning(): Result<Boolean> = command { driver.isWorkoutRunning() }

    // endregion

    private suspend fun <T> command(block: suspend MeridianBleService.() -> T): Result<T> = attempt {
        val service = MeridianBleService.active
        if (service == null || !connectionState.value.isConnected) throw IOException("Watch is not connected")
        service.block()
    }

    private inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun requireContext(): Context =
        checkNotNull(appContext) { "MeridianBleController.initialize was not called" }
}
