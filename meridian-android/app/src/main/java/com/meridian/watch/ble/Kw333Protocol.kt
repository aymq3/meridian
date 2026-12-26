package com.meridian.watch.ble

import com.meridian.watch.data.db.FavoriteContact
import com.meridian.watch.data.db.WatchAlarm
import java.io.ByteArrayOutputStream
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

/** A `6F cmd type len payload 8F` frame. [cmd] and [type] are unsigned byte values. */
class WatchFrame(val cmd: Int, val type: Int, val payload: ByteArray) {
    override fun toString(): String = "WatchFrame(cmd=%02X, type=%02X, payload=%s)"
        .format(Locale.ROOT, cmd, type, payload.joinToString(" ") { "%02X".format(Locale.ROOT, it) })
}

class Tlv(val type: Int, val data: ByteArray)

data class WatchBattery(val percent: Int, val isCharging: Boolean, val isPowerSaving: Boolean = false)

data class WatchDeviceInfo(
    /** Null unless the watch reported all five version parts. */
    val version: String?,
    val deviceId: String?,
    val deviceType: String?,
    val mac: String?,
    val watchfaceId: String?,
    val battery: Int?,
)

enum class MusicPlayback { PLAYING, PAUSED, NONE }

/** The protocol does not state units; seconds and percent are what its examples suggest. */
data class WatchMusicInfo(
    val playback: MusicPlayback,
    val name: String? = null,
    val volumePercent: Int = 0,
    val durationSeconds: Long = 0,
    val positionSeconds: Long = 0,
)

/** Fields left null are not sent, so the watch never shows invented readings. Temperatures are Celsius. */
data class WatchWeather(
    val city: String,
    val type: Int,
    val currentC: Int,
    val minC: Int,
    val maxC: Int,
    val humidityPercent: Int? = null,
    val feelsLikeC: Int? = null,
    val uvIndex: Int? = null,
    val visibility: Long? = null,
    val pressure: Long? = null,
    val windScale: Int? = null,
    val forecast: List<WatchForecastDay> = emptyList(),
)

data class WatchForecastDay(val type: Int, val minC: Int, val maxC: Int)

/** Active hours and weekdays of a reminder. Bit 0 of [daysMask] is Monday and bit 6 is Sunday. */
data class ReminderSchedule(
    val enabled: Boolean,
    val daysMask: Int = 0x7F,
    val startHour: Int = 9,
    val startMinute: Int = 0,
    val endHour: Int = 18,
    val endMinute: Int = 0,
    val intervalMinutes: Int = 60,
) {
    internal fun requireValid(maxInterval: Int) {
        require(startHour in 0..23 && startMinute in 0..59 && endHour in 0..23 && endMinute in 0..59) {
            "Invalid reminder time"
        }
        require(daysMask in 0..0x7F) { "Invalid reminder days" }
        require(intervalMinutes in (if (enabled) 1 else 0)..maxInterval) {
            "The reminder interval must be between 1 and $maxInterval minutes"
        }
    }
}

/** The lock code of the watch. [passcode] may be set while the lock is off, and is empty if there is none. */
data class WatchPasscode(val enabled: Boolean, val passcode: String) {
    /** Keeps the code out of logs. */
    override fun toString(): String = "WatchPasscode(enabled=$enabled)"
}

/** Language codes are explained by [WatchLanguages]. */
data class SupportedLanguages(val current: Int, val default: Int, val supported: List<Int>)

/** A finished workout as stored on the watch. [type] is explained by [WorkoutTypes]. */
data class WatchWorkout(
    val startMs: Long,
    /** Null if the watch sent a shorter record. */
    val endMs: Long?,
    val durationSec: Int,
    val type: Int,
    val steps: Int,
    val caloriesKcal: Double,
    val distanceMeters: Double,
    /** Null without a reading, like [maxBpm]. */
    val averageBpm: Int?,
    val maxBpm: Int?,
)

enum class WorkoutAction(val code: Int) { START(1), PAUSE(2), STOP(3), RESUME(4) }

/** Watch behaviours that can be switched off. [bit] is the position in the feature mask. */
enum class FeatureSwitch(val bit: Int, val label: String) {
    ANTI_LOST(0, "Anti-lost alert"),
    AUTO_SYNC(1, "Automatic sync"),
    SLEEP(2, "Sleep tracking"),
    AUTO_SLEEP(3, "Automatic sleep detection"),
    CALLS_REMIND(4, "Incoming calls"),
    MISSED_CALLS_REMIND(5, "Missed calls"),
    MESSAGE_REMIND(6, "Messages"),
    SOCIAL_REMIND(7, "Social apps"),
    EMAIL_REMIND(8, "Email"),
    CALENDAR_REMIND(9, "Calendar"),
    LONG_SIT_REMIND(10, "Inactivity reminder"),
    ENERGY_SAVING(11, "Energy saving"),
    REMIND_TWICE(12, "Repeat alerts"),
    REMIND_BELL(13, "Alert sound"),
    RAISE_TO_WAKE(14, "Raise to wake"),
    GOAL_REMIND(15, "Goal achieved"),
    REALTIME_HR(16, "Realtime heart rate"),
    SUPER_ALARM(17, "Super alarm"),
    HR_MONITOR(18, "Heart rate monitoring"),
    THREE_AXIS_SENSOR(19, "Motion sensor"),
    PAN_VIBRATION(20, "Scroll vibration"),
    FATIGUE_MONITOR(21, "Stress monitoring"),
    TOUCH_VIBRATION(22, "Touch vibration"),
    DOUBLE_CLICK_BACK(23, "Double-click to go back"),
    SCREEN_ALWAYS_ON(24, "Keep screen awake"),
    SPORT_MODE(25, "Sport mode"),
    STRESS_MONITOR(26, "Stress monitor (alternate)"),
    MOVEMENT_NOTIFY(27, "Movement notifications"),
    OFF_SCREEN_DISPLAY(28, "Always-on display (AOD)"),
    SPO2_MONITOR(29, "SpO2 monitoring"),
    LOW_BATTERY_REMINDER(31, "Low battery reminder"),
}

enum class WatchControl(val code: Int) {
    ENTER_CAMERA(11), EXIT_CAMERA(12), PHONE_FOUND(16), FIND_WATCH(34), REBOOT(38), STOP_FINDING_WATCH(54)
}

/** App icon and behaviour the watch uses for a message. Only the types this app sends are listed. */
enum class SocialType(val code: Int) {
    MISSED_CALL(0), SMS(1), EMAIL(3), CALENDAR(4), INCOMING_CALL(5), CALL_ENDED(6), WECHAT(7), VIBER(8),
    SNAPCHAT(9), WHATSAPP(10), QQ(11), FACEBOOK(12), GMAIL(14), MESSENGER(15), INSTAGRAM(16), TWITTER(17),
    LINKEDIN(18), UBER(19), LINE(20), SKYPE(21), TELEGRAM(26), SPOTIFY(28), SLACK(33), PINTEREST(35),
    NETFLIX(36), YOUTUBE(37), GOOGLE_MAPS(38), OTHER(49), OUTLOOK(57), KAKAO_TALK(80), AMAZON(81),
    TIKTOK(87), DISCORD(97), WHATSAPP_BUSINESS(117), GOOGLE_CALENDAR(169), GOOGLE_PAY(180), THREADS(216),
    ZOOM(231), MICROSOFT_TEAMS(233), GOOGLE_CHAT(241);

    companion object {
        private val BY_PACKAGE = mapOf(
            "com.google.android.apps.messaging" to SMS,
            "com.samsung.android.messaging" to SMS,
            "com.android.mms" to SMS,
            "com.tencent.mm" to WECHAT,
            "com.viber.voip" to VIBER,
            "com.snapchat.android" to SNAPCHAT,
            "com.whatsapp" to WHATSAPP,
            "com.whatsapp.w4b" to WHATSAPP_BUSINESS,
            "com.tencent.mobileqq" to QQ,
            "com.facebook.katana" to FACEBOOK,
            "com.google.android.gm" to GMAIL,
            "com.facebook.orca" to MESSENGER,
            "com.instagram.android" to INSTAGRAM,
            "com.instagram.barcelona" to THREADS,
            "com.twitter.android" to TWITTER,
            "com.linkedin.android" to LINKEDIN,
            "com.ubercab" to UBER,
            "jp.naver.line.android" to LINE,
            "com.skype.raider" to SKYPE,
            "org.telegram.messenger" to TELEGRAM,
            "com.spotify.music" to SPOTIFY,
            "com.Slack" to SLACK,
            "com.pinterest" to PINTEREST,
            "com.netflix.mediaclient" to NETFLIX,
            "com.google.android.youtube" to YOUTUBE,
            "com.google.android.apps.maps" to GOOGLE_MAPS,
            "com.microsoft.office.outlook" to OUTLOOK,
            "com.kakao.talk" to KAKAO_TALK,
            "com.amazon.mShop.android.shopping" to AMAZON,
            "com.zhiliaoapp.musically" to TIKTOK,
            "com.discord" to DISCORD,
            "com.google.android.calendar" to GOOGLE_CALENDAR,
            "com.google.android.apps.nbu.paisa.user" to GOOGLE_PAY,
            "us.zoom.videomeetings" to ZOOM,
            "com.microsoft.teams" to MICROSOFT_TEAMS,
            "com.google.android.apps.dynamite" to GOOGLE_CHAT,
        )

        fun forPackage(packageName: String): SocialType = BY_PACKAGE[packageName] ?: OTHER
    }
}

enum class MediaAction { PLAY, PAUSE, PREVIOUS, NEXT, SET_VOLUME, VOLUME_UP, VOLUME_DOWN, OPENED }

sealed class WatchEvent {
    data object FindPhoneStart : WatchEvent()
    data object FindPhoneStop : WatchEvent()
    data object CameraShutterTrigger : WatchEvent()

    /** [volume] is set only for [MediaAction.SET_VOLUME]. */
    data class MediaControl(val action: MediaAction, val volume: Int? = null) : WatchEvent()

    /**
     * A reply chosen on the watch. The protocol names no notification or message ID: [contact] is the
     * sender if the watch announced one, and [index] is a leading byte whose meaning is unconfirmed.
     */
    data class QuickReply(val index: Int, val text: String, val contact: String? = null) : WatchEvent()
    data class BatteryUpdate(val battery: WatchBattery) : WatchEvent()
    data class Unknown(val cmd: Int, val payload: List<Byte>) : WatchEvent()
}

/** [hrv] counts the combined records that hold fatigue, stress and SpO2; see [HrvRecord]. */
data class HistoryCounts(val steps: Int, val sleep: Int, val heartRate: Int, val hrv: Int = 0)

/** [stress] and [spO2] are null when the watch sent a shorter record. */
data class HrvRecord(val timestampMs: Long, val fatigue: Int, val stress: Int?, val spO2: Int?)
data class TimedValue(val timestampMs: Long, val value: Int)
data class StepSample(val timestampMs: Long, val steps: Int, val caloriesKcal: Double, val distanceMeters: Double)
data class SleepPoint(val timestampMs: Long, val state: Int)
data class ActivityHead(val packetSequence: Int, val byteCount: Long, val packetCount: Int)

/** An alarm as stored on the watch. [id] is the watch's own number and may start anywhere. */
data class StoredAlarm(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val daysMask: Int = 0,
    val enabled: Boolean = false,
    val label: String = "",
    /** Day a one-time alarm rings. The watch works it out itself. */
    val date: LocalDate? = null,
    val snoozeMinutes: Int = 0,
) {
    fun toWatchAlarm(slotIndex: Int) = WatchAlarm(slotIndex, hour, minute, daysMask, enabled, label)
}

/** How many reminders and alarms the watch holds. */
data class AlarmCounts(val reminders: Int, val alarms: Int)

data class VibrationSettings(val enabled: Boolean, val intensity: Int) {
    /** The intensity, or 0 while vibration is off. */
    val level: Int get() = if (enabled) intensity else 0
}

enum class GoalType(val code: Int) {
    STEPS(0), CALORIES(1), DISTANCE(2), SLEEP(3), DURATION(4), OUTDOOR_DISTANCE(5), OUTDOOR_DISTANCE_MILES(6)
}

/** [steps] is in steps. The other values are the watch's raw numbers, whose units it does not state. */
data class WatchGoals(val steps: Int, val calories: Int, val distance: Int, val sleep: Int, val duration: Int)

enum class Gender(val code: Int) { MALE(0), FEMALE(1), UNKNOWN(2) }

/** [birthDate] is null when the watch did not report a valid one. */
data class WatchUserInfo(
    val gender: Gender,
    val age: Int,
    val heightCm: Int,
    val weightKg: Int,
    val birthDate: LocalDate? = null,
)

data class HeartRateAlarm(val enabled: Boolean, val maxBpm: Int, val minBpm: Int)

/** Do Not Disturb configuration reported by `GET 15 00`. */
data class WatchDndState(
    val scheduled: Boolean,
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int,
    val endMinute: Int,
    val allDay: Boolean,
) {
    /** Whether DND is active at [now] (all-day or inside the scheduled window). */
    fun isActiveAt(now: LocalTime = LocalTime.now()): Boolean {
        if (allDay) return true
        if (!scheduled) return false
        val start = startHour * 60 + startMinute
        val end = endHour * 60 + endMinute
        val current = now.hour * 60 + now.minute
        return if (start <= end) current in start until end else current >= start || current < end
    }
}

/** Common switch bitmask reported by `GET 91 00` (`CommonSwCmdCB`). */
data class WatchCommonSwitches(val rawMask: Long) {
    val theatreMode: Boolean get() = (rawMask shr 5) and 1L == 1L
    val energySaving: Boolean get() = (rawMask shr 6) and 1L == 1L
}

/**
 * Joins notifications into frames. A frame may span several notifications and one notification may
 * hold several frames. Bytes that cannot start a valid frame are skipped.
 */
class FrameReassembler {
    private var buffer = ByteArray(0)

    @Synchronized
    fun append(chunk: ByteArray): List<WatchFrame> {
        buffer += chunk
        val frames = mutableListOf<WatchFrame>()
        var position = 0
        while (position < buffer.size) {
            if (buffer[position] != Kw333Protocol.HEADER) {
                position++
                continue
            }
            if (buffer.size - position < 5) break
            val total = buffer.u16(position + 3) + Kw333Protocol.FRAME_OVERHEAD
            if (buffer.size - position < total) break
            val frame = Kw333Protocol.decode(buffer.copyOfRange(position, position + total))
            if (frame == null) {
                position++
            } else {
                frames += frame
                position += total
            }
        }
        buffer = buffer.copyOfRange(position, buffer.size)
        return frames
    }

    @Synchronized
    fun reset() {
        buffer = ByteArray(0)
    }
}

/** Encoders and parsers for the watch's control protocol, as documented in tools/PROTOCOL_SPEC.md. */
object Kw333Protocol {
    val SERVICE_UUID: UUID = UUID.fromString("00006006-0000-1000-8000-00805f9b34fb")

    /** Get and set requests. */
    val TX_UUID: UUID = UUID.fromString("00008001-0000-1000-8000-00805f9b34fb")

    /** Replies to requests written to [TX_UUID]. */
    val RX_UUID: UUID = UUID.fromString("00008002-0000-1000-8000-00805f9b34fb")

    /** Phone-to-watch messages that get no reply. */
    val TX_NO_REPLY_UUID: UUID = UUID.fromString("00008003-0000-1000-8000-00805f9b34fb")

    /** Events started by the watch. */
    val RX_EVENT_UUID: UUID = UUID.fromString("00008004-0000-1000-8000-00805f9b34fb")

    const val HEADER: Byte = 0x6F
    const val TRAILER: Byte = 0x8F.toByte()
    const val FRAME_OVERHEAD = 6

    const val TYPE_GET = 0x70
    const val TYPE_SET = 0x71
    const val TYPE_NO_REPLY = 0x80
    const val TYPE_NO_REPLY_ALT = 0x81

    const val ACTIVITY_SLEEP = 3
    const val ACTIVITY_HEART_RATE = 4
    const val ACTIVITY_STRESS = 5
    const val ACTIVITY_SPO2 = 6
    const val ACTIVITY_STEPS = 7

    /** Activity type of steps in time-range queries, which differs from [ACTIVITY_STEPS]. */
    const val RANGE_ACTIVITY_STEPS = 1

    /** The vendor app's limit for this watch; its firmware rejects longer lists. */
    const val MAX_ALARMS = 10
    const val DEFAULT_ALARM_LABEL = "Alarm"
    const val DEFAULT_SNOOZE_MINUTES = 2

    /** [setDisplayDuration] value that keeps the screen on. */
    const val DISPLAY_ALWAYS_ON = 0xFFFF
    const val STEP_GOAL_UNIT = 100

    /** Limit for favorites in this app. The protocol allows more, but the watch's own limit is unknown. */
    const val MAX_CONTACTS = 20

    /** Longest phone number the vendor app sends as a contact. */
    const val MAX_CONTACT_PHONE_LENGTH = 19
    const val MAX_EMERGENCY_PHONE_BYTES = 20

    /** Number of message types in the social app mask, one bit each. */
    const val SOCIAL_TYPE_COUNT = 256

    /** Status codes of a rejected set request. */
    const val STATUS_INVALID = 1
    const val STATUS_UNSUPPORTED = 2
    const val STATUS_BUSY = 0x3A

    const val CMD_CONTACTS = 0x06

    /** Device information, and also the lock code. */
    const val CMD_DEVICE = 0x03
    private const val CMD_BRIGHTNESS = 0x07
    private const val CMD_VOLUME = 0x09
    private const val CMD_LANGUAGE = 0x0B
    private const val CMD_UNIT = 0x0C
    private const val CMD_RESET = 0x0D
    private const val CMD_TIME_FORMAT_AND_SOS = 0x0F
    private const val CMD_WATCHFACE_NAME = 0x11
    private const val CMD_DND = 0x15
    private const val CMD_CONTROL = 0x1A
    private const val CMD_WEATHER_UNIT = 0x22
    private const val CMD_DISPLAY_DURATION = 0x25
    private const val CMD_USER_INFO = 0x30
    private const val CMD_WEAR_HABIT = 0x31
    private const val CMD_DEVICE_STATE = 0x41
    private const val STATE_WORKOUT = 0x00
    private const val STATE_ALBUM_FREE_KB = 0x04
    private const val STATE_ALBUM_IDS = 0x08
    private const val CMD_GOAL = 0x50
    private const val CMD_HEART_RATE_ALARM = 0x5D
    private const val CMD_SEDENTARY = 0x5E
    private const val CMD_MONITOR_SETTING = 0x63
    private const val FILES_DELETE_ALL_PHOTOS = 0x05
    private const val FILES_DELETE_PHOTOS = 0x06
    private const val CMD_WORKOUT_COUNT = 0x66
    private const val CMD_WORKOUTS = 0x67
    private const val CMD_WORKOUT_CONTROL = 0x6E
    private const val MONITOR_VIBRATION = 0x14
    private const val CMD_FEATURE_SWITCHES = 0x90
    private const val CMD_COMMON_SWITCHES = 0x91
    private const val CMD_ALARMS = 0x9C
    private const val CMD_DRINK_WATER = 0x9D
    private const val CMD_SOCIAL_APPS = 0x9E
    private const val CMD_ACTIVITY_PACKED = 0xBD
    private const val CMD_ACTIVITY_RANGE = 0xBE
    private const val CMD_MUSIC = 0xD0
    private const val CMD_QUICK_REPLIES = 0xDB

    private const val MAX_TITLE_BYTES = 90
    private const val MAX_CONTENT_BYTES = 357
    private const val MAX_PHONE_BYTES = 64
    private const val MAX_REPLY_BYTES = 100
    private const val MAX_BATCH_BYTES = 247
    private const val MAX_CONTACT_NAME_BYTES = 60
    private const val MAX_CONTACT_NUMBER_BYTES = 24
    private const val MAX_SONG_BYTES = 252
    private const val MAX_LABEL_BYTES = 60

    /** The firmware prints the code with four digits. */
    const val PASSCODE_LENGTH = 4
    private const val PASSCODE = 0x10
    private const val PASSCODE_DELETE = 0x11
    private const val PASSCODE_AND_SWITCH = 0x12

    /** More IDs than this do not fit the one-byte length of a delete request. */
    private const val MAX_PHOTOS_PER_DELETE = 63
    private const val MIN_WORKOUT_BYTES = 23

    private val MESSAGE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)

    // region Frames

    fun encode(cmd: Int, type: Int, payload: ByteArray): ByteArray {
        require(payload.size <= 0xFFFF) { "Payload of ${payload.size} bytes is too long" }
        return bytes {
            write(HEADER.toInt())
            u8(cmd)
            u8(type)
            u16(payload.size)
            write(payload)
            write(TRAILER.toInt())
        }
    }

    /** Returns null unless [frame] is exactly one well-formed frame. */
    fun decode(frame: ByteArray): WatchFrame? {
        if (frame.size < FRAME_OVERHEAD || frame.first() != HEADER || frame.last() != TRAILER) return null
        if (frame.u16(3) + FRAME_OVERHEAD != frame.size) return null
        return WatchFrame(frame.u8(1), frame.u8(2), frame.copyOfRange(5, frame.size - 1))
    }

    /** Status of the reply to a set request (0 = success), or null if [frame] is not that reply. */
    fun parseAck(frame: WatchFrame, requestCmd: Int): Int? =
        if (frame.payload.size == 2 && frame.payload.u8(0) == requestCmd) frame.payload.u8(1) else null

    private fun get(cmd: Int, vararg payload: Int) = encode(cmd, TYPE_GET, payload.toByteArray())
    private fun set(cmd: Int, vararg payload: Int) = encode(cmd, TYPE_SET, payload.toByteArray())

    // endregion
    // region Device information and time

    fun getBattery(): ByteArray = get(0x08, 0x00)

    fun parseBattery(payload: ByteArray): Int? = payload.firstOrNull()?.toInt()?.takeIf { it in 0..100 }

    fun getBatteryAndState(): ByteArray = get(0x08, 0x01)

    fun parseBatteryAndState(payload: ByteArray): WatchBattery? {
        if (payload.size < 2 || payload.u8(1) > 100) return null
        return WatchBattery(
            percent = payload.u8(1),
            isCharging = payload.u8(0) == 1,
            isPowerSaving = payload.size >= 3 && payload.u8(2) == 1,
        )
    }

    fun getFirmwareVersion(): ByteArray = get(0x03, 0x07)

    fun parseFirmwareVersion(payload: ByteArray): String? =
        payload.drop(1).toByteArray().toString(Charsets.ISO_8859_1).trim('\u0000', ' ').ifEmpty { null }

    fun getDeviceInfo(): ByteArray = get(0x03, 0x08)

    fun parseDeviceInfo(payload: ByteArray): WatchDeviceInfo {
        val fields = parseTlvs(payload, offset = 1).associate { it.type to it.data }
        fun text(type: Int) = fields[type]?.toString(Charsets.UTF_8)?.trim('\u0000')?.ifEmpty { null }
        fun dotted(type: Int) = fields[type]?.joinToString(".")
        val build = fields[0x05]?.firstOrNull()?.let { "%02d".format(Locale.ROOT, it) }
        val parts = listOf(dotted(0x01), dotted(0x02), dotted(0x03), dotted(0x04), build)
        return WatchDeviceInfo(
            version = if (parts.any { it == null }) null else "V${parts[0]}R${parts[1]}T${parts[2]}H${parts[3]}B${parts[4]}",
            deviceId = text(0x0F),
            deviceType = text(0x10),
            mac = fields[0x16]?.joinToString(":") { "%02X".format(Locale.ROOT, it) },
            watchfaceId = text(0x1A),
            battery = fields[0x1B]?.takeIf { it.isNotEmpty() }?.uintLe()?.toInt(),
        )
    }

    fun setDeviceTime(time: ZonedDateTime, use24Hour: Boolean): ByteArray {
        val offsetSeconds = time.offset.totalSeconds
        return set(
            0x04,
            time.year and 0xFF, time.year shr 8, time.monthValue, time.dayOfMonth,
            time.hour, time.minute, time.second,
            if (use24Hour) 1 else 2,
            0,
            if (offsetSeconds > 0) 1 else 0,
            abs(offsetSeconds) / 3600,
            abs(offsetSeconds) % 3600 / 60,
        )
    }

    // endregion
    // region Notifications, replies and media

    /** [phone] is only sent for incoming calls. Long texts are shortened with "...". */
    fun pushMessage(
        id: Int,
        type: SocialType,
        title: String,
        content: String,
        time: LocalDateTime,
        phone: String? = null,
    ): ByteArray {
        val body = bytes {
            u32(id.toLong())
            u8(0)
            // Unlike every other list in this protocol, these fields put the length before the tag.
            messageField(1, byteArrayOf(type.code.toByte()))
            messageField(2, title.toUtf8(MAX_TITLE_BYTES, ellipsis = true))
            if (type == SocialType.INCOMING_CALL && !phone.isNullOrEmpty()) {
                messageField(5, phone.toUtf8(MAX_PHONE_BYTES))
            }
            messageField(3, content.toUtf8(MAX_CONTENT_BYTES, ellipsis = true))
            messageField(4, MESSAGE_TIME.format(time).toByteArray(Charsets.US_ASCII))
        }
        return encode(0x79, TYPE_SET, bytes { u16(body.size); write(body) })
    }

    private fun ByteArrayOutputStream.messageField(tag: Int, data: ByteArray) {
        u16(data.size + 1)
        u8(tag)
        write(data)
    }

    /**
     * Frames that replace the watch's reply list; each needs its own acknowledgement.
     *
     * Texts over 100 bytes are cut on a character boundary. The vendor SDK cuts mid-character and then
     * computes the CRC over different bytes than it sends; a clean cut keeps text and CRC consistent.
     */
    fun setQuickReplies(replies: List<String>): List<ByteArray> {
        val texts = replies.map { it.trim().toUtf8(MAX_REPLY_BYTES) }.filter { it.isNotEmpty() }
        require(texts.size <= 0xFF) { "Too many quick replies" }
        if (texts.isEmpty()) return listOf(set(CMD_QUICK_REPLIES, 0x03, 0x03, 0x00))
        val items = texts.mapIndexed { index, text ->
            bytes {
                u8(0x01)
                u8(text.size + 4)
                u8(index)
                u8(index + 1)
                u16(crc16(text))
                write(text)
            }
        }
        return batch(items, MAX_BATCH_BYTES).map { batch ->
            encode(CMD_QUICK_REPLIES, TYPE_SET, bytes {
                u8(0x03)
                u8(0x00)
                u8(0x01)
                u8(texts.size)
                batch.forEach { write(it) }
            })
        }
    }

    /** CRC-16/CCITT-FALSE, used only for quick replies. */
    fun crc16(data: ByteArray): Int {
        var crc = 0xFFFF
        for (byte in data) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
            crc = crc and 0xFFFF
        }
        return crc
    }

    /** Written to [TX_NO_REPLY_UUID]. */
    fun setDeviceMusicInfo(info: WatchMusicInfo): ByteArray = encode(CMD_MUSIC, TYPE_NO_REPLY, bytes {
        u8(0x03)
        if (info.playback == MusicPlayback.NONE) {
            tlv(0xFF, ByteArray(0))
            return@bytes
        }
        tlv(0x00, if (info.playback == MusicPlayback.PLAYING) 0 else 1)
        info.name?.let { tlv(0x01, it.toUtf8(MAX_SONG_BYTES)) }
        tlv(0x02, info.volumePercent.coerceIn(0, 100))
        tlv(0x03, bytes { u32(info.durationSeconds) })
        tlv(0x04, bytes { u32(info.positionSeconds) })
    })

    /** Older, shorter form of [setDeviceMusicInfo]. Written to [TX_NO_REPLY_UUID]. */
    fun setMusicState(playback: MusicPlayback, name: String = ""): ByteArray = encode(CMD_MUSIC, TYPE_NO_REPLY, bytes {
        when (playback) {
            MusicPlayback.NONE -> u8(0xFF)
            MusicPlayback.PLAYING, MusicPlayback.PAUSED -> {
                u8(if (playback == MusicPlayback.PLAYING) 0 else 1)
                write(name.toUtf8(MAX_SONG_BYTES))
            }
        }
    })

    // endregion
    // region Control, switches and monitoring

    fun controlDevice(control: WatchControl): ByteArray = set(CMD_CONTROL, control.code)

    /** Tells the watch that its SMS contact event arrived. Written to [TX_NO_REPLY_UUID]. */
    fun acknowledgeSmsContact(): ByteArray = encode(0x01, TYPE_NO_REPLY_ALT, intArrayOf(CMD_SMS_CONTACT, 0x01).toByteArray())

    fun getFeatureSwitches(): ByteArray = get(CMD_FEATURE_SWITCHES, 0x00)

    /** The reply's mask starts at byte 0, unlike the request built by [setFeatureSwitches]. */
    fun parseFeatureSwitches(payload: ByteArray): Long? =
        if (payload.isEmpty()) null else payload.copyOf(minOf(payload.size, 4)).uintLe()

    /** Replaces all switches at once, so [mask] must start from the watch's current one. */
    fun setFeatureSwitches(mask: Long): ByteArray = encode(CMD_FEATURE_SWITCHES, TYPE_SET, bytes {
        u8(0x00)
        u32(mask)
    })

    /**
     * Changes a single switch without rewriting other bits (`SetFeatureSwitch`). Preferred over
     * [setFeatureSwitches] because temporary overrides (e.g. DND pausing Raise to Wake) make the
     * read-back mask differ from the watch's saved settings.
     */
    fun setFeatureSwitch(switch: FeatureSwitch, enabled: Boolean): ByteArray =
        set(CMD_FEATURE_SWITCHES, 0x01, switch.bit, if (enabled) 1 else 0)

    fun getDoNotDisturb(): ByteArray = get(CMD_DND, 0x00)

    fun parseDoNotDisturb(payload: ByteArray): WatchDndState? {
        if (payload.size < 6) return null
        return WatchDndState(
            scheduled = payload.u8(0) != 0,
            startHour = payload.u8(1),
            startMinute = payload.u8(2),
            endHour = payload.u8(3),
            endMinute = payload.u8(4),
            allDay = payload.u8(5) != 0,
        )
    }

    fun getCommonSwitches(): ByteArray = get(CMD_COMMON_SWITCHES, 0x00)

    fun parseCommonSwitches(payload: ByteArray): WatchCommonSwitches? =
        if (payload.isEmpty()) null else WatchCommonSwitches(payload.copyOf(minOf(payload.size, 4)).uintLe())

    fun switchesFromMask(mask: Long): Map<FeatureSwitch, Boolean> =
        FeatureSwitch.entries.associateWith { mask shr it.bit and 1L == 1L }

    fun applySwitches(mask: Long, changes: Map<FeatureSwitch, Boolean>): Long =
        changes.entries.fold(mask) { result, (switch, enabled) ->
            val bit = 1L shl switch.bit
            if (enabled) result or bit else result and bit.inv()
        }

    fun getSocialAppSwitches(): ByteArray = get(CMD_SOCIAL_APPS, 0x00)

    /** The enabled [SocialType] codes, or null if [payload] is not a full mask. */
    fun parseSocialAppSwitches(payload: ByteArray): Set<Int>? {
        if (payload.size != SOCIAL_TYPE_COUNT / 8) return null
        return (0 until SOCIAL_TYPE_COUNT).filterTo(mutableSetOf()) { payload.u8(it / 8) shr (it % 8) and 1 == 1 }
    }

    /**
     * Replaces the watch's own per-app filter: it shows only messages whose [SocialType] code is in
     * [enabledTypes]. Unlike the reply, the request has two bytes before the mask.
     */
    fun setSocialAppSwitches(enabledTypes: Set<Int>): ByteArray {
        val mask = ByteArray(SOCIAL_TYPE_COUNT / 8)
        for (type in enabledTypes) {
            require(type in 0 until SOCIAL_TYPE_COUNT) { "Invalid social type $type" }
            mask[type / 8] = (mask.u8(type / 8) or (1 shl (type % 8))).toByte()
        }
        return encode(CMD_SOCIAL_APPS, TYPE_SET, byteArrayOf(0x00, 0x00) + mask)
    }

    fun setHeartrateMonitorInterval(interval: Int): ByteArray = set(0x5C, interval.requireByte())
    fun setSpO2MonitorInterval(interval: Int): ByteArray = set(CMD_MONITOR_SETTING, 0x01, 0x01, interval.requireByte())
    fun setStressMonitorInterval(interval: Int): ByteArray = set(CMD_MONITOR_SETTING, 0x02, 0x01, interval.requireByte())

    fun setAutoDetectWorkoutsSwitch(enabled: Boolean): ByteArray =
        set(CMD_MONITOR_SETTING, 0x15, 0x01, if (enabled) 1 else 0)

    fun getSedentaryReminder(): ByteArray = get(CMD_SEDENTARY, 0x00)

    fun parseSedentaryReminder(payload: ByteArray): ReminderSchedule? {
        if (payload.size < 6) return null
        return ReminderSchedule(
            enabled = payload.u8(0) and 0x80 != 0,
            daysMask = payload.u8(0) and 0x7F,
            startHour = payload.u8(2),
            startMinute = payload.u8(3),
            endHour = payload.u8(4),
            endMinute = payload.u8(5),
            intervalMinutes = payload.u8(1),
        )
    }

    fun setSedentaryReminder(schedule: ReminderSchedule): ByteArray {
        schedule.requireValid(maxInterval = 0xFF)
        return set(
            CMD_SEDENTARY,
            schedule.daysMask or (if (schedule.enabled) 0x80 else 0),
            schedule.intervalMinutes,
            schedule.startHour, schedule.startMinute,
            schedule.endHour, schedule.endMinute,
            0x01, 0x00,
        )
    }

    fun getDrinkWaterReminder(): ByteArray = get(CMD_DRINK_WATER, 0x00)

    /** The payload is a mode byte and the on/off byte, then the same fields as in the set request. */
    fun parseDrinkWaterReminder(payload: ByteArray): ReminderSchedule? {
        if (payload.size < 2) return null
        val fields = parseTlvs(payload, offset = 2).associate { it.type to it.data }
        val start = fields[0x00]?.takeIf { it.size >= 2 } ?: return null
        val end = fields[0x01]?.takeIf { it.size >= 2 } ?: return null
        val interval = fields[0x02]?.takeIf { it.size >= 2 } ?: return null
        return ReminderSchedule(
            enabled = payload.u8(1) != 0,
            daysMask = (fields[0x04]?.firstByte() ?: 0) and 0x7F,
            startHour = start.u8(0),
            startMinute = start.u8(1),
            endHour = end.u8(0),
            endMinute = end.u8(1),
            intervalMinutes = interval.u16(0),
        )
    }

    fun setDrinkWaterReminder(schedule: ReminderSchedule, durationMinutes: Int = 10): ByteArray {
        schedule.requireValid(maxInterval = 0xFFFF)
        return encode(CMD_DRINK_WATER, TYPE_SET, bytes {
            u8(0x00)
            u8(if (schedule.enabled) 1 else 0)
            tlv(0x00, schedule.startHour, schedule.startMinute)
            tlv(0x01, schedule.endHour, schedule.endMinute)
            tlv(0x02, bytes { u16(schedule.intervalMinutes) })
            tlv(0x03, bytes { u16(durationMinutes) })
            tlv(0x04, schedule.daysMask)
        })
    }

    // endregion
    // region Display and hardware settings

    fun getBrightness(): ByteArray = get(CMD_BRIGHTNESS, 0x00)
    fun parseBrightness(payload: ByteArray): Int? = payload.firstByte()

    /** The watch may round [percent] to one of its few brightness steps. */
    fun setBrightness(percent: Int): ByteArray {
        require(percent in 0..100) { "Brightness must be between 0 and 100" }
        return set(CMD_BRIGHTNESS, percent)
    }

    fun getDisplayDuration(): ByteArray = get(CMD_DISPLAY_DURATION, 0x00)

    fun parseDisplayDuration(payload: ByteArray): Int? =
        if (payload.isEmpty()) null else payload.copyOf(minOf(payload.size, 2)).uintLe().toInt()

    /** [seconds] may also be [DISPLAY_ALWAYS_ON]. Firmware V1.2.0B49 uses only the low byte. */
    fun setDisplayDuration(seconds: Int): ByteArray {
        require(seconds in 1..0xFFFF) { "Invalid display duration $seconds" }
        return set(CMD_DISPLAY_DURATION, seconds and 0xFF, seconds shr 8)
    }

    fun getVibrationSettings(): ByteArray = get(CMD_MONITOR_SETTING, MONITOR_VIBRATION)

    fun parseVibrationSettings(payload: ByteArray): VibrationSettings? =
        parseTlvs(payload).firstOrNull { it.type == MONITOR_VIBRATION && it.data.size >= 2 }
            ?.let { VibrationSettings(enabled = it.data.u8(0) > 0, intensity = it.data.u8(1)) }

    fun setVibrationSettings(settings: VibrationSettings): ByteArray =
        set(CMD_MONITOR_SETTING, MONITOR_VIBRATION, 0x02, if (settings.enabled) 1 else 0, settings.intensity.requireByte())

    fun getVolume(): ByteArray = get(CMD_VOLUME, 0x00)
    fun parseVolume(payload: ByteArray): Int? = payload.firstByte()
    fun setVolume(level: Int): ByteArray = set(CMD_VOLUME, level.requireByte())

    fun getWearHabit(): ByteArray = get(CMD_WEAR_HABIT, 0x00)

    /** True if the watch is worn on the right wrist. */
    fun parseWearHabit(payload: ByteArray): Boolean? = payload.firstByte()?.let { it != 0 }
    fun setWearHabit(rightWrist: Boolean): ByteArray = set(CMD_WEAR_HABIT, if (rightWrist) 1 else 0)

    // endregion
    // region Language and passcode

    fun getLanguage(): ByteArray = get(CMD_LANGUAGE, 0x00)
    fun parseLanguage(payload: ByteArray): Int? = payload.firstByte()
    fun setLanguage(code: Int): ByteArray = set(CMD_LANGUAGE, code.requireByte())

    fun getSupportedLanguages(): ByteArray = get(CMD_LANGUAGE, 0x01)

    /** Null for replies too short to hold a list, which the vendor SDK ignores too. */
    fun parseSupportedLanguages(payload: ByteArray): SupportedLanguages? {
        if (payload.size <= 3) return null
        return SupportedLanguages(
            current = payload.u8(0),
            default = payload.u8(1),
            supported = (2 until payload.size).map { payload.u8(it) }.distinct(),
        )
    }

    fun getPasscodeAndSwitch(): ByteArray = get(CMD_DEVICE, PASSCODE_AND_SWITCH)

    /** The first byte repeats the sub-command. A reply without digits means that no code is set. */
    fun parsePasscodeAndSwitch(payload: ByteArray): WatchPasscode? = when {
        payload.isEmpty() -> null
        payload.size <= 2 -> WatchPasscode(enabled = false, passcode = "")
        else -> WatchPasscode(enabled = payload.u8(1) != 0, passcode = passcodeText(payload, offset = 2))
    }

    /** [passcode] may only be empty when turning the lock off. */
    fun setPasscodeAndSwitch(enabled: Boolean, passcode: String): ByteArray {
        if (enabled || passcode.isNotEmpty()) requirePasscode(passcode)
        return encode(CMD_DEVICE, TYPE_SET, bytes {
            u8(PASSCODE_AND_SWITCH)
            u8(if (enabled) 1 else 0)
            write(passcode.toByteArray(Charsets.US_ASCII))
        })
    }

    /** The older variant without a switch, which is the one the vendor app sends: a code means locked. */
    fun getPasscode(): ByteArray = get(CMD_DEVICE, PASSCODE)

    fun parsePasscode(payload: ByteArray): WatchPasscode? {
        if (payload.isEmpty()) return null
        val passcode = passcodeText(payload, offset = 1)
        return WatchPasscode(enabled = passcode.isNotEmpty(), passcode = passcode)
    }

    fun setPasscode(passcode: String): ByteArray {
        requirePasscode(passcode)
        return encode(CMD_DEVICE, TYPE_SET, bytes { u8(PASSCODE); write(passcode.toByteArray(Charsets.US_ASCII)) })
    }

    fun deletePasscode(): ByteArray = set(CMD_DEVICE, PASSCODE_DELETE)

    /** Whether [subCommand] of [CMD_DEVICE] concerns the lock code, which must not be logged. */
    fun isPasscodeCommand(subCommand: Int): Boolean = subCommand in PASSCODE..PASSCODE_AND_SWITCH

    private fun passcodeText(payload: ByteArray, offset: Int) =
        payload.copyOfRange(offset, payload.size).toString(Charsets.ISO_8859_1).trim('\u0000', ' ')

    /** A code the watch cannot ask for would lock the user out until a factory reset. */
    private fun requirePasscode(passcode: String) =
        require(passcode.length == PASSCODE_LENGTH && passcode.all { it in '0'..'9' }) {
            "The passcode must have $PASSCODE_LENGTH digits"
        }

    // endregion
    // region Units, goals and user

    fun getUnit(): ByteArray = get(CMD_UNIT, 0x00)

    /** True for imperial units. */
    fun parseUnit(payload: ByteArray): Boolean? = payload.firstByte()?.let { it == 1 }
    fun setUnit(imperial: Boolean): ByteArray = set(CMD_UNIT, if (imperial) 1 else 0)

    fun getWeatherUnit(): ByteArray = get(CMD_WEATHER_UNIT, 0x01)

    /**
     * True for Fahrenheit. The vendor SDK reads the first byte, but firmware V1.2.0B49 repeats the
     * sub-command there and puts the unit second, so a two-byte reply is read that way.
     */
    fun parseWeatherUnit(payload: ByteArray): Boolean? = when {
        payload.isEmpty() -> null
        payload.size >= 2 && payload.u8(0) == 0x01 -> payload.u8(1) == 1
        else -> payload.u8(0) == 1
    }

    fun setWeatherUnit(fahrenheit: Boolean): ByteArray = set(CMD_WEATHER_UNIT, 0x01, if (fahrenheit) 1 else 0)

    fun getTimeFormat(): ByteArray = get(CMD_TIME_FORMAT_AND_SOS, 0x01)

    /** True for the 24-hour clock. */
    fun parseTimeFormat(payload: ByteArray): Boolean? =
        when (parseTlvs(payload).firstOrNull { it.type == 0x01 }?.data?.firstByte()) {
            1 -> true
            2 -> false
            else -> null
        }

    fun setTimeFormat(use24Hour: Boolean): ByteArray =
        set(CMD_TIME_FORMAT_AND_SOS, 0x01, 0x01, if (use24Hour) 1 else 2)

    fun getGoals(): ByteArray = get(CMD_GOAL, 0x00)

    /** Each goal is a 16-bit value followed by a flag byte. */
    fun parseGoals(payload: ByteArray): WatchGoals? {
        if (payload.size < 15) return null
        return WatchGoals(
            steps = payload.u16(0) * STEP_GOAL_UNIT,
            calories = payload.u16(3),
            distance = payload.u16(6),
            sleep = payload.u16(9),
            duration = payload.u16(12),
        )
    }

    /** [value] is the raw number the watch stores; use [setStepGoal] for steps. */
    fun setGoal(type: GoalType, value: Int): ByteArray {
        require(value in 0..0xFFFF) { "Goal $value is out of range" }
        // The watch ignores the goal if the last byte is zero.
        return set(CMD_GOAL, type.code, value and 0xFF, value shr 8, 0x01)
    }

    /** The watch counts step goals in hundreds, so [steps] is rounded to the nearest one. */
    fun setStepGoal(steps: Int): ByteArray {
        require(steps in STEP_GOAL_UNIT..0xFFFF * STEP_GOAL_UNIT) { "Step goal must be at least $STEP_GOAL_UNIT" }
        return setGoal(GoalType.STEPS, roundStepGoal(steps) / STEP_GOAL_UNIT)
    }

    fun roundStepGoal(steps: Int): Int = (steps + STEP_GOAL_UNIT / 2) / STEP_GOAL_UNIT * STEP_GOAL_UNIT

    fun getUserInfo(): ByteArray = get(CMD_USER_INFO, 0x00)

    fun parseUserInfo(payload: ByteArray): WatchUserInfo? {
        if (payload.size < 5) return null
        return WatchUserInfo(
            gender = Gender.entries.firstOrNull { it.code == payload.u8(0) } ?: Gender.UNKNOWN,
            age = payload.u8(1),
            heightCm = payload.u8(2),
            weightKg = payload.u16(3),
            birthDate = if (payload.size >= 9) dateOrNull(payload.u16(5), payload.u8(7), payload.u8(8)) else null,
        )
    }

    fun setUserInfo(info: WatchUserInfo): ByteArray {
        require(info.weightKg in 0..0xFFFF) { "Invalid weight ${info.weightKg}" }
        return encode(CMD_USER_INFO, TYPE_SET, bytes {
            u8(info.gender.code)
            u8(info.age.requireByte())
            u8(info.heightCm.requireByte())
            u16(info.weightKg)
            u16(info.birthDate?.year ?: 0)
            u8(info.birthDate?.monthValue ?: 0)
            u8(info.birthDate?.dayOfMonth ?: 0)
        })
    }

    fun getHeartRateAlarm(): ByteArray = get(CMD_HEART_RATE_ALARM, 0x00)

    fun parseHeartRateAlarm(payload: ByteArray): HeartRateAlarm? =
        if (payload.size < 3) null else HeartRateAlarm(payload.u8(2) > 0, maxBpm = payload.u8(0), minBpm = payload.u8(1))

    /** The limits must be in order even when the alarm is off, or the watch rejects the request. */
    fun setHeartRateAlarm(alarm: HeartRateAlarm): ByteArray {
        require(alarm.maxBpm > alarm.minBpm) { "The upper heart rate limit must be above the lower one" }
        return set(
            CMD_HEART_RATE_ALARM,
            alarm.maxBpm.requireByte(), alarm.minBpm.requireByte(), if (alarm.enabled) 1 else 0,
        )
    }

    // endregion
    // region System

    fun rebootDevice(): ByteArray = controlDevice(WatchControl.REBOOT)

    /** Factory reset: erases everything on the watch. */
    fun resetDevice(): ByteArray = set(CMD_RESET, 0x00)

    // endregion
    // region Alarms, weather and contacts

    fun getAlarmCounts(): ByteArray = get(CMD_ALARMS, 0x00)

    fun parseAlarmCounts(payload: ByteArray): AlarmCounts? =
        if (payload.size < 2) null else AlarmCounts(reminders = payload.u8(0), alarms = payload.u8(1))

    /** The watch answers with one frame per alarm, and not at all if it has none. */
    fun getAlarms(): ByteArray = get(CMD_ALARMS, 0x03)

    fun parseAlarm(payload: ByteArray): StoredAlarm? {
        if (payload.size < 2) return null
        val fields = parseTlvs(payload, offset = 2).associate { it.type to it.data }
        val time = fields[0x04]?.takeIf { it.size >= 2 } ?: return null
        return StoredAlarm(
            id = payload.u8(1),
            hour = time.u8(0),
            minute = time.u8(1),
            daysMask = (fields[0x02]?.firstByte() ?: 0) and 0x7F,
            enabled = (fields[0x06]?.firstByte() ?: 0) != 0,
            label = fields[0x01]?.toString(Charsets.UTF_8)?.trimEnd('\u0000').orEmpty(),
            date = fields[0x03]?.takeIf { it.size >= 4 }?.let { dateOrNull(it.u16(0), it.u8(2), it.u8(3)) },
            snoozeMinutes = fields[0x08]?.firstByte() ?: 0,
        )
    }

    /** Asks for an ID that [editAlarm] can create an alarm with. */
    fun getAvailableAlarmId(): ByteArray = get(CMD_ALARMS, 0x04)
    fun parseAvailableAlarmId(payload: ByteArray): Int? = payload.firstByte()

    /**
     * Creates or updates one alarm. The vendor app uses only this to set alarms on this watch, always
     * with a label. An alarm without weekdays rings once; the watch works out the day.
     */
    fun editAlarm(
        id: Int,
        alarm: WatchAlarm,
        create: Boolean,
        snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
    ): ByteArray = encode(CMD_ALARMS, TYPE_SET, bytes {
        u8(if (create) 0x00 else 0x01)
        u8(id.requireByte())
        alarmFields(alarm.copy(label = alarm.label.ifBlank { DEFAULT_ALARM_LABEL }), snoozeMinutes.requireByte())
    })

    fun deleteAlarm(id: Int): ByteArray = set(CMD_ALARMS, 0x02, id.requireByte())

    /** Leaves the watch's reminders alone. */
    fun deleteAllAlarms(): ByteArray = set(CMD_ALARMS, 0x05)

    private fun ByteArrayOutputStream.alarmFields(alarm: WatchAlarm, snoozeMinutes: Int) {
        require(alarm.hour in 0..23 && alarm.minute in 0..59) { "Invalid alarm time ${alarm.hour}:${alarm.minute}" }
        tlv(0x00, 0x04)
        val label = alarm.label.toUtf8(MAX_LABEL_BYTES)
        if (label.isNotEmpty()) tlv(0x01, label)
        val days = alarm.daysMask and 0x7F
        if (days != 0) tlv(0x02, days)
        tlv(0x04, alarm.hour, alarm.minute)
        tlv(0x05, 0x00, 0x00)
        tlv(0x06, if (alarm.enabled) 1 else 0)
        tlv(0x07, 0x07)
        tlv(0x08, snoozeMinutes)
    }

    /** Whether [stored] holds exactly the times, weekdays and on/off states of [wanted], in any order. */
    fun alarmsMatch(wanted: List<WatchAlarm>, stored: List<StoredAlarm>): Boolean {
        fun key(hour: Int, minute: Int, days: Int, enabled: Boolean) = listOf(hour, minute, days and 0x7F, if (enabled) 1 else 0)
        val expected = wanted.map { key(it.hour, it.minute, it.daysMask, it.enabled) }.groupingBy { it }.eachCount()
        return expected == stored.map { key(it.hour, it.minute, it.daysMask, it.enabled) }.groupingBy { it }.eachCount()
    }

    /**
     * Replaces all alarms in bulk: one frame per alarm, each needing its own acknowledgement. The
     * vendor app never sends this, so [editAlarm] is the safer choice. An empty list deletes all alarms.
     */
    fun setAlarms(alarms: List<WatchAlarm>): List<ByteArray> {
        require(alarms.size <= MAX_ALARMS) { "The watch holds at most $MAX_ALARMS alarms" }
        if (alarms.isEmpty()) return listOf(deleteAllAlarms())
        return alarms.mapIndexed { index, alarm ->
            encode(CMD_ALARMS, TYPE_SET, bytes {
                u8(0x06)
                u8((alarms.size shl 4) or (index + 1))
                alarmFields(alarm, snoozeMinutes = 0)
            })
        }
    }

    fun setWeather(weather: WatchWeather): ByteArray = encode(0x78, TYPE_SET, bytes {
        tlv(0x02, weather.city.toUtf8(MAX_LABEL_BYTES))
        tlv(0x03, weather.type)
        tlv(0x04, weather.currentC)
        tlv(0x08, weather.minC)
        tlv(0x09, weather.maxC)
        weather.humidityPercent?.let { tlv(0x05, it) }
        weather.feelsLikeC?.let { tlv(0x0A, it) }
        weather.uvIndex?.let { tlv(0x0B, it) }
        weather.visibility?.let { tlv(0x11, bytes { u32(it) }) }
        weather.pressure?.let { tlv(0x0C, bytes { u32(it) }) }
        weather.windScale?.let { tlv(0x1F, it) }
        weather.forecast.forEachIndexed { index, day ->
            tlv(0x1D, index + 1, day.type and 0xFF, day.type shr 8, day.minC, day.maxC)
        }
    })

    /**
     * Converts an Open-Meteo WMO code to the watch's weather type.
     *
     * The protocol does not list these values. They are inferred from the order of the 15 weather
     * icons in the V1.2.0B49 firmware (0 = sunny ... 14 = haze) and still need checking on a watch.
     */
    fun weatherTypeFromWmo(code: Int): Int = when (code) {
        0 -> 0
        1, 2 -> 2
        3 -> 6
        45, 48 -> 14
        51, 53, 55, 61, 63 -> 11
        56, 57, 66, 67 -> 7
        65, 82 -> 10
        71, 73, 75, 77, 85, 86 -> 5
        80, 81 -> 8
        95, 96, 99 -> 12
        else -> 6
    }

    /** Number without the punctuation that phones add, as the vendor app sends it. */
    fun normalizePhone(phone: String): String =
        phone.filterIndexed { index, c -> c in '0'..'9' || c == '*' || c == '#' || (c == '+' && phone.take(index).none { it.isDigit() }) }

    /** Makes contacts safe to send. Throws if a number is empty or too long, since cutting it would misdial. */
    fun prepareContacts(contacts: List<FavoriteContact>): List<FavoriteContact> = contacts.map { contact ->
        val phone = normalizePhone(contact.phoneNumber)
        require(phone.isNotEmpty()) { "${contact.name} has no valid phone number" }
        require(phone.length <= MAX_CONTACT_PHONE_LENGTH) { "The phone number of ${contact.name} is too long for the watch" }
        contact.copy(name = contact.name.trim().ifEmpty { phone }, phoneNumber = phone)
    }

    fun getContactCount(): ByteArray = get(CMD_CONTACTS, 0x00)
    fun parseContactCount(payload: ByteArray): Int? = if (payload.size < 4) null else payload.u32(0).toIntClamped()

    /** The watch answers with one frame per contact. */
    fun getContacts(): ByteArray = get(CMD_CONTACTS, 0x01)

    fun parseContact(payload: ByteArray): FavoriteContact? {
        val fields = parseTlvs(payload).associate { it.type to it.data }
        fun text(type: Int) = fields[type]?.toString(Charsets.UTF_8)?.trimEnd('\u0000').orEmpty()
        val phone = text(0x03)
        return if (phone.isEmpty()) null else FavoriteContact(name = text(0x02).ifEmpty { phone }, phoneNumber = phone)
    }

    /**
     * Frames that replace the watch's contacts; each needs its own acknowledgement. This is the
     * variant the vendor app sends.
     */
    fun setContacts(contacts: List<FavoriteContact>, mtu: Int): List<ByteArray> {
        require(contacts.size <= 0xFF) { "Too many contacts" }
        return contactFrames(contacts, mtu, headerSize = 3, header = { tlv(0x00, contacts.size) }) { tlv(0x01, it) }
    }

    /** Like [setContacts], with a 32-bit count and index under other tags. */
    fun setContacts2(contacts: List<FavoriteContact>, mtu: Int): List<ByteArray> = contactFrames(
        contacts, mtu, headerSize = 6,
        header = { tlv(0x06, bytes { u32(contacts.size.toLong()) }) },
    ) { index -> tlv(0x05, bytes { u32(index.toLong()) }) }

    private fun contactFrames(
        contacts: List<FavoriteContact>,
        mtu: Int,
        headerSize: Int,
        header: ByteArrayOutputStream.() -> Unit,
        indexField: ByteArrayOutputStream.(Int) -> Unit,
    ): List<ByteArray> {
        if (contacts.isEmpty()) return listOf(set(CMD_CONTACTS, 0x00, 0x01, 0x00))
        val items = contacts.mapIndexed { index, contact ->
            bytes {
                indexField(index + 1)
                tlv(0x02, contact.name.toUtf8(MAX_CONTACT_NAME_BYTES))
                tlv(0x03, contact.phoneNumber.toUtf8(MAX_CONTACT_NUMBER_BYTES))
            }
        }
        val limit = minOf(mtu - GattQueue.ATT_HEADER_SIZE, MAX_BATCH_BYTES) - FRAME_OVERHEAD - headerSize
        return batch(items, limit).map { batch ->
            encode(CMD_CONTACTS, TYPE_SET, bytes {
                header()
                batch.forEach { write(it) }
            })
        }
    }

    /** The protocol can only write this contact, not read it. An empty [phone] clears it. */
    fun setEmergencyContact(name: String, phone: String): ByteArray {
        val number = normalizePhone(phone).toByteArray(Charsets.UTF_8)
        require(phone.isBlank() || number.isNotEmpty()) { "The emergency phone number is not valid" }
        require(number.size <= MAX_EMERGENCY_PHONE_BYTES) { "The emergency phone number is too long for the watch" }
        return encode(CMD_TIME_FORMAT_AND_SOS, TYPE_SET, bytes {
            tlv(0x03, bytes {
                if (number.isNotEmpty()) {
                    tlv(0x01, number)
                    val text = name.trim().toUtf8(MAX_CONTACT_NAME_BYTES)
                    if (text.isNotEmpty()) tlv(0x02, text)
                }
            })
        })
    }

    // endregion
    // region Watchfaces

    fun getWatchfaceNameList(): ByteArray = get(CMD_WATCHFACE_NAME, 0x00)

    /** Every name ends with a terminator byte, which is dropped. */
    fun parseWatchfaceNameList(payload: ByteArray): List<String> = parseTlvs(payload)
        .filter { it.type == 0x00 && it.data.isNotEmpty() }
        .map { it.data.toString(Charsets.UTF_8).trimEnd('\u0000') }
        .filter { it.isNotEmpty() }

    /** Switches by name (SetWatchfaceName). The app only learns names, never numeric IDs. */
    fun switchWatchface(name: String): ByteArray = watchfaceNameCommand(0x00, name)

    fun deleteWatchfaceByName(name: String): ByteArray = watchfaceNameCommand(0x01, name)

    private fun watchfaceNameCommand(action: Int, name: String): ByteArray {
        val data = name.toByteArray(Charsets.UTF_8)
        require(data.size in 1..0xFF) { "Invalid watchface name" }
        return encode(CMD_WATCHFACE_NAME, TYPE_SET, bytes { u8(action); tlv(0x00, data) })
    }

    // endregion
    // region Photo album

    fun getAlbumIds(): ByteArray = get(CMD_DEVICE_STATE, STATE_ALBUM_IDS)

    /** Null if the reply has no ID list, and an empty list if the album is empty. */
    fun parseAlbumIds(payload: ByteArray): List<Int>? {
        val lists = parseTlvs(payload).filter { it.type == STATE_ALBUM_IDS }
        if (lists.isEmpty()) return null
        return lists.flatMap { list -> List(list.data.size / 4) { list.data.u32(it * 4).toIntClamped() } }
    }

    fun getAlbumIdleStorage(): ByteArray = get(CMD_DEVICE_STATE, STATE_ALBUM_FREE_KB)

    /** Free space in bytes. The watch reports kilobytes. */
    fun parseAlbumIdleStorage(payload: ByteArray): Long? =
        parseTlvs(payload).firstOrNull { it.type == STATE_ALBUM_FREE_KB && it.data.isNotEmpty() }
            ?.data?.uintLe()?.times(1024)

    /** Frames that delete the photos [ids]; each needs its own acknowledgement. */
    fun deleteAlbumFiles(ids: List<Int>): List<ByteArray> = ids.chunked(MAX_PHOTOS_PER_DELETE).map { chunk ->
        encode(CMD_MONITOR_SETTING, TYPE_SET, bytes {
            tlv(FILES_DELETE_PHOTOS, bytes { chunk.forEach { u32(it.toLong()) } })
        })
    }

    fun deleteAllAlbumFiles(): ByteArray = set(CMD_MONITOR_SETTING, FILES_DELETE_ALL_PHOTOS, 0x00)

    // endregion
    // region Workouts

    fun getWorkoutCount(): ByteArray = get(CMD_WORKOUT_COUNT, 0x00)
    fun parseWorkoutCount(payload: ByteArray): Int? = payload.firstByte()

    /** The watch answers with one frame per workout, and not at all if it has none. */
    fun getWorkouts(): ByteArray = get(CMD_WORKOUTS, 0x00, 0x01)

    /** Older firmware sends shorter records, so everything after the average heart rate is optional. */
    fun parseWorkout(payload: ByteArray): WatchWorkout? {
        if (payload.size < MIN_WORKOUT_BYTES) return null
        val hasEnd = payload.size >= 30
        return WatchWorkout(
            startMs = payload.u32(2) * 1000,
            endMs = if (hasEnd) payload.u32(26) * 1000 else null,
            durationSec = payload.u32(18).toIntClamped(),
            // Types above 255 only fit the second type field, which replaces the first.
            type = when {
                payload.size >= 139 -> payload.u16(137)
                payload.size >= 31 -> payload.u8(30)
                else -> WorkoutTypes.DEFAULT
            },
            steps = payload.u32(6).toIntClamped(),
            // The vendor app divides by 1000 before showing kcal.
            caloriesKcal = payload.u32(10) / 1000.0,
            distanceMeters = payload.u32(14).toDouble(),
            averageBpm = (if (hasEnd) payload.u32(22).toIntClamped() else payload.u8(22)).takeIf { it > 0 },
            maxBpm = if (payload.size >= 68) payload.u8(67).takeIf { it > 0 } else null,
        )
    }

    /** True while a workout is running on the watch. */
    fun getWorkoutState(): ByteArray = get(CMD_DEVICE_STATE, STATE_WORKOUT)
    fun parseWorkoutState(payload: ByteArray): Boolean? =
        parseTlvs(payload).firstOrNull { it.type == STATE_WORKOUT }?.data?.firstByte()?.let { it == 1 }

    /** Starts a workout on the watch. The zero at the end asks for no live updates, as the vendor SDK does. */
    fun startWorkout(type: Int): ByteArray = encode(CMD_WORKOUT_CONTROL, TYPE_SET, bytes {
        tlv(0x01, WorkoutAction.START.code)
        tlv(0x00, type.requireByte())
        tlv(0x07, 0x00, 0x00)
    })

    /** Pauses, resumes or stops the running workout. */
    fun controlWorkout(action: WorkoutAction): ByteArray {
        require(action != WorkoutAction.START) { "Use startWorkout, which needs a type" }
        return set(CMD_WORKOUT_CONTROL, 0x01, 0x01, action.code)
    }

    // endregion
    // region Health history

    fun getActivityNum(): ByteArray = get(0x52, 0x00)

    fun parseActivityNum(payload: ByteArray): HistoryCounts? {
        if (payload.size < 4) return null
        return HistoryCounts(
            steps = payload.u16(0),
            sleep = payload.u16(2),
            heartRate = if (payload.size >= 6) payload.u16(4) else 0,
            hrv = if (payload.size >= 8) payload.u16(6) else 0,
        )
    }

    fun getHeartrates(): ByteArray = get(0x5B, 0x00, 0x00)
    fun getSports(): ByteArray = get(0x54, 0x00, 0x00)
    fun getSleepPoints(): ByteArray = get(0x56, 0x00, 0x00)

    fun parseHeartrate(payload: ByteArray): TimedValue? =
        if (payload.size < 7) null else TimedValue(payload.u32(2) * 1000, payload.u8(6))

    /** Calories are read as cal: the packed variant carries kcal and the vendor app scales it by 1000. */
    fun parseSport(payload: ByteArray): StepSample? {
        if (payload.size < 18) return null
        return StepSample(
            timestampMs = payload.u32(2) * 1000,
            steps = payload.u32(6).toIntClamped(),
            caloriesKcal = payload.u32(10) / 1000.0,
            distanceMeters = payload.u32(14).toDouble(),
        )
    }

    fun parseSleepPoint(payload: ByteArray): SleepPoint? =
        if (payload.size < 7) null else SleepPoint(payload.u32(2) * 1000, payload.u8(6))

    /** Fatigue, stress and SpO2 share one record on this watch. */
    fun getHrvRecords(): ByteArray = get(0x5F, 0x00, 0x00)

    fun parseHrvRecord(payload: ByteArray): HrvRecord? {
        if (payload.size < 8) return null
        return HrvRecord(
            timestampMs = payload.u32(2) * 1000,
            fatigue = payload.u16(6),
            stress = if (payload.size >= 10) payload.u16(8) else null,
            spO2 = if (payload.size >= 11) payload.u8(10) else null,
        )
    }

    /** Asks how many packets hold the records of [dataType] (one of the `ACTIVITY_*` constants). */
    fun getActivityHead(dataType: Int): ByteArray = get(CMD_ACTIVITY_PACKED, dataType, 0x00, 0x00)

    /** The packet count is missing from short replies, which hold no records. */
    fun parseActivityHead(payload: ByteArray): ActivityHead? {
        if (payload.size < 6) return null
        return ActivityHead(payload.u16(0), payload.u32(2), if (payload.size >= 8) payload.u16(6) else 0)
    }

    fun getActivityData(dataType: Int): ByteArray = get(CMD_ACTIVITY_PACKED, dataType, 0x01, 0x00)

    /** Splits the packets of one transfer into records. A record may span two packets. */
    fun splitActivityRecords(packets: List<ByteArray>, recordSize: Int): List<ByteArray> {
        val first = packets.firstOrNull() ?: return emptyList()
        if (first.size < 5 || first.u16(0) != 1) return emptyList()
        val expected = first.u16(3)
        val joined = bytes {
            packets.forEachIndexed { index, packet ->
                val headerSize = if (index == 0) 5 else 2
                if (packet.size > headerSize) write(packet, headerSize, packet.size - headerSize)
            }
        }
        return List(minOf(expected, joined.size / recordSize)) { i ->
            joined.copyOfRange(i * recordSize, (i + 1) * recordSize)
        }
    }

    /** SpO2, stress, heart rate and sleep all use the same 5-byte record: time, value. */
    fun parsePackedValues(packets: List<ByteArray>): List<TimedValue> =
        splitActivityRecords(packets, recordSize = 5).map { TimedValue(it.u32(0) * 1000, it.u8(4)) }

    fun parsePackedSteps(packets: List<ByteArray>): List<StepSample> =
        splitActivityRecords(packets, recordSize = 28).map {
            StepSample(
                timestampMs = it.u32(0) * 1000,
                steps = it.u32(4).toIntClamped(),
                caloriesKcal = it.u32(8).toDouble(),
                distanceMeters = it.u32(12).toDouble(),
            )
        }

    /** Asks how many frames hold the [dataType] records between two epoch-second times. */
    fun getActivityRangeCount(dataType: Int, startSeconds: Long, endSeconds: Long): ByteArray =
        activityRange(0x00, dataType, startSeconds, endSeconds)

    fun parseActivityRangeCount(payload: ByteArray, dataType: Int): Int? =
        parseTlvs(payload).firstOrNull { it.type == dataType && it.data.isNotEmpty() }?.data?.uintLe()?.toIntClamped()

    fun getActivityRange(dataType: Int, startSeconds: Long, endSeconds: Long): ByteArray =
        activityRange(dataType, dataType, startSeconds, endSeconds)

    private fun activityRange(action: Int, dataType: Int, startSeconds: Long, endSeconds: Long) =
        encode(CMD_ACTIVITY_RANGE, TYPE_GET, bytes {
            u8(action)
            tlv(dataType, bytes { u32(startSeconds); u32(endSeconds) })
        })

    /** Collects the [valueKey] readings of a time-range reply. */
    fun parseActivityRange(payload: ByteArray, valueKey: Int): List<TimedValue> =
        readActivityRange(payload).mapNotNull { (timeSeconds, values) ->
            values[valueKey.toLong()]?.let { TimedValue(timeSeconds * 1000, it.toIntClamped()) }
        }

    /** Calories are assumed to be cal, as in [parseSport], because the vendor SDK stores both alike. */
    fun parseStepRange(payload: ByteArray): List<StepSample> =
        readActivityRange(payload).mapNotNull { (timeSeconds, values) ->
            val steps = values[RANGE_KEY_STEPS] ?: return@mapNotNull null
            StepSample(
                timestampMs = timeSeconds * 1000,
                steps = steps.toIntClamped(),
                caloriesKcal = (values[RANGE_KEY_CALORIES] ?: 0L) / 1000.0,
                distanceMeters = (values[RANGE_KEY_DISTANCE] ?: 0L).toDouble(),
            )
        }

    /**
     * Reads LEB128 key/value pairs into records of time and readings. Key 0 starts a record at a base
     * time, 1 and 2 start one after or before that base, and any other key adds a reading.
     */
    private fun readActivityRange(payload: ByteArray): List<Pair<Long, Map<Long, Long>>> {
        val records = mutableListOf<Pair<Long, MutableMap<Long, Long>>>()
        var position = 0
        fun varint(): Long? {
            var value = 0L
            var shift = 0
            while (position < payload.size && shift < 64) {
                val byte = payload.u8(position++)
                value = value or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return value
                shift += 7
            }
            return null
        }
        var baseSeconds: Long? = null
        while (true) {
            val key = varint() ?: break
            val value = varint() ?: break
            if (key == 0L) baseSeconds = value
            val base = baseSeconds ?: continue
            when (key) {
                0L -> records += base to mutableMapOf()
                1L -> records += base + value to mutableMapOf()
                2L -> records += base - value to mutableMapOf()
                else -> records.last().second[key] = value
            }
        }
        return records
    }

    /** Value keys for [parseActivityRange]. */
    const val RANGE_KEY_HEART_RATE = 7
    const val RANGE_KEY_STRESS = 10
    const val RANGE_KEY_SPO2 = 11
    const val RANGE_KEY_SLEEP_STATE = 13

    private const val RANGE_KEY_STEPS = 3L
    private const val RANGE_KEY_CALORIES = 4L
    private const val RANGE_KEY_DISTANCE = 5L

    // endregion
    // region Events from the watch

    const val CMD_SMS_CONTACT = 0xDD
    private const val SMS_CONTACT_OFFSET = 12

    /** Sender announced by an SMS contact event, or null if [frame] is something else. */
    fun parseSmsContact(frame: WatchFrame): String? {
        if (frame.cmd != CMD_SMS_CONTACT || frame.payload.size <= SMS_CONTACT_OFFSET) return null
        return frame.payload.copyOfRange(SMS_CONTACT_OFFSET, frame.payload.size)
            .toString(Charsets.UTF_8).trim('\u0000', ' ').ifEmpty { null }
    }

    fun parseEvent(frame: WatchFrame): WatchEvent {
        val payload = frame.payload
        val unknown = WatchEvent.Unknown(frame.cmd, payload.toList())
        if (payload.isEmpty()) return unknown
        val op = payload.u8(0)
        return when (frame.cmd) {
            0xD0 -> parseMediaControl(frame.type, payload) ?: unknown
            // 1 and 2 report that the watch's camera screen closed or opened; anything else is a shutter press.
            0xD1 -> if (op == 1 || op == 2) unknown else WatchEvent.CameraShutterTrigger
            0xD2 -> if (op == 0) WatchEvent.FindPhoneStart else WatchEvent.FindPhoneStop
            0xE3 -> parseBatteryAndState(payload)?.let(WatchEvent::BatteryUpdate) ?: unknown
            0xE8 -> {
                val text = payload.copyOfRange(1, payload.size).toString(Charsets.UTF_8).trim('\u0000', ' ')
                if (text.isEmpty()) unknown else WatchEvent.QuickReply(index = op, text = text)
            }
            else -> unknown
        }
    }

    private fun parseMediaControl(frameType: Int, payload: ByteArray): WatchEvent.MediaControl? {
        if (frameType == TYPE_GET) return WatchEvent.MediaControl(MediaAction.OPENED)
        return when (payload.u8(0)) {
            0 -> WatchEvent.MediaControl(MediaAction.PLAY)
            1 -> WatchEvent.MediaControl(MediaAction.PAUSE)
            2 -> WatchEvent.MediaControl(MediaAction.PREVIOUS)
            3 -> WatchEvent.MediaControl(MediaAction.NEXT)
            4 -> if (payload.size < 2) null else WatchEvent.MediaControl(MediaAction.SET_VOLUME, payload.u8(1))
            5 -> WatchEvent.MediaControl(MediaAction.VOLUME_UP)
            6 -> WatchEvent.MediaControl(MediaAction.VOLUME_DOWN)
            else -> null
        }
    }

    // endregion

    /** Parses `type u8, len u8, data` items, stopping at the first truncated one. */
    fun parseTlvs(data: ByteArray, offset: Int = 0): List<Tlv> {
        val result = mutableListOf<Tlv>()
        var position = offset
        while (position + 2 <= data.size) {
            val end = position + 2 + data.u8(position + 1)
            if (end > data.size) break
            result += Tlv(data.u8(position), data.copyOfRange(position + 2, end))
            position = end
        }
        return result
    }

    /** Groups items in order so that no group exceeds [limit] bytes. */
    private fun batch(items: List<ByteArray>, limit: Int): List<List<ByteArray>> {
        val batches = mutableListOf<MutableList<ByteArray>>()
        var used = 0
        for (item in items) {
            require(item.size <= limit) { "Item of ${item.size} bytes does not fit in a frame" }
            if (batches.isEmpty() || used + item.size > limit) {
                batches += mutableListOf<ByteArray>()
                used = 0
            }
            batches.last() += item
            used += item.size
        }
        return batches
    }

    private fun dateOrNull(year: Int, month: Int, day: Int): LocalDate? = try {
        LocalDate.of(year, month, day)
    } catch (_: DateTimeException) {
        null
    }

    private fun ByteArray.firstByte(): Int? = if (isEmpty()) null else u8(0)
    private fun Int.requireByte(): Int = also { require(it in 0..0xFF) { "Value $it does not fit in one byte" } }
    private fun IntArray.toByteArray() = ByteArray(size) { this[it].toByte() }
    private fun Long.toIntClamped(): Int = coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
}

/** Encodes as UTF-8 and cuts to [maxBytes] without splitting a character. */
internal fun String.toUtf8(maxBytes: Int, ellipsis: Boolean = false): ByteArray {
    val full = toByteArray(Charsets.UTF_8)
    if (full.size <= maxBytes) return full
    val suffix = if (ellipsis) "...".toByteArray(Charsets.UTF_8) else ByteArray(0)
    var end = maxBytes - suffix.size
    while (end > 0 && full[end].toInt() and 0xC0 == 0x80) end--
    return full.copyOf(end) + suffix
}

internal inline fun bytes(block: ByteArrayOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().apply(block).toByteArray()

internal fun ByteArrayOutputStream.u8(value: Int) = write(value)

internal fun ByteArrayOutputStream.u16(value: Int) {
    write(value)
    write(value shr 8)
}

internal fun ByteArrayOutputStream.u32(value: Long) {
    for (shift in 0..24 step 8) write((value shr shift).toInt())
}

private fun ByteArrayOutputStream.tlv(type: Int, data: ByteArray) {
    u8(type)
    u8(data.size)
    write(data)
}

private fun ByteArrayOutputStream.tlv(type: Int, vararg data: Int) = tlv(type, ByteArray(data.size) { data[it].toByte() })

internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF
internal fun ByteArray.u16(offset: Int): Int = u8(offset) or (u8(offset + 1) shl 8)
internal fun ByteArray.u32(offset: Int): Long = u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)

private fun ByteArray.uintLe(): Long =
    take(8).foldIndexed(0L) { index, result, byte -> result or ((byte.toLong() and 0xFF) shl (8 * index)) }
