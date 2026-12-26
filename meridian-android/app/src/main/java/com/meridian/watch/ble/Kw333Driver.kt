package com.meridian.watch.ble

import android.util.Log
import com.meridian.watch.data.db.FavoriteContact
import com.meridian.watch.data.db.WatchAlarm
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What the connected watch can do, derived from the Bluetooth characteristics it offers. */
data class DeviceCapabilities(
    val supportsBattery: Boolean = false,
    val supportsTimeSync: Boolean = false,
    val supportsNotifications: Boolean = false,
    val supportsQuickReplies: Boolean = false,
    val supportsMediaControl: Boolean = false,
    val supportsFindWatch: Boolean = false,
    val supportsFindPhone: Boolean = false,
    val supportsCameraShutter: Boolean = false,
    val supportsDebloatToggles: Boolean = false,
    val supportsAlarms: Boolean = false,
    val supportsWeather: Boolean = false,
    val supportsContacts: Boolean = false,
    val supportsSifliQuickJsPush: Boolean = false,
)

/** The watch did not answer, rejected a request, or sent something unreadable. */
open class WatchProtocolException(message: String) : IOException(message)

/** The firmware does not know the request. It says so with an empty reply or a status code. */
class WatchUnsupportedException(message: String) : WatchProtocolException(message)

class WatchTimeoutException(message: String) : WatchProtocolException(message)

/** The watch knows the request but refused it with [status]. */
class WatchRejectedException(message: String, val status: Int) : WatchProtocolException(message)

/**
 * Suspend API for the watch's control protocol. Requests run one at a time, as the watch expects.
 * All methods throw [IOException] on failure.
 */
class Kw333Driver(private val queue: GattQueue, scope: CoroutineScope) {
    private val requestMutex = Mutex()

    /** Held while the feature mask is read, changed and written back, so that no change gets lost. */
    private val featureMutex = Mutex()

    /** Held while alarms or contacts are replaced, which takes several requests. */
    private val listMutex = Mutex()
    private val reassembler = FrameReassembler()
    private val replies = Channel<WatchFrame>(Channel.UNLIMITED)

    /** Sender from the last SMS contact event; the reply text follows in a separate event. */
    private var replyContact: String? = null

    private val _capabilities = MutableStateFlow(DeviceCapabilities())
    val capabilities: StateFlow<DeviceCapabilities> = _capabilities.asStateFlow()

    private val _watchEvents = MutableSharedFlow<WatchEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val watchEvents: SharedFlow<WatchEvent> = _watchEvents.asSharedFlow()

    init {
        // Undispatched, so that the subscription exists before the first request is written.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            queue.notifications.collect { (uuid, value) ->
                when (uuid) {
                    Kw333Protocol.RX_UUID -> reassembler.append(value).forEach { replies.trySend(it) }
                    Kw333Protocol.RX_EVENT_UUID -> Kw333Protocol.decode(value)?.let { onEvent(it, scope) }
                }
            }
        }
    }

    /** Prepares a fresh connection: negotiates the MTU and subscribes to replies and events. */
    suspend fun initialize() {
        reassembler.reset()
        replyContact = null
        val service = Kw333Protocol.SERVICE_UUID
        val hasControl = queue.hasCharacteristic(service, Kw333Protocol.TX_UUID) &&
            queue.hasCharacteristic(service, Kw333Protocol.RX_UUID)
        if (!hasControl) throw WatchProtocolException("This device is not a supported watch")
        val hasNoReply = queue.hasCharacteristic(service, Kw333Protocol.TX_NO_REPLY_UUID)
        val hasEvents = queue.hasCharacteristic(service, Kw333Protocol.RX_EVENT_UUID)

        queue.requestMtu()
        queue.enableNotifications(service, Kw333Protocol.RX_UUID)
        if (hasEvents) queue.enableNotifications(service, Kw333Protocol.RX_EVENT_UUID)
        _capabilities.value = DeviceCapabilities(
            supportsBattery = true,
            supportsTimeSync = true,
            supportsNotifications = true,
            supportsQuickReplies = true,
            supportsMediaControl = hasNoReply && hasEvents,
            supportsFindWatch = true,
            supportsFindPhone = hasEvents,
            supportsCameraShutter = hasEvents,
            supportsDebloatToggles = true,
            supportsAlarms = true,
            supportsWeather = true,
            supportsContacts = true,
            supportsSifliQuickJsPush = queue.hasCharacteristic(SifliPushDriver.SERVICE_UUID, SifliPushDriver.DATA_UUID),
        )
    }

    // region Device information and time

    suspend fun getBattery(): WatchBattery {
        val payload = get(Kw333Protocol.getBatteryAndState())
        Kw333Protocol.parseBatteryAndState(payload)?.let { return it }
        // A one-byte answer is the plain battery reply, which has no charging state.
        return Kw333Protocol.parseBattery(payload)?.let { WatchBattery(it, isCharging = false) }
            ?: throw unreadable("battery")
    }

    suspend fun getFirmwareVersion(): String =
        Kw333Protocol.parseFirmwareVersion(get(Kw333Protocol.getFirmwareVersion())) ?: throw unreadable("firmware version")

    suspend fun getDeviceInfo(): WatchDeviceInfo = Kw333Protocol.parseDeviceInfo(get(Kw333Protocol.getDeviceInfo()))

    suspend fun setDeviceTime(time: ZonedDateTime, use24Hour: Boolean) =
        set(Kw333Protocol.setDeviceTime(time, use24Hour))

    // endregion
    // region Notifications, replies and media

    suspend fun pushMessage(
        id: Int,
        type: SocialType,
        title: String,
        content: String,
        time: LocalDateTime,
        phone: String? = null,
    ) = set(Kw333Protocol.pushMessage(id, type, title, content, time, phone))

    suspend fun setQuickReplies(replies: List<String>) = setAll(Kw333Protocol.setQuickReplies(replies))

    suspend fun setMusicInfo(info: WatchMusicInfo) = sendWithoutReply(Kw333Protocol.setDeviceMusicInfo(info))

    // endregion
    // region Control, switches and monitoring

    suspend fun control(control: WatchControl) = set(Kw333Protocol.controlDevice(control))

    /** Raw feature mask; see [Kw333Protocol.switchesFromMask]. */
    suspend fun getFeatureMask(): Long =
        Kw333Protocol.parseFeatureSwitches(get(Kw333Protocol.getFeatureSwitches())) ?: throw unreadable("feature switches")

    /**
     * Changes only the given switches via single-switch commands (`SetFeatureSwitch`), then returns
     * the runtime mask the watch reports afterwards. Using single-switch writes avoids clobbering
     * saved settings whose runtime bit is temporarily forced off (e.g. Raise to Wake during DND).
     */
    suspend fun updateFeatureSwitches(changes: Map<FeatureSwitch, Boolean>): Long = featureMutex.withLock {
        for ((switch, enabled) in changes) {
            set(Kw333Protocol.setFeatureSwitch(switch, enabled))
        }
        getFeatureMask()
    }

    suspend fun getDoNotDisturb(): WatchDndState =
        read("Do Not Disturb", Kw333Protocol.getDoNotDisturb(), Kw333Protocol::parseDoNotDisturb)

    suspend fun getCommonSwitches(): WatchCommonSwitches =
        read("common switches", Kw333Protocol.getCommonSwitches(), Kw333Protocol::parseCommonSwitches)

    /** The [SocialType] codes the watch currently shows. */
    suspend fun getSocialAppSwitches(): Set<Int> =
        Kw333Protocol.parseSocialAppSwitches(get(Kw333Protocol.getSocialAppSwitches()))
            ?: throw unreadable("social app switches")

    /** Makes the watch show only the given [SocialType] codes. */
    suspend fun setSocialAppSwitches(enabledTypes: Set<Int>) = set(Kw333Protocol.setSocialAppSwitches(enabledTypes))

    /** Turns off the watch's own per-app filtering, including for types [SocialType] does not list. */
    suspend fun enableAllSocialAppSwitches() =
        setSocialAppSwitches((0 until Kw333Protocol.SOCIAL_TYPE_COUNT).toSet())

    suspend fun setHeartrateMonitorInterval(interval: Int) = set(Kw333Protocol.setHeartrateMonitorInterval(interval))
    suspend fun setSpO2MonitorInterval(interval: Int) = set(Kw333Protocol.setSpO2MonitorInterval(interval))
    suspend fun setStressMonitorInterval(interval: Int) = set(Kw333Protocol.setStressMonitorInterval(interval))
    suspend fun setAutoDetectWorkouts(enabled: Boolean) = set(Kw333Protocol.setAutoDetectWorkoutsSwitch(enabled))

    suspend fun getSedentaryReminder(): ReminderSchedule =
        read("sedentary reminder", Kw333Protocol.getSedentaryReminder(), Kw333Protocol::parseSedentaryReminder)
    suspend fun setSedentaryReminder(schedule: ReminderSchedule) = set(Kw333Protocol.setSedentaryReminder(schedule))

    suspend fun getDrinkWaterReminder(): ReminderSchedule =
        read("drink water reminder", Kw333Protocol.getDrinkWaterReminder(), Kw333Protocol::parseDrinkWaterReminder)
    suspend fun setDrinkWaterReminder(schedule: ReminderSchedule) = set(Kw333Protocol.setDrinkWaterReminder(schedule))

    // endregion
    // region Hardware settings

    suspend fun getBrightness(): Int = read("brightness", Kw333Protocol.getBrightness(), Kw333Protocol::parseBrightness)
    suspend fun setBrightness(percent: Int) = set(Kw333Protocol.setBrightness(percent))

    suspend fun getDisplayDuration(): Int =
        read("display duration", Kw333Protocol.getDisplayDuration(), Kw333Protocol::parseDisplayDuration)
    suspend fun setDisplayDuration(seconds: Int) = set(Kw333Protocol.setDisplayDuration(seconds))

    suspend fun getVibrationSettings(): VibrationSettings =
        read("vibration", Kw333Protocol.getVibrationSettings(), Kw333Protocol::parseVibrationSettings)
    suspend fun setVibrationSettings(settings: VibrationSettings) = set(Kw333Protocol.setVibrationSettings(settings))

    suspend fun getVolume(): Int = read("volume", Kw333Protocol.getVolume(), Kw333Protocol::parseVolume)
    suspend fun setVolume(level: Int) = set(Kw333Protocol.setVolume(level))

    /** True if the watch is worn on the right wrist. */
    suspend fun getWearHabit(): Boolean = read("wrist", Kw333Protocol.getWearHabit(), Kw333Protocol::parseWearHabit)
    suspend fun setWearHabit(rightWrist: Boolean) = set(Kw333Protocol.setWearHabit(rightWrist))

    /** True for imperial units. */
    suspend fun getUnit(): Boolean = read("unit", Kw333Protocol.getUnit(), Kw333Protocol::parseUnit)
    suspend fun setUnit(imperial: Boolean) = set(Kw333Protocol.setUnit(imperial))

    /** True for Fahrenheit. */
    suspend fun getWeatherUnit(): Boolean =
        read("temperature unit", Kw333Protocol.getWeatherUnit(), Kw333Protocol::parseWeatherUnit)
    suspend fun setWeatherUnit(fahrenheit: Boolean) = set(Kw333Protocol.setWeatherUnit(fahrenheit))

    /** True for the 24-hour clock. */
    suspend fun getTimeFormat(): Boolean =
        read("time format", Kw333Protocol.getTimeFormat(), Kw333Protocol::parseTimeFormat)
    suspend fun setTimeFormat(use24Hour: Boolean) = set(Kw333Protocol.setTimeFormat(use24Hour))

    suspend fun getGoals(): WatchGoals = read("goals", Kw333Protocol.getGoals(), Kw333Protocol::parseGoals)
    suspend fun setStepGoal(steps: Int) = set(Kw333Protocol.setStepGoal(steps))
    suspend fun setGoal(type: GoalType, value: Int) = set(Kw333Protocol.setGoal(type, value))

    suspend fun getUserInfo(): WatchUserInfo =
        read("user info", Kw333Protocol.getUserInfo(), Kw333Protocol::parseUserInfo)
    suspend fun setUserInfo(info: WatchUserInfo) = set(Kw333Protocol.setUserInfo(info))

    suspend fun getHeartRateAlarm(): HeartRateAlarm =
        read("heart rate alarm", Kw333Protocol.getHeartRateAlarm(), Kw333Protocol::parseHeartRateAlarm)
    suspend fun setHeartRateAlarm(alarm: HeartRateAlarm) = set(Kw333Protocol.setHeartRateAlarm(alarm))

    suspend fun reboot() = set(Kw333Protocol.rebootDevice())

    /** Factory reset: erases everything on the watch. */
    suspend fun reset() = set(Kw333Protocol.resetDevice())

    /** A [WatchLanguages] code. */
    suspend fun getLanguage(): Int = read("language", Kw333Protocol.getLanguage(), Kw333Protocol::parseLanguage)
    suspend fun setLanguage(code: Int) = set(Kw333Protocol.setLanguage(code))

    suspend fun getSupportedLanguages(): SupportedLanguages =
        read("language list", Kw333Protocol.getSupportedLanguages(), Kw333Protocol::parseSupportedLanguages)

    /** Falls back to the variant without a switch, the only one the vendor app uses. */
    suspend fun getPasscodeAndSwitch(): WatchPasscode = try {
        read("passcode", Kw333Protocol.getPasscodeAndSwitch(), Kw333Protocol::parsePasscodeAndSwitch)
    } catch (e: WatchUnsupportedException) {
        Log.i(TAG, "No passcode switch, reading the plain passcode: ${e.message}")
        read("passcode", Kw333Protocol.getPasscode(), Kw333Protocol::parsePasscode)
    }

    /** Without a switch the lock can only be turned off by deleting the code. */
    suspend fun setPasscodeAndSwitch(enabled: Boolean, passcode: String) {
        try {
            set(Kw333Protocol.setPasscodeAndSwitch(enabled, passcode))
        } catch (e: WatchProtocolException) {
            // Only these say that the firmware lacks this variant; it may also call it invalid.
            val isUnknown = e is WatchUnsupportedException ||
                (e is WatchRejectedException && e.status == Kw333Protocol.STATUS_INVALID)
            if (!isUnknown) throw e
            Log.i(TAG, "No passcode switch, using the plain passcode: ${e.message}")
            set(if (enabled) Kw333Protocol.setPasscode(passcode) else Kw333Protocol.deletePasscode())
        }
    }

    /** Settings are optional, so an unanswered request must not hold up a sync for long. */
    private suspend fun <T : Any> read(what: String, request: ByteArray, parse: (ByteArray) -> T?): T =
        parse(get(request, OPTIONAL_TIMEOUT_MS)) ?: throw unreadable(what)

    // endregion
    // region Alarms, weather, contacts and watchfaces

    suspend fun getAlarms(): List<StoredAlarm> {
        val counts = Kw333Protocol.parseAlarmCounts(get(Kw333Protocol.getAlarmCounts())) ?: throw unreadable("alarm count")
        return getMany(Kw333Protocol.getAlarms(), counts.alarms)
            .map { Kw333Protocol.parseAlarm(it) ?: throw unreadable("alarm") }
    }

    /** Changes the alarm that the watch stores as [id]. */
    suspend fun editAlarm(id: Int, alarm: WatchAlarm) = listMutex.withLock {
        set(Kw333Protocol.editAlarm(id, alarm, create = false))
    }

    suspend fun deleteAllAlarms() = listMutex.withLock { set(Kw333Protocol.deleteAllAlarms()) }

    /**
     * Makes the watch hold exactly [alarms]. Alarms are created one by one, as the vendor app does,
     * and then read back, because an acknowledgement does not prove that anything was stored. The
     * bulk command is only tried if that fails.
     */
    suspend fun setAlarms(alarms: List<WatchAlarm>) = listMutex.withLock {
        require(alarms.size <= Kw333Protocol.MAX_ALARMS) {
            "The watch holds at most ${Kw333Protocol.MAX_ALARMS} alarms"
        }
        try {
            replaceAlarms(alarms)
            verifyAlarms(alarms)
        } catch (e: WatchProtocolException) {
            Log.w(TAG, "Setting alarms one by one failed, trying the bulk command", e)
            val labelled = alarms.map { it.copy(label = it.label.ifBlank { Kw333Protocol.DEFAULT_ALARM_LABEL }) }
            setAll(Kw333Protocol.setAlarms(labelled))
            verifyAlarms(alarms)
        }
    }

    private suspend fun replaceAlarms(alarms: List<WatchAlarm>) {
        getAlarms().forEach { set(Kw333Protocol.deleteAlarm(it.id)) }
        for (alarm in alarms) {
            val id = Kw333Protocol.parseAvailableAlarmId(get(Kw333Protocol.getAvailableAlarmId()))
                ?: throw unreadable("alarm ID")
            set(Kw333Protocol.editAlarm(id, alarm, create = true))
        }
    }

    private suspend fun verifyAlarms(alarms: List<WatchAlarm>) {
        val stored = try {
            getAlarms()
        } catch (e: WatchUnsupportedException) {
            Log.w(TAG, "This firmware cannot confirm alarms", e)
            return
        }
        if (!Kw333Protocol.alarmsMatch(alarms, stored)) {
            Log.w(TAG, "Alarms differ: sent $alarms, watch has $stored")
            throw WatchProtocolException("The watch accepted the alarms but did not store them correctly")
        }
    }

    suspend fun setWeather(weather: WatchWeather) = set(Kw333Protocol.setWeather(weather))

    /** Fails with [WatchUnsupportedException] on firmware that only accepts contacts, such as V1.2.0B49. */
    suspend fun getContacts(): List<FavoriteContact> =
        getMany(Kw333Protocol.getContacts(), getContactCount()).mapNotNull(Kw333Protocol::parseContact)

    private suspend fun getContactCount(timeoutMs: Long = REPLY_TIMEOUT_MS): Int =
        Kw333Protocol.parseContactCount(get(Kw333Protocol.getContactCount(), timeoutMs)) ?: throw unreadable("contact count")

    /** Replaces the contacts, using the vendor app's variant first and the newer one if that fails. */
    suspend fun setContacts(contacts: List<FavoriteContact>) = listMutex.withLock {
        val prepared = Kw333Protocol.prepareContacts(contacts)
        try {
            // Try SetContacts2 first (modern SiFli/Huawo format); older v1 is silently ACKed on KW333_MI.
            sendContacts(Kw333Protocol.setContacts2(prepared, CONTACT_FRAME_MTU), prepared.size)
        } catch (e: WatchProtocolException) {
            // Busy means busy for both variants.
            if (e is WatchRejectedException && e.status == Kw333Protocol.STATUS_BUSY) throw e
            Log.w(TAG, "SetContacts2 failed, trying SetContacts", e)
            sendContacts(Kw333Protocol.setContacts(prepared, CONTACT_FRAME_MTU), prepared.size)
        }
    }

    private suspend fun sendContacts(frames: List<ByteArray>, expectedCount: Int) {
        setAll(frames)
        val stored = try {
            getContactCount(OPTIONAL_TIMEOUT_MS)
        } catch (e: WatchProtocolException) {
            Log.i(TAG, "Contacts were acknowledged but cannot be confirmed: ${e.message}")
            return
        }
        if (stored != expectedCount) {
            throw WatchProtocolException("The watch stored $stored of $expectedCount contacts")
        }
    }

    suspend fun setEmergencyContact(name: String, phone: String) = set(Kw333Protocol.setEmergencyContact(name, phone))

    suspend fun getWatchfaceNames(): List<String> =
        Kw333Protocol.parseWatchfaceNameList(get(Kw333Protocol.getWatchfaceNameList()))

    suspend fun switchWatchface(name: String) = set(Kw333Protocol.switchWatchface(name))
    suspend fun deleteWatchface(name: String) {
        val candidates = buildList {
            add(name)
            TRUNCATED_WF_ALIASES[name]?.let { add(it) }
            add("$name\u0000")
            TRUNCATED_WF_ALIASES[name]?.let { add("$it\u0000") }
            if (name.startsWith("JW_")) add(name.removePrefix("JW_"))
        }.distinct()

        var lastError: WatchProtocolException? = null
        for (candidate in candidates) {
            try {
                set(Kw333Protocol.deleteWatchfaceByName(candidate))
                Log.i(TAG, "DeleteWatchface succeeded with candidate='$candidate'")
                return
            } catch (e: WatchProtocolException) {
                Log.w(TAG, "DeleteWatchface('$candidate') rejected: ${e.message}")
                lastError = e
            }
        }
        throw WatchProtocolException(
            "Watch refused to delete \"$name\" (${lastError?.message ?: "denied"}) — switch to another face first if it's active, or it may be built-in.",
        )
    }

    // endregion
    // region Photo album

    suspend fun getAlbumIds(): List<Int> =
        read("photo list", Kw333Protocol.getAlbumIds(), Kw333Protocol::parseAlbumIds)

    /** Free space for photos in bytes. */
    suspend fun getAlbumIdleStorage(): Long =
        read("photo storage", Kw333Protocol.getAlbumIdleStorage(), Kw333Protocol::parseAlbumIdleStorage)

    suspend fun deleteAlbumFiles(ids: List<Int>) = setAll(Kw333Protocol.deleteAlbumFiles(ids))
    suspend fun deleteAllAlbumFiles() = set(Kw333Protocol.deleteAllAlbumFiles())

    // endregion
    // region Workouts

    suspend fun getWorkoutCount(): Int =
        read("workout count", Kw333Protocol.getWorkoutCount(), Kw333Protocol::parseWorkoutCount)

    /** [count] must come from [getWorkoutCount], because the watch does not mark the last workout. */
    suspend fun getWorkouts(count: Int): List<WatchWorkout> =
        getMany(Kw333Protocol.getWorkouts(), count).mapNotNull(Kw333Protocol::parseWorkout)

    suspend fun isWorkoutRunning(): Boolean =
        read("workout state", Kw333Protocol.getWorkoutState(), Kw333Protocol::parseWorkoutState)

    /** [type] is a [WorkoutTypes] code up to 255. */
    suspend fun startWorkout(type: Int) = set(Kw333Protocol.startWorkout(type))
    suspend fun controlWorkout(action: WorkoutAction) = set(Kw333Protocol.controlWorkout(action))

    // endregion
    // region Health history

    suspend fun getHistoryCounts(): HistoryCounts =
        Kw333Protocol.parseActivityNum(get(Kw333Protocol.getActivityNum())) ?: throw unreadable("history counts")

    suspend fun getHeartRates(count: Int): List<TimedValue> =
        getMany(Kw333Protocol.getHeartrates(), count).mapNotNull(Kw333Protocol::parseHeartrate)

    suspend fun getSteps(count: Int): List<StepSample> =
        getMany(Kw333Protocol.getSports(), count).mapNotNull(Kw333Protocol::parseSport)

    suspend fun getSleepPoints(count: Int): List<SleepPoint> =
        getMany(Kw333Protocol.getSleepPoints(), count).mapNotNull(Kw333Protocol::parseSleepPoint)

    suspend fun getHrvRecords(count: Int): List<HrvRecord> =
        getMany(Kw333Protocol.getHrvRecords(), count).mapNotNull(Kw333Protocol::parseHrvRecord)

    suspend fun getPackedSpO2(): List<TimedValue> =
        Kw333Protocol.parsePackedValues(getPackedActivity(Kw333Protocol.ACTIVITY_SPO2))

    suspend fun getPackedStress(): List<TimedValue> =
        Kw333Protocol.parsePackedValues(getPackedActivity(Kw333Protocol.ACTIVITY_STRESS))

    suspend fun getPackedHeartRates(): List<TimedValue> =
        Kw333Protocol.parsePackedValues(getPackedActivity(Kw333Protocol.ACTIVITY_HEART_RATE))

    suspend fun getPackedSteps(): List<StepSample> =
        Kw333Protocol.parsePackedSteps(getPackedActivity(Kw333Protocol.ACTIVITY_STEPS))

    suspend fun getPackedSleepPoints(): List<SleepPoint> =
        Kw333Protocol.parsePackedValues(getPackedActivity(Kw333Protocol.ACTIVITY_SLEEP))
            .map { SleepPoint(it.timestampMs, it.value) }

    // The time-range queries below are newer than the per-record ones, which only some firmware answers.

    suspend fun getSpO2Between(startSeconds: Long, endSeconds: Long): List<TimedValue> =
        getRange(Kw333Protocol.ACTIVITY_SPO2, Kw333Protocol.RANGE_KEY_SPO2, startSeconds, endSeconds)

    suspend fun getStressBetween(startSeconds: Long, endSeconds: Long): List<TimedValue> =
        getRange(Kw333Protocol.ACTIVITY_STRESS, Kw333Protocol.RANGE_KEY_STRESS, startSeconds, endSeconds)

    suspend fun getHeartRatesBetween(startSeconds: Long, endSeconds: Long): List<TimedValue> =
        getRange(Kw333Protocol.ACTIVITY_HEART_RATE, Kw333Protocol.RANGE_KEY_HEART_RATE, startSeconds, endSeconds)

    suspend fun getSleepPointsBetween(startSeconds: Long, endSeconds: Long): List<SleepPoint> =
        getRange(Kw333Protocol.ACTIVITY_SLEEP, Kw333Protocol.RANGE_KEY_SLEEP_STATE, startSeconds, endSeconds)
            .map { SleepPoint(it.timestampMs, it.value) }

    suspend fun getStepsBetween(startSeconds: Long, endSeconds: Long): List<StepSample> =
        getRangeFrames(Kw333Protocol.RANGE_ACTIVITY_STEPS, startSeconds, endSeconds)
            .flatMap(Kw333Protocol::parseStepRange)

    private suspend fun getPackedActivity(dataType: Int): List<ByteArray> {
        val head = Kw333Protocol.parseActivityHead(get(Kw333Protocol.getActivityHead(dataType), OPTIONAL_TIMEOUT_MS))
            ?: throw unreadable("activity header")
        return if (head.byteCount == 0L) emptyList() else getMany(Kw333Protocol.getActivityData(dataType), head.packetCount)
    }

    private suspend fun getRange(dataType: Int, valueKey: Int, start: Long, end: Long): List<TimedValue> =
        getRangeFrames(dataType, start, end).flatMap { Kw333Protocol.parseActivityRange(it, valueKey) }

    private suspend fun getRangeFrames(dataType: Int, start: Long, end: Long): List<ByteArray> {
        val counts = get(Kw333Protocol.getActivityRangeCount(dataType, start, end), OPTIONAL_TIMEOUT_MS)
        val count = Kw333Protocol.parseActivityRangeCount(counts, dataType) ?: 0
        return getMany(Kw333Protocol.getActivityRange(dataType, start, end), count)
    }

    // endregion
    // region Requests

    private suspend fun get(request: ByteArray, timeoutMs: Long = REPLY_TIMEOUT_MS): ByteArray =
        getMany(request, 1, timeoutMs).single()

    /**
     * Sends [request] once and collects [count] reply frames, which must echo its command byte. An
     * empty frame is how the firmware answers a request it does not know.
     */
    private suspend fun getMany(request: ByteArray, count: Int, timeoutMs: Long = REPLY_TIMEOUT_MS): List<ByteArray> {
        if (count <= 0) return emptyList()
        val cmd = request.u8(1)
        return exchange(request) {
            List(count) { index ->
                val payload = awaitReply(cmd, timeoutMs) { frame -> frame.payload.takeIf { frame.cmd == cmd } }
                if (index == 0) logReply(request, payload, count)
                if (payload.isEmpty()) {
                    throw WatchUnsupportedException("This watch's firmware does not support reading %02X".format(cmd))
                }
                payload
            }
        }
    }

    private suspend fun set(request: ByteArray) {
        val cmd = request.u8(1)
        val status = exchange(request) { awaitReply(cmd, REPLY_TIMEOUT_MS) { Kw333Protocol.parseAck(it, cmd) } }
        if (status == 0) return
        Log.w(TAG, "SET %02X was refused with status %02X".format(cmd, status))
        throw when (status) {
            Kw333Protocol.STATUS_UNSUPPORTED ->
                WatchUnsupportedException("This watch's firmware does not support changing %02X".format(cmd))
            Kw333Protocol.STATUS_INVALID -> WatchRejectedException("Watch rejected the values for %02X".format(cmd), status)
            Kw333Protocol.STATUS_BUSY -> WatchRejectedException("Watch is busy, try again in a moment", status)
            else -> WatchRejectedException("Watch rejected command %02X (status %d)".format(cmd, status), status)
        }
    }

    /** Logs the first reply to a request in hex, except contacts and the lock code, which are private. */
    private fun logReply(request: ByteArray, payload: ByteArray, count: Int) {
        val cmd = request.u8(1)
        val isPrivate = cmd == Kw333Protocol.CMD_CONTACTS ||
            (cmd == Kw333Protocol.CMD_DEVICE && Kw333Protocol.isPasscodeCommand(request.u8(5)))
        val content = if (isPrivate) "(hidden)" else payload.toHex(MAX_LOGGED_BYTES)
        Log.i(TAG, "GET %02X [%s] -> %d bytes, frame 1 of %d: %s".format(
            cmd, request.copyOfRange(5, request.size - 1).toHex(MAX_LOGGED_BYTES), payload.size, count, content,
        ))
    }

    private fun ByteArray.toHex(limit: Int) =
        take(limit).joinToString(" ") { "%02X".format(it) } + if (size > limit) " ..." else ""

    private suspend fun setAll(requests: List<ByteArray>) = requests.forEach { set(it) }

    private suspend fun <T> exchange(request: ByteArray, receive: suspend () -> T): T = requestMutex.withLock {
        // Drop leftovers of an earlier request that timed out.
        while (replies.tryReceive().isSuccess) Unit
        reassembler.reset()
        write(Kw333Protocol.TX_UUID, request)
        receive()
    }

    private suspend fun <T : Any> awaitReply(cmd: Int, timeoutMs: Long, match: (WatchFrame) -> T?): T {
        val result = withTimeoutOrNull(timeoutMs) {
            var matched: T? = null
            while (matched == null) matched = match(replies.receive())
            matched
        }
        return result ?: throw WatchTimeoutException("Watch did not answer command %02X".format(cmd))
    }

    private suspend fun sendWithoutReply(message: ByteArray) =
        requestMutex.withLock { write(Kw333Protocol.TX_NO_REPLY_UUID, message) }

    private suspend fun write(characteristic: UUID, message: ByteArray) {
        val size = chunkSize()
        for (offset in message.indices step size) {
            if (offset > 0) delay(CHUNK_INTERVAL_MS)
            val chunk = message.copyOfRange(offset, minOf(offset + size, message.size))
            queue.writeCharacteristic(Kw333Protocol.SERVICE_UUID, characteristic, chunk)
        }
    }

    private fun chunkSize() = minOf(queue.mtu, GattQueue.PREFERRED_MTU) - GattQueue.ATT_HEADER_SIZE

    private fun unreadable(what: String) = WatchProtocolException("Unreadable $what reply")

    // endregion

    private fun onEvent(frame: WatchFrame, scope: CoroutineScope) {
        if (frame.cmd == Kw333Protocol.CMD_SMS_CONTACT) {
            replyContact = Kw333Protocol.parseSmsContact(frame)
            scope.launch {
                try {
                    sendWithoutReply(Kw333Protocol.acknowledgeSmsContact())
                } catch (e: IOException) {
                    Log.w(TAG, "Could not acknowledge the SMS contact", e)
                }
            }
            return
        }
        var event = Kw333Protocol.parseEvent(frame)
        if (event is WatchEvent.QuickReply) {
            event = event.copy(contact = replyContact)
            replyContact = null
        }
        _watchEvents.tryEmit(event)
    }

    private companion object {
        const val TAG = "Kw333Driver"
        private val TRUNCATED_WF_ALIASES = mapOf(
            "JW_NautilusStee" to "JW_NautilusSteel",
            "JW_TankClassiqu" to "JW_TankClassique",
        )
        const val REPLY_TIMEOUT_MS = 10_000L

        /** For requests that some firmware may not answer at all. */
        const val OPTIONAL_TIMEOUT_MS = 3_000L

        /** The vendor app's MTU. Larger contact frames are untested, so they are not used. */
        const val CONTACT_FRAME_MTU = 128
        const val MAX_LOGGED_BYTES = 24
        const val CHUNK_INTERVAL_MS = 100L
    }
}
