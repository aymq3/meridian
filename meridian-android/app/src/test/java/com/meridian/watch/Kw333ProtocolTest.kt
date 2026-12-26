package com.meridian.watch

import com.meridian.watch.ble.ActivityHead
import com.meridian.watch.ble.AlarmCounts
import com.meridian.watch.ble.FeatureSwitch
import com.meridian.watch.ble.FrameReassembler
import com.meridian.watch.ble.Gender
import com.meridian.watch.ble.GoalType
import com.meridian.watch.ble.HeartRateAlarm
import com.meridian.watch.ble.HistoryCounts
import com.meridian.watch.ble.HrvRecord
import com.meridian.watch.ble.Kw333Protocol
import com.meridian.watch.ble.MediaAction
import com.meridian.watch.ble.MusicPlayback
import com.meridian.watch.ble.ReminderSchedule
import com.meridian.watch.ble.SifliPushDriver
import com.meridian.watch.ble.SleepAssembler
import com.meridian.watch.ble.SleepPoint
import com.meridian.watch.ble.SocialType
import com.meridian.watch.ble.StepSample
import com.meridian.watch.ble.StoredAlarm
import com.meridian.watch.ble.SupportedLanguages
import com.meridian.watch.ble.TimedValue
import com.meridian.watch.ble.VibrationSettings
import com.meridian.watch.ble.WatchBattery
import com.meridian.watch.ble.WatchControl
import com.meridian.watch.ble.WatchEvent
import com.meridian.watch.ble.WatchForecastDay
import com.meridian.watch.ble.WatchGoals
import com.meridian.watch.ble.WatchLanguages
import com.meridian.watch.ble.WatchMusicInfo
import com.meridian.watch.ble.WatchPasscode
import com.meridian.watch.ble.WatchUserInfo
import com.meridian.watch.ble.WatchWeather
import com.meridian.watch.ble.WorkoutAction
import com.meridian.watch.ble.WorkoutTypes
import com.meridian.watch.ble.toSession
import com.meridian.watch.data.db.FavoriteContact
import com.meridian.watch.data.db.WatchAlarm
import com.meridian.watch.notifications.ReplyCandidate
import com.meridian.watch.notifications.ReplyRouter
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Expected frames are the worked examples from tools/PROTOCOL_SPEC.md unless noted otherwise. */
class Kw333ProtocolTest {
    private val sampleTime = LocalDateTime.of(2026, 12, 25, 13, 45, 30)

    private fun hex(text: String): ByteArray =
        text.filterNot { it.isWhitespace() }.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.toHex() = joinToString(" ") { "%02X".format(it) }

    private fun assertFrame(expected: String, actual: ByteArray) = assertEquals(hex(expected).toHex(), actual.toHex())

    private fun payload(frame: ByteArray) = Kw333Protocol.decode(frame)!!.payload

    private fun event(frame: String) = Kw333Protocol.parseEvent(Kw333Protocol.decode(hex(frame))!!)

    @Test
    fun `logcat frames round trip`() {
        assertFrame("6f94700100008f", Kw333Protocol.encode(0x94, Kw333Protocol.TYPE_GET, byteArrayOf(0)))
        val reply = Kw333Protocol.decode(hex("6f94800100018f"))!!
        assertEquals(0x94, reply.cmd)
        assertEquals(0x80, reply.type)
        assertArrayEquals(byteArrayOf(1), reply.payload)
    }

    @Test
    fun `malformed frames are rejected`() {
        listOf("", "6F", "6F 94 80 02 00 01 8F", "6F 94 80 01 00 01 00", "00 94 80 01 00 01 8F").forEach {
            assertNull(it, Kw333Protocol.decode(hex(it)))
        }
    }

    @Test
    fun `battery requests and replies`() {
        assertFrame("6F 08 70 01 00 00 8F", Kw333Protocol.getBattery())
        assertFrame("6F 08 70 01 00 01 8F", Kw333Protocol.getBatteryAndState())
        assertEquals(87, Kw333Protocol.parseBattery(hex("57")))
        assertEquals(WatchBattery(87, true, true), Kw333Protocol.parseBatteryAndState(hex("01 57 01")))
        assertEquals(WatchBattery(5, false, false), Kw333Protocol.parseBatteryAndState(hex("00 05")))
        assertNull(Kw333Protocol.parseBatteryAndState(hex("01")))
    }

    @Test
    fun `device info keeps the last payload byte`() {
        assertFrame("6F 03 70 01 00 07 8F", Kw333Protocol.getFirmwareVersion())
        assertEquals("1.0", Kw333Protocol.parseFirmwareVersion(hex("07 31 2E 30")))
        val info = Kw333Protocol.parseDeviceInfo(
            hex("08 01 03 01 00 02 02 02 00 01 03 02 00 03 04 02 00 00 05 01 26 10 02 41 42 1B 01 64"),
        )
        assertEquals("V1.0.2R0.1T0.3H0.0B38", info.version)
        assertEquals("AB", info.deviceType)
        assertEquals(100, info.battery)
    }

    @Test
    fun `device time carries the UTC offset`() {
        val india = ZonedDateTime.of(sampleTime, ZoneOffset.ofHoursMinutes(5, 30))
        assertFrame(
            "6F 04 71 0C 00 EA 07 0C 19 0D 2D 1E 01 00 01 05 1E 8F",
            Kw333Protocol.setDeviceTime(india, use24Hour = true),
        )
        val newfoundland = ZonedDateTime.of(sampleTime, ZoneOffset.ofHoursMinutes(-3, -30))
        assertFrame(
            "6F 04 71 0C 00 EA 07 0C 19 0D 2D 1E 02 00 00 03 1E 8F",
            Kw333Protocol.setDeviceTime(newfoundland, use24Hour = false),
        )
    }

    @Test
    fun `message fields put the length before the tag`() = assertFrame(
        "6F 79 71 27 00 25 00 01 00 00 00 00 02 00 01 0A 03 00 02 41 6C 03 00 03 48 69 " +
            "10 00 04 32 30 32 36 31 32 32 35 54 31 33 34 35 33 30 8F",
        Kw333Protocol.pushMessage(1, SocialType.WHATSAPP, "Al", "Hi", sampleTime),
    )

    @Test
    fun `phone is sent only for calls and sits between title and content`() {
        val call = Kw333Protocol.pushMessage(1, SocialType.INCOMING_CALL, "Al", "Hi", sampleTime, phone = "12")
        assertTrue(call.toHex().contains("03 00 02 41 6C 03 00 05 31 32 03 00 03 48 69"))
        val chat = Kw333Protocol.pushMessage(1, SocialType.WHATSAPP, "Al", "Hi", sampleTime, phone = "12")
        assertTrue(!chat.toHex().contains("05 31 32"))
    }

    @Test
    fun `long content is cut on a character boundary with an ellipsis`() {
        // 119 three-byte characters fill 357 bytes exactly; 120 have to be shortened to 118 plus dots.
        fun content(count: Int): String {
            val payload = Kw333Protocol.decode(
                Kw333Protocol.pushMessage(1, SocialType.SMS, "", "\u20AC".repeat(count), sampleTime),
            )!!.payload
            // innerLen 2, id 4, zero 1, type field 4, empty title field 3
            val offset = 14
            val length = (payload[offset].toInt() and 0xFF) + ((payload[offset + 1].toInt() and 0xFF) shl 8)
            return payload.copyOfRange(offset + 3, offset + 2 + length).toString(Charsets.UTF_8)
        }
        assertEquals("\u20AC".repeat(119), content(119))
        assertEquals("\u20AC".repeat(118) + "...", content(120))
    }

    @Test
    fun `quick replies`() {
        assertEquals(0x29B1, Kw333Protocol.crc16("123456789".toByteArray()))
        assertFrame(
            "6F DB 71 0C 00 03 00 01 01 01 06 00 01 52 F9 4F 4B 8F",
            Kw333Protocol.setQuickReplies(listOf("OK")).single(),
        )
        assertFrame("6F DB 71 03 00 03 03 00 8F", Kw333Protocol.setQuickReplies(emptyList()).single())
        assertFrame("6F DB 71 03 00 03 03 00 8F", Kw333Protocol.setQuickReplies(listOf("  ")).single())
    }

    @Test
    fun `checksum of a shortened reply covers exactly the bytes that are sent`() {
        // The 100-byte limit falls inside the second byte of the last character.
        val payload = Kw333Protocol.decode(
            Kw333Protocol.setQuickReplies(listOf("a".repeat(99) + "\u00E9")).single(),
        )!!.payload
        val text = payload.copyOfRange(10, payload.size)
        assertEquals("a".repeat(99), text.toString(Charsets.UTF_8))
        assertEquals(text.size + 4, payload[5].toInt())
        val crc = (payload[8].toInt() and 0xFF) or ((payload[9].toInt() and 0xFF) shl 8)
        assertEquals(Kw333Protocol.crc16(text), crc)
    }

    @Test
    fun `quick replies are batched but keep the total count and running index`() {
        val frames = Kw333Protocol.setQuickReplies(List(5) { "x".repeat(100) }).map { Kw333Protocol.decode(it)!!.payload }
        assertEquals(3, frames.size)
        assertTrue(frames.all { it[3].toInt() == 5 && it.size - 4 <= 247 })
        assertEquals(listOf(0, 2, 4), frames.map { it[6].toInt() })
    }

    @Test
    fun `music info`() {
        assertFrame(
            "6F D0 80 19 00 03 00 01 00 01 04 53 6F 6E 67 02 01 32 03 04 B4 00 00 00 04 04 0A 00 00 00 8F",
            Kw333Protocol.setDeviceMusicInfo(WatchMusicInfo(MusicPlayback.PLAYING, "Song", 50, 180, 10)),
        )
        assertFrame("6F D0 80 03 00 03 FF 00 8F", Kw333Protocol.setDeviceMusicInfo(WatchMusicInfo(MusicPlayback.NONE)))
        assertFrame("6F D0 80 05 00 00 53 6F 6E 67 8F", Kw333Protocol.setMusicState(MusicPlayback.PLAYING, "Song"))
        assertFrame("6F D0 80 01 00 FF 8F", Kw333Protocol.setMusicState(MusicPlayback.NONE))
    }

    @Test
    fun `device control`() {
        assertFrame("6F 1A 71 01 00 22 8F", Kw333Protocol.controlDevice(WatchControl.FIND_WATCH))
        assertFrame("6F 1A 71 01 00 36 8F", Kw333Protocol.controlDevice(WatchControl.STOP_FINDING_WATCH))
        assertFrame("6F 1A 71 01 00 10 8F", Kw333Protocol.controlDevice(WatchControl.PHONE_FOUND))
        assertFrame("6F 1A 71 01 00 0B 8F", Kw333Protocol.controlDevice(WatchControl.ENTER_CAMERA))
        assertFrame("6F 1A 71 01 00 0C 8F", Kw333Protocol.controlDevice(WatchControl.EXIT_CAMERA))
        assertFrame("6F 01 81 02 00 DD 01 8F", Kw333Protocol.acknowledgeSmsContact())
    }

    @Test
    fun `feature mask starts at byte 0 in replies but at byte 1 in requests`() {
        assertFrame("6F 90 70 01 00 00 8F", Kw333Protocol.getFeatureSwitches())
        val mask = Kw333Protocol.parseFeatureSwitches(hex("50 00 04 00"))!!
        assertEquals(0x00040050L, mask)
        assertEquals(
            setOf(FeatureSwitch.CALLS_REMIND, FeatureSwitch.MESSAGE_REMIND, FeatureSwitch.HR_MONITOR),
            Kw333Protocol.switchesFromMask(mask).filterValues { it }.keys,
        )
        assertFrame("6F 90 71 05 00 00 50 00 04 00 8F", Kw333Protocol.setFeatureSwitches(mask))
    }

    @Test
    fun `changing a switch preserves all others including unknown bits`() {
        val mask = 0xC0000050L
        val changed = Kw333Protocol.applySwitches(
            mask,
            mapOf(FeatureSwitch.MESSAGE_REMIND to false, FeatureSwitch.HR_MONITOR to true),
        )
        assertEquals(0xC0040010L, changed)
        assertFrame("6F 90 71 05 00 00 10 00 04 C0 8F", Kw333Protocol.setFeatureSwitches(changed))
        assertFrame("6F 90 71 03 00 01 0E 01 8F", Kw333Protocol.setFeatureSwitch(FeatureSwitch.RAISE_TO_WAKE, true))
        assertFrame("6F 90 71 03 00 01 0E 00 8F", Kw333Protocol.setFeatureSwitch(FeatureSwitch.RAISE_TO_WAKE, false))
    }

    @Test
    fun `dnd and common switches parse blockers for raise to wake`() {
        assertFrame("6F 15 70 01 00 00 8F", Kw333Protocol.getDoNotDisturb())
        val allDayDnd = Kw333Protocol.parseDoNotDisturb(hex("00 16 00 07 00 01"))!!
        assertTrue(allDayDnd.allDay)
        assertTrue(allDayDnd.isActiveAt(java.time.LocalTime.of(12, 0)))

        val overnightDnd = Kw333Protocol.parseDoNotDisturb(hex("01 16 00 07 00 00"))!!
        assertTrue(overnightDnd.isActiveAt(java.time.LocalTime.of(23, 30)))
        assertTrue(overnightDnd.isActiveAt(java.time.LocalTime.of(6, 59)))
        assertFalse(overnightDnd.isActiveAt(java.time.LocalTime.of(12, 0)))

        assertFrame("6F 91 70 01 00 00 8F", Kw333Protocol.getCommonSwitches())
        val theatre = Kw333Protocol.parseCommonSwitches(hex("20 00 00 00"))!!
        assertTrue(theatre.theatreMode)
        assertFalse(theatre.energySaving)
        val powerSave = Kw333Protocol.parseCommonSwitches(hex("40 00 00 00"))!!
        assertFalse(powerSave.theatreMode)
        assertTrue(powerSave.energySaving)
    }

    /** Expected frames follow SetSocialAppSwitches.java and GetSocialAppSwitches.java. */
    @Test
    fun `social app switches request`() {
        val all = Kw333Protocol.setSocialAppSwitches((0..255).toSet())
        assertEquals(40, all.size)
        assertFrame("6F 9E 71 22 00 00 00 " + "FF ".repeat(32) + "8F", all)
        assertFrame("6F 9E 71 22 00 00 00 " + "00 ".repeat(32) + "8F", Kw333Protocol.setSocialAppSwitches(emptySet()))
        // SMS is byte 0 bit 1, WhatsApp byte 1 bit 2, other apps byte 6 bit 1; 255 is the very last bit.
        assertFrame(
            "6F 9E 71 22 00 00 00 02 04 00 00 00 00 02 " + "00 ".repeat(24) + "80 8F",
            Kw333Protocol.setSocialAppSwitches(
                setOf(SocialType.SMS.code, SocialType.WHATSAPP.code, SocialType.OTHER.code, 255),
            ),
        )
        listOf(-1, 256).forEach {
            assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setSocialAppSwitches(setOf(it)) }
        }
    }

    @Test
    fun `social app switches reply has the mask at byte 0`() {
        assertFrame("6F 9E 70 01 00 00 8F", Kw333Protocol.getSocialAppSwitches())
        val reply = Kw333Protocol.decode(hex("6F 9E 80 20 00 02 04 00 00 00 00 02 " + "00 ".repeat(24) + "80 8F"))!!
        assertEquals(0x9E, reply.cmd)
        assertEquals(setOf(1, 10, 49, 255), Kw333Protocol.parseSocialAppSwitches(reply.payload))
        assertEquals((0..255).toSet(), Kw333Protocol.parseSocialAppSwitches(hex("FF".repeat(32))))
        assertEquals(emptySet<Int>(), Kw333Protocol.parseSocialAppSwitches(ByteArray(32)))
        assertNull(Kw333Protocol.parseSocialAppSwitches(ByteArray(0)))
        assertNull(Kw333Protocol.parseSocialAppSwitches(ByteArray(31)))
    }

    @Test
    fun `monitoring and reminders`() {
        assertFrame("6F 5C 71 01 00 0A 8F", Kw333Protocol.setHeartrateMonitorInterval(10))
        assertFrame("6F 63 71 03 00 01 01 1E 8F", Kw333Protocol.setSpO2MonitorInterval(30))
        assertFrame("6F 63 71 03 00 02 01 1E 8F", Kw333Protocol.setStressMonitorInterval(30))
        assertFrame("6F 63 71 03 00 15 01 01 8F", Kw333Protocol.setAutoDetectWorkoutsSwitch(true))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setHeartrateMonitorInterval(256) }
        assertFrame(
            "6F 5E 71 08 00 9F 3C 09 00 12 00 01 00 8F",
            Kw333Protocol.setSedentaryReminder(ReminderSchedule(enabled = true, daysMask = 0x1F)),
        )
        assertFrame(
            "6F 9D 71 15 00 00 01 00 02 09 00 01 02 15 00 02 02 3C 00 03 02 0A 00 04 01 7F 8F",
            Kw333Protocol.setDrinkWaterReminder(ReminderSchedule(enabled = true, endHour = 21)),
        )
    }

    @Test
    fun `sedentary reminder is read back`() {
        assertFrame("6F 5E 70 01 00 00 8F", Kw333Protocol.getSedentaryReminder())
        val schedule = ReminderSchedule(true, 0x1F, 9, 30, 18, 5, intervalMinutes = 90)
        assertEquals(schedule, Kw333Protocol.parseSedentaryReminder(hex("9F 5A 09 1E 12 05")))
        // The watch may return the two trailing bytes of the set request as well.
        assertEquals(schedule, Kw333Protocol.parseSedentaryReminder(hex("9F 5A 09 1E 12 05 01 00")))
        assertEquals(schedule.copy(enabled = false), Kw333Protocol.parseSedentaryReminder(hex("1F 5A 09 1E 12 05")))
        assertNull(Kw333Protocol.parseSedentaryReminder(hex("9F 5A 09 1E 12")))
        assertEquals(schedule, Kw333Protocol.parseSedentaryReminder(payload(Kw333Protocol.setSedentaryReminder(schedule))))
    }

    @Test
    fun `drink water reminder is read back`() {
        assertFrame("6F 9D 70 01 00 00 8F", Kw333Protocol.getDrinkWaterReminder())
        // 300 minutes need both bytes of the interval.
        val schedule = ReminderSchedule(true, 0x41, 8, 15, 22, 45, intervalMinutes = 300)
        val reply = "00 01 00 02 08 0F 01 02 16 2D 02 02 2C 01 03 02 0A 00 04 01 41"
        assertEquals(schedule, Kw333Protocol.parseDrinkWaterReminder(hex(reply)))
        assertFrame("6F 9D 71 15 00 $reply 8F", Kw333Protocol.setDrinkWaterReminder(schedule))
        assertFalse(Kw333Protocol.parseDrinkWaterReminder(hex(reply.replaceFirst("00 01", "00 00")))!!.enabled)
        assertNull(Kw333Protocol.parseDrinkWaterReminder(hex("00 01 00 02 08 0F")))
        assertNull(Kw333Protocol.parseDrinkWaterReminder(hex("00")))
    }

    @Test
    fun `invalid reminders are not sent`() {
        val valid = ReminderSchedule(enabled = true)
        for (invalid in listOf(
            valid.copy(startHour = 24), valid.copy(endMinute = 60), valid.copy(daysMask = 0x80),
            valid.copy(intervalMinutes = 0), valid.copy(intervalMinutes = 0x10000),
        )) {
            assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setSedentaryReminder(invalid) }
            assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setDrinkWaterReminder(invalid) }
        }
        // Only the sedentary interval is limited to one byte.
        assertThrows(IllegalArgumentException::class.java) {
            Kw333Protocol.setSedentaryReminder(valid.copy(intervalMinutes = 256))
        }
        Kw333Protocol.setDrinkWaterReminder(valid.copy(intervalMinutes = 256))
        Kw333Protocol.setSedentaryReminder(valid.copy(enabled = false, intervalMinutes = 0))
    }

    @Test
    fun language() {
        assertFrame("6F 0B 70 01 00 00 8F", Kw333Protocol.getLanguage())
        assertFrame("6F 0B 70 01 00 01 8F", Kw333Protocol.getSupportedLanguages())
        assertFrame("6F 0B 71 01 00 08 8F", Kw333Protocol.setLanguage(8))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setLanguage(256) }
        assertEquals(34, Kw333Protocol.parseLanguage(hex("22")))
        assertNull(Kw333Protocol.parseLanguage(ByteArray(0)))
        assertEquals(
            SupportedLanguages(current = 8, default = 0, supported = listOf(0, 1, 8, 34)),
            Kw333Protocol.parseSupportedLanguages(hex("08 00 00 01 08 22")),
        )
        assertNull(Kw333Protocol.parseSupportedLanguages(hex("08 00 00")))
        assertEquals("German", WatchLanguages.displayName(8, Locale.ENGLISH))
        assertEquals("Ukrainian", WatchLanguages.displayName(39, Locale.ENGLISH))
        assertEquals("Language 200", WatchLanguages.displayName(200, Locale.ENGLISH))
    }

    @Test
    fun passcode() {
        assertFrame("6F 03 70 01 00 12 8F", Kw333Protocol.getPasscodeAndSwitch())
        assertFrame("6F 03 71 06 00 12 01 31 32 33 34 8F", Kw333Protocol.setPasscodeAndSwitch(true, "1234"))
        assertFrame("6F 03 71 06 00 12 00 31 32 33 34 8F", Kw333Protocol.setPasscodeAndSwitch(false, "1234"))
        assertFrame("6F 03 71 02 00 12 00 8F", Kw333Protocol.setPasscodeAndSwitch(false, ""))
        assertEquals(WatchPasscode(true, "1234"), Kw333Protocol.parsePasscodeAndSwitch(hex("12 01 31 32 33 34")))
        assertEquals(WatchPasscode(false, "1234"), Kw333Protocol.parsePasscodeAndSwitch(hex("12 00 31 32 33 34")))
        assertEquals(WatchPasscode(false, ""), Kw333Protocol.parsePasscodeAndSwitch(hex("12 01")))
        assertNull(Kw333Protocol.parsePasscodeAndSwitch(ByteArray(0)))
        // A code the watch cannot ask for would lock the user out.
        for (invalid in listOf("", "123", "12345", "12a4", "\u0661\u0662\u0663\u0664")) {
            assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setPasscodeAndSwitch(true, invalid) }
            assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setPasscode(invalid) }
        }
        assertFalse(WatchPasscode(true, "1234").toString().contains("1234"))
    }

    @Test
    fun `passcode without a switch`() {
        assertFrame("6F 03 70 01 00 10 8F", Kw333Protocol.getPasscode())
        assertFrame("6F 03 71 05 00 10 31 32 33 34 8F", Kw333Protocol.setPasscode("1234"))
        assertFrame("6F 03 71 01 00 11 8F", Kw333Protocol.deletePasscode())
        assertEquals(WatchPasscode(true, "1234"), Kw333Protocol.parsePasscode(hex("10 31 32 33 34")))
        assertEquals(WatchPasscode(false, ""), Kw333Protocol.parsePasscode(hex("10")))
        assertTrue(listOf(0x10, 0x11, 0x12).all(Kw333Protocol::isPasscodeCommand))
        assertFalse(Kw333Protocol.isPasscodeCommand(0x08))
    }

    @Test
    fun `photo album`() {
        assertFrame("6F 41 70 01 00 08 8F", Kw333Protocol.getAlbumIds())
        assertFrame("6F 41 70 01 00 04 8F", Kw333Protocol.getAlbumIdleStorage())
        assertEquals(listOf(1, 50), Kw333Protocol.parseAlbumIds(hex("08 08 01 00 00 00 32 00 00 00")))
        assertEquals(emptyList<Int>(), Kw333Protocol.parseAlbumIds(hex("08 00")))
        assertNull(Kw333Protocol.parseAlbumIds(hex("04 04 00 10 00 00")))
        assertEquals(4096L * 1024, Kw333Protocol.parseAlbumIdleStorage(hex("04 04 00 10 00 00")))
        assertNull(Kw333Protocol.parseAlbumIdleStorage(hex("08 00")))

        assertFrame(
            "6F 63 71 0A 00 06 08 01 00 00 00 32 00 00 00 8F",
            Kw333Protocol.deleteAlbumFiles(listOf(1, 50)).single(),
        )
        assertFrame("6F 63 71 02 00 05 00 8F", Kw333Protocol.deleteAllAlbumFiles())
        assertTrue(Kw333Protocol.deleteAlbumFiles(emptyList()).isEmpty())
        // The length of the ID list is a single byte.
        val frames = Kw333Protocol.deleteAlbumFiles((1..64).toList()).map { Kw333Protocol.decode(it)!!.payload }
        assertEquals(listOf(63 * 4, 4), frames.map { it[1].toInt() and 0xFF })
        assertEquals(listOf(2 + 63 * 4, 2 + 4), frames.map { it.size })
    }

    @Test
    fun `workout requests`() {
        assertFrame("6F 66 70 01 00 00 8F", Kw333Protocol.getWorkoutCount())
        assertFrame("6F 67 70 02 00 00 01 8F", Kw333Protocol.getWorkouts())
        assertEquals(200, Kw333Protocol.parseWorkoutCount(hex("C8")))
        assertFrame("6F 41 70 01 00 00 8F", Kw333Protocol.getWorkoutState())
        assertEquals(true, Kw333Protocol.parseWorkoutState(hex("00 01 01")))
        assertEquals(false, Kw333Protocol.parseWorkoutState(hex("00 01 00")))
        assertNull(Kw333Protocol.parseWorkoutState(hex("08 00")))

        assertFrame("6F 6E 71 0A 00 01 01 01 00 01 02 07 02 00 00 8F", Kw333Protocol.startWorkout(WorkoutTypes.OUTDOOR_RUNNING))
        assertFrame("6F 6E 71 03 00 01 01 02 8F", Kw333Protocol.controlWorkout(WorkoutAction.PAUSE))
        assertFrame("6F 6E 71 03 00 01 01 03 8F", Kw333Protocol.controlWorkout(WorkoutAction.STOP))
        assertFrame("6F 6E 71 03 00 01 01 04 8F", Kw333Protocol.controlWorkout(WorkoutAction.RESUME))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.startWorkout(912) }
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.controlWorkout(WorkoutAction.START) }
    }

    @Test
    fun `workout records of every length`() {
        // Index 1, start 1766670424, 5000 steps, 300500 cal, 4200 m, 1800 s, 141 bpm.
        val start = "01 00 58 40 4D 69 88 13 00 00 D4 95 04 00 68 10 00 00 08 07 00 00"
        val oldest = Kw333Protocol.parseWorkout(hex("$start 8D"))!!
        assertEquals(1_766_670_424_000L, oldest.startMs)
        assertEquals(5000, oldest.steps)
        assertEquals(300.5, oldest.caloriesKcal, 0.0)
        assertEquals(4200.0, oldest.distanceMeters, 0.0)
        assertEquals(1800, oldest.durationSec)
        assertEquals(141, oldest.averageBpm)
        assertNull(oldest.endMs)
        assertNull(oldest.maxBpm)
        assertEquals(WorkoutTypes.DEFAULT, oldest.type)
        assertNull(Kw333Protocol.parseWorkout(hex(start)))

        // From 30 bytes on, the heart rate has four bytes and is followed by the end time.
        val full = hex("$start 8D 00 00 00 60 47 4D 69 02").copyOf(139)
        full[67] = 172.toByte()
        full[137] = 0x90.toByte()
        full[138] = 0x03
        val short = Kw333Protocol.parseWorkout(full.copyOf(68))!!
        assertEquals(141, short.averageBpm)
        assertEquals(1_766_672_224_000L, short.endMs)
        assertEquals(172, short.maxBpm)
        assertEquals(WorkoutTypes.OUTDOOR_RUNNING, short.type)
        // The 16-bit type replaces the first one.
        assertEquals(912, Kw333Protocol.parseWorkout(full)!!.type)

        val session = short.toSession()
        assertEquals("Outdoor running", session.sportName)
        assertEquals(172, session.maxHr)
        assertFalse(session.isCustom)
        assertNull(Kw333Protocol.parseWorkout(hex("$start 00"))!!.averageBpm)
        assertEquals("Workout (type 999)", WorkoutTypes.name(999))
    }

    @Test
    fun alarms() {
        assertFrame(
            "6F 9C 71 19 00 06 11 00 01 04 02 01 1F 04 02 07 1E 05 02 00 00 06 01 01 07 01 07 08 01 00 8F",
            Kw333Protocol.setAlarms(listOf(WatchAlarm(slotIndex = 0, hour = 7, minute = 30, daysMask = 0x1F))).single(),
        )
        assertFrame("6F 9C 71 01 00 05 8F", Kw333Protocol.setAlarms(emptyList()).single())
        val second = Kw333Protocol.setAlarms(List(2) { WatchAlarm(it, 8, 0) })[1]
        assertEquals(0x22, second[6].toInt())
        assertThrows(IllegalArgumentException::class.java) {
            Kw333Protocol.setAlarms(List(16) { WatchAlarm(it, 8, 0) })
        }
    }

    private val workdayAlarm = WatchAlarm(slotIndex = 0, hour = 7, minute = 30, daysMask = 0x1F)

    // The frames from here to the time range query follow the vendor SDK's encoders and parsers.

    @Test
    fun `an alarm is created or updated with a label and snooze`() {
        assertFrame(
            "6F 9C 71 20 00 00 03 00 01 04 01 05 41 6C 61 72 6D 02 01 1F 04 02 07 1E 05 02 00 00 06 01 01 07 01 07 08 01 02 8F",
            Kw333Protocol.editAlarm(3, workdayAlarm, create = true),
        )
        // A one-time alarm has no weekday field.
        assertFrame(
            "6F 9C 71 1A 00 01 04 00 01 04 01 02 48 69 04 02 17 3B 05 02 00 00 06 01 00 07 01 07 08 01 05 8F",
            Kw333Protocol.editAlarm(4, WatchAlarm(0, 23, 59, enabled = false, label = "Hi"), create = false, snoozeMinutes = 5),
        )
        assertThrows(IllegalArgumentException::class.java) {
            Kw333Protocol.editAlarm(1, WatchAlarm(0, 24, 0), create = true)
        }
    }

    @Test
    fun `alarm requests`() {
        assertFrame("6F 9C 70 01 00 00 8F", Kw333Protocol.getAlarmCounts())
        assertFrame("6F 9C 70 01 00 03 8F", Kw333Protocol.getAlarms())
        assertFrame("6F 9C 70 01 00 04 8F", Kw333Protocol.getAvailableAlarmId())
        assertFrame("6F 9C 71 02 00 02 07 8F", Kw333Protocol.deleteAlarm(7))
        assertFrame("6F 9C 71 01 00 05 8F", Kw333Protocol.deleteAllAlarms())
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setAlarms(List(11) { WatchAlarm(it, 8, 0) }) }
    }

    @Test
    fun `alarm replies`() {
        assertEquals(AlarmCounts(reminders = 1, alarms = 2), Kw333Protocol.parseAlarmCounts(hex("01 02")))
        assertNull(Kw333Protocol.parseAlarmCounts(hex("01")))
        assertEquals(5, Kw333Protocol.parseAvailableAlarmId(hex("05")))
        assertNull(Kw333Protocol.parseAvailableAlarmId(hex("")))
        assertEquals(
            StoredAlarm(3, 7, 30, 0x41, true, "Hi", LocalDate.of(2026, 12, 25), 2),
            Kw333Protocol.parseAlarm(hex("03 03 01 02 48 69 02 01 41 03 04 EA 07 0C 19 04 02 07 1E 06 01 01 08 01 02")),
        )
        // An unset date is all zeros, which is no valid day.
        assertNull(Kw333Protocol.parseAlarm(hex("03 03 03 04 00 00 00 00 04 02 07 1E"))!!.date)
        assertNull(Kw333Protocol.parseAlarm(hex("03 03 06 01 01")))
        assertNull(Kw333Protocol.parseAlarm(hex("")))
    }

    @Test
    fun `an encoded alarm reads back as the same alarm`() {
        val frame = Kw333Protocol.decode(Kw333Protocol.editAlarm(9, workdayAlarm.copy(label = "Work"), create = true))!!
        assertEquals(workdayAlarm.copy(slotIndex = 4, label = "Work"), Kw333Protocol.parseAlarm(frame.payload)!!.toWatchAlarm(4))
    }

    @Test
    fun `alarms are compared regardless of order and ID`() {
        val other = WatchAlarm(1, 9, 0, enabled = false)
        val stored = listOf(StoredAlarm(8, 9, 0), StoredAlarm(2, 7, 30, 0x1F, true, "Alarm"))
        assertTrue(Kw333Protocol.alarmsMatch(listOf(workdayAlarm, other), stored))
        assertFalse(Kw333Protocol.alarmsMatch(listOf(workdayAlarm), stored))
        assertFalse(Kw333Protocol.alarmsMatch(listOf(workdayAlarm, workdayAlarm), stored))
        assertFalse(Kw333Protocol.alarmsMatch(listOf(workdayAlarm, other.copy(enabled = true)), stored))
    }

    @Test
    fun weather() {
        val full = WatchWeather("Pune", 1, 25, 18, 31, 40, 26, 5, 10, 1013, 2, listOf(WatchForecastDay(1, 17, 30)))
        assertFrame(
            "6F 78 71 31 00 02 04 50 75 6E 65 03 01 01 04 01 19 08 01 12 09 01 1F 05 01 28 0A 01 1A 0B 01 05 " +
                "11 04 0A 00 00 00 0C 04 F5 03 00 00 1F 01 02 1D 05 01 01 00 11 1E 8F",
            Kw333Protocol.setWeather(full),
        )
        assertFrame(
            "6F 78 71 0F 00 02 01 41 03 01 05 04 01 FB 08 01 F6 09 01 00 8F",
            Kw333Protocol.setWeather(WatchWeather("A", 5, -5, -10, 0)),
        )
    }

    @Test
    fun contacts() {
        val contact = FavoriteContact(name = "Al", phoneNumber = "123")
        assertFrame(
            "6F 06 71 0F 00 00 01 01 01 01 01 02 02 41 6C 03 03 31 32 33 8F",
            Kw333Protocol.setContacts(listOf(contact), mtu = 247).single(),
        )
        assertFrame("6F 06 71 03 00 00 01 00 8F", Kw333Protocol.setContacts(emptyList(), mtu = 247).single())
        val batches = Kw333Protocol.setContacts(List(10) { contact.copy(name = "n".repeat(60)) }, mtu = 247)
        assertTrue(batches.size > 1 && batches.all { it.size <= 244 && it[7].toInt() == 10 })
        // The vendor SDK loops forever here.
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setContacts(listOf(contact), mtu = 23) }
    }

    @Test
    fun `contacts with 32-bit index`() {
        val contact = FavoriteContact(name = "Al", phoneNumber = "123")
        assertFrame(
            "6F 06 71 15 00 06 04 01 00 00 00 05 04 01 00 00 00 02 02 41 6C 03 03 31 32 33 8F",
            Kw333Protocol.setContacts2(listOf(contact), mtu = 128).single(),
        )
        assertFrame("6F 06 71 03 00 00 01 00 8F", Kw333Protocol.setContacts2(emptyList(), mtu = 128).single())
        val batches = Kw333Protocol.setContacts2(List(10) { contact.copy(name = "n".repeat(60)) }, mtu = 128)
        assertTrue(batches.size > 1 && batches.all { it.size <= 125 && it[7].toInt() == 10 })
    }

    @Test
    fun `contact replies`() {
        assertFrame("6F 06 70 01 00 00 8F", Kw333Protocol.getContactCount())
        assertFrame("6F 06 70 01 00 01 8F", Kw333Protocol.getContacts())
        assertEquals(3, Kw333Protocol.parseContactCount(hex("03 00 00 00")))
        assertNull(Kw333Protocol.parseContactCount(hex("")))
        assertEquals(
            FavoriteContact(name = "Al", phoneNumber = "123"),
            Kw333Protocol.parseContact(hex("01 01 01 02 02 41 6C 03 03 31 32 33 04 03 FF 00 00")),
        )
        assertNull(Kw333Protocol.parseContact(hex("01 01 01 02 02 41 6C")))
    }

    @Test
    fun `phone numbers lose punctuation but are never cut`() {
        assertEquals("+15551234567", Kw333Protocol.normalizePhone("+1 (555) 123-4567"))
        assertEquals("*123#", Kw333Protocol.normalizePhone("*123#"))
        val prepared = Kw333Protocol.prepareContacts(listOf(FavoriteContact(name = " ", phoneNumber = "12-34"))).single()
        assertEquals(FavoriteContact(name = "1234", phoneNumber = "1234"), prepared)
        for (phone in listOf("", "none", "1".repeat(20))) {
            assertThrows(IllegalArgumentException::class.java) {
                Kw333Protocol.prepareContacts(listOf(FavoriteContact(name = "Al", phoneNumber = phone)))
            }
        }
    }

    @Test
    fun `emergency contact`() {
        assertFrame("6F 0F 71 0B 00 03 09 01 03 31 31 32 02 02 41 6C 8F", Kw333Protocol.setEmergencyContact("Al", "1-12"))
        assertFrame("6F 0F 71 02 00 03 00 8F", Kw333Protocol.setEmergencyContact("Al", ""))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setEmergencyContact("Al", "none") }
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setEmergencyContact("Al", "1".repeat(21)) }
    }

    @Test
    fun `display and hardware settings`() {
        assertFrame("6F 07 70 01 00 00 8F", Kw333Protocol.getBrightness())
        assertFrame("6F 07 71 01 00 50 8F", Kw333Protocol.setBrightness(80))
        assertEquals(200, Kw333Protocol.parseBrightness(hex("C8")))
        assertNull(Kw333Protocol.parseBrightness(hex("")))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setBrightness(101) }

        assertFrame("6F 25 70 01 00 00 8F", Kw333Protocol.getDisplayDuration())
        assertFrame("6F 25 71 02 00 0A 00 8F", Kw333Protocol.setDisplayDuration(10))
        assertFrame("6F 25 71 02 00 FF FF 8F", Kw333Protocol.setDisplayDuration(Kw333Protocol.DISPLAY_ALWAYS_ON))
        assertEquals(10, Kw333Protocol.parseDisplayDuration(hex("0A 00")))
        assertEquals(Kw333Protocol.DISPLAY_ALWAYS_ON, Kw333Protocol.parseDisplayDuration(hex("FF FF")))
        assertNull(Kw333Protocol.parseDisplayDuration(hex("")))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setDisplayDuration(0) }

        assertFrame("6F 63 70 01 00 14 8F", Kw333Protocol.getVibrationSettings())
        assertFrame("6F 63 71 04 00 14 02 01 03 8F", Kw333Protocol.setVibrationSettings(VibrationSettings(true, 3)))
        assertEquals(VibrationSettings(true, 3), Kw333Protocol.parseVibrationSettings(hex("14 02 01 03")))
        assertEquals(0, Kw333Protocol.parseVibrationSettings(hex("14 02 00 03"))!!.level)
        assertNull(Kw333Protocol.parseVibrationSettings(hex("01 01 05")))

        assertFrame("6F 09 70 01 00 00 8F", Kw333Protocol.getVolume())
        assertFrame("6F 09 71 01 00 05 8F", Kw333Protocol.setVolume(5))
        assertEquals(5, Kw333Protocol.parseVolume(hex("05")))

        assertFrame("6F 31 70 01 00 00 8F", Kw333Protocol.getWearHabit())
        assertFrame("6F 31 71 01 00 01 8F", Kw333Protocol.setWearHabit(rightWrist = true))
        assertFrame("6F 31 71 01 00 00 8F", Kw333Protocol.setWearHabit(rightWrist = false))
        assertEquals(listOf(false, true, null), listOf("00", "01", "").map { Kw333Protocol.parseWearHabit(hex(it)) })
    }

    @Test
    fun `units and time format`() {
        assertFrame("6F 0C 70 01 00 00 8F", Kw333Protocol.getUnit())
        assertFrame("6F 0C 71 01 00 01 8F", Kw333Protocol.setUnit(imperial = true))
        assertEquals(listOf(false, true, null), listOf("00", "01", "").map { Kw333Protocol.parseUnit(hex(it)) })

        assertFrame("6F 22 70 01 00 01 8F", Kw333Protocol.getWeatherUnit())
        assertFrame("6F 22 71 02 00 01 01 8F", Kw333Protocol.setWeatherUnit(fahrenheit = true))
        // One byte as the vendor SDK expects, or two bytes as firmware V1.2.0B49 sends.
        assertEquals(
            listOf(false, true, false, true, null),
            listOf("00", "01", "01 00", "01 01", "").map { Kw333Protocol.parseWeatherUnit(hex(it)) },
        )

        assertFrame("6F 0F 70 01 00 01 8F", Kw333Protocol.getTimeFormat())
        assertFrame("6F 0F 71 03 00 01 01 01 8F", Kw333Protocol.setTimeFormat(use24Hour = true))
        assertFrame("6F 0F 71 03 00 01 01 02 8F", Kw333Protocol.setTimeFormat(use24Hour = false))
        assertEquals(
            listOf(true, false, null, null),
            listOf("01 01 01", "01 01 02", "01 01 00", "").map { Kw333Protocol.parseTimeFormat(hex(it)) },
        )
    }

    @Test
    fun `goals are sent as 16-bit values and steps in hundreds`() {
        assertFrame("6F 50 70 01 00 00 8F", Kw333Protocol.getGoals())
        assertFrame("6F 50 71 04 00 00 50 00 01 8F", Kw333Protocol.setStepGoal(8000))
        assertFrame("6F 50 71 04 00 00 50 00 01 8F", Kw333Protocol.setStepGoal(8049))
        assertFrame("6F 50 71 04 00 01 2C 01 01 8F", Kw333Protocol.setGoal(GoalType.CALORIES, 300))
        assertEquals(
            WatchGoals(steps = 8000, calories = 300, distance = 5, sleep = 8, duration = 60),
            Kw333Protocol.parseGoals(hex("50 00 01 2C 01 01 05 00 01 08 00 01 3C 00 01")),
        )
        assertNull(Kw333Protocol.parseGoals(ByteArray(14)))
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setStepGoal(99) }
        assertThrows(IllegalArgumentException::class.java) { Kw333Protocol.setGoal(GoalType.SLEEP, 0x10000) }
    }

    @Test
    fun `user info and heart rate alarm`() {
        val info = WatchUserInfo(Gender.FEMALE, age = 36, heightCm = 170, weightKg = 300, birthDate = LocalDate.of(1990, 5, 17))
        assertFrame("6F 30 70 01 00 00 8F", Kw333Protocol.getUserInfo())
        assertFrame("6F 30 71 09 00 01 24 AA 2C 01 C6 07 05 11 8F", Kw333Protocol.setUserInfo(info))
        assertEquals(info, Kw333Protocol.parseUserInfo(hex("01 24 AA 2C 01 C6 07 05 11")))
        assertEquals(info.copy(birthDate = null), Kw333Protocol.parseUserInfo(hex("01 24 AA 2C 01")))
        assertNull(Kw333Protocol.parseUserInfo(hex("01 24 AA 2C")))

        val alarm = HeartRateAlarm(enabled = true, maxBpm = 180, minBpm = 50)
        assertFrame("6F 5D 70 01 00 00 8F", Kw333Protocol.getHeartRateAlarm())
        assertFrame("6F 5D 71 03 00 B4 32 01 8F", Kw333Protocol.setHeartRateAlarm(alarm))
        assertEquals(alarm, Kw333Protocol.parseHeartRateAlarm(hex("B4 32 01")))
        assertNull(Kw333Protocol.parseHeartRateAlarm(hex("B4 32")))
        assertThrows(IllegalArgumentException::class.java) {
            Kw333Protocol.setHeartRateAlarm(alarm.copy(maxBpm = 50))
        }
    }

    @Test
    fun `reboot and reset`() {
        assertFrame("6F 1A 71 01 00 26 8F", Kw333Protocol.rebootDevice())
        assertFrame("6F 0D 71 01 00 00 8F", Kw333Protocol.resetDevice())
    }

    @Test
    fun `history counts and combined records`() {
        assertEquals(HistoryCounts(1, 2, 3, 4), Kw333Protocol.parseActivityNum(hex("01 00 02 00 03 00 04 00 05 00")))
        assertEquals(HistoryCounts(1, 2, 3, 0), Kw333Protocol.parseActivityNum(hex("01 00 02 00 03 00")))
        assertNull(Kw333Protocol.parseActivityNum(hex("")))

        assertFrame("6F 5F 70 02 00 00 00 8F", Kw333Protocol.getHrvRecords())
        val record = "01 00 E8 03 00 00 1E 00 2D 00 62"
        assertEquals(HrvRecord(1_000_000L, fatigue = 30, stress = 45, spO2 = 98), Kw333Protocol.parseHrvRecord(hex(record)))
        assertEquals(HrvRecord(1_000_000L, 30, null, null), Kw333Protocol.parseHrvRecord(hex(record.take(23))))
        assertNull(Kw333Protocol.parseHrvRecord(hex("")))
    }

    @Test
    fun `packed header may lack the packet count`() {
        assertEquals(ActivityHead(1, 0, 0), Kw333Protocol.parseActivityHead(hex("01 00 00 00 00 00")))
        assertNull(Kw333Protocol.parseActivityHead(hex("")))
    }

    @Test
    fun `step range groups all readings of one time`() {
        // Base time 1000 with 300 steps, 12000 cal and 200 m, then base + 60 without steps, then base - 60 with 5 steps.
        assertEquals(
            listOf(StepSample(1_000_000L, 300, 12.0, 200.0), StepSample(940_000L, 5, 0.0, 0.0)),
            Kw333Protocol.parseStepRange(hex("00 E8 07 03 AC 02 04 E0 5D 05 C8 01 01 3C 06 01 02 3C 03 05")),
        )
        assertTrue(Kw333Protocol.parseStepRange(hex("03 05")).isEmpty())
    }

    @Test
    fun watchfaces() {
        assertFrame("6F 11 70 01 00 00 8F", Kw333Protocol.getWatchfaceNameList())
        assertEquals(
            listOf("JW_A", "B"),
            Kw333Protocol.parseWatchfaceNameList(hex("00 05 4A 57 5F 41 00 00 00 00 02 42 00")),
        )
        assertFrame("6F 11 71 07 00 01 00 04 4A 57 5F 41 8F", Kw333Protocol.deleteWatchfaceByName("JW_A"))
        assertFrame("6F 11 71 07 00 00 00 04 4A 57 5F 41 8F", Kw333Protocol.switchWatchface("JW_A"))
        assertTrue(SifliPushDriver.isDeletableWatchfaceName("JW_RMSkel"))
        assertFalse(SifliPushDriver.isDeletableWatchfaceName("JW_"))
        assertFalse(SifliPushDriver.isDeletableWatchfaceName("Clock_01"))
        assertFalse(SifliPushDriver.isDeletableWatchfaceName("JW_../bad"))
    }

    @Test
    fun `acknowledgements match their own request only`() {
        val ack = Kw333Protocol.decode(hex("6F 00 00 02 00 79 00 8F"))!!
        assertEquals(0, Kw333Protocol.parseAck(ack, 0x79))
        assertNull(Kw333Protocol.parseAck(ack, 0x04))
        assertEquals(3, Kw333Protocol.parseAck(Kw333Protocol.decode(hex("6F 00 00 02 00 79 03 8F"))!!, 0x79))
    }

    @Test
    fun `frames split across packets are joined`() {
        val names = List(20) { "JW_WATCHFACE_$it" }
        val payload = names.flatMap { listOf<Byte>(0, (it.length + 1).toByte()) + it.toByteArray().toList() + 0 }
        val frame = Kw333Protocol.encode(0x11, 0x80, payload.toByteArray())
        for (size in listOf(1, 3, 20, 244)) {
            val reassembler = FrameReassembler()
            val frames = frame.toList().chunked(size).flatMap { reassembler.append(it.toByteArray()) }
            assertEquals("chunk size $size", names, Kw333Protocol.parseWatchfaceNameList(frames.single().payload))
        }
    }

    @Test
    fun `reassembler handles joined frames and skips garbage`() {
        val reassembler = FrameReassembler()
        // Payload bytes equal to the header and trailer must not confuse it.
        val frames = reassembler.append(hex("00 FF 6F 08 80 02 00 6F 8F 8F 6F 94 80 01 00 01 8F 6F 08"))
        assertEquals(listOf(0x08, 0x94), frames.map { it.cmd })
        assertEquals(1, reassembler.append(hex("80 01 00 05 8F")).size)
        reassembler.append(hex("6F 08 80 01"))
        reassembler.reset()
        assertEquals(1, reassembler.append(hex("6F 94 80 01 00 01 8F")).size)
    }

    @Test
    fun `watch events`() {
        assertEquals(WatchEvent.FindPhoneStart, event("6F D2 80 01 00 00 8F"))
        assertEquals(WatchEvent.FindPhoneStop, event("6F D2 80 01 00 01 8F"))
        assertEquals(WatchEvent.CameraShutterTrigger, event("6F D1 80 01 00 00 8F"))
        assertTrue(event("6F D1 80 01 00 01 8F") is WatchEvent.Unknown)
        assertTrue(event("6F D1 80 01 00 02 8F") is WatchEvent.Unknown)
        assertEquals(WatchEvent.MediaControl(MediaAction.NEXT), event("6F D0 80 01 00 03 8F"))
        assertEquals(WatchEvent.MediaControl(MediaAction.SET_VOLUME, 50), event("6F D0 80 02 00 04 32 8F"))
        assertEquals(WatchEvent.MediaControl(MediaAction.OPENED), event("6F D0 70 01 00 00 8F"))
        assertEquals(WatchEvent.QuickReply(1, "OK"), event("6F E8 80 03 00 01 4F 4B 8F"))
        assertEquals(WatchEvent.BatteryUpdate(WatchBattery(100, true)), event("6F E3 80 02 00 01 64 8F"))
        assertTrue(event("6F D2 80 00 00 8F") is WatchEvent.Unknown)
    }

    @Test
    fun `history records`() {
        assertEquals(TimedValue(1_000_000L, 72), Kw333Protocol.parseHeartrate(hex("01 00 E8 03 00 00 48")))
        val steps = Kw333Protocol.parseSport(hex("01 00 E8 03 00 00 64 00 00 00 A0 0F 00 00 46 00 00 00"))!!
        assertEquals(100, steps.steps)
        assertEquals(4.0, steps.caloriesKcal, 0.0)
        assertEquals(70.0, steps.distanceMeters, 0.0)
        assertFrame("6F BD 70 03 00 06 00 00 8F", Kw333Protocol.getActivityHead(Kw333Protocol.ACTIVITY_SPO2))
        assertFrame("6F BD 70 03 00 05 01 00 8F", Kw333Protocol.getActivityData(Kw333Protocol.ACTIVITY_STRESS))
        assertEquals(2, Kw333Protocol.parseActivityHead(hex("01 00 0A 00 00 00 02 00"))!!.packetCount)
    }

    @Test
    fun `packed records may span packets`() {
        val packets = listOf(hex("01 00 01 02 00 E8 03 00 00 62 D0 07"), hex("02 00 00 00 61"))
        assertEquals(
            listOf(TimedValue(1_000_000L, 98), TimedValue(2_000_000L, 97)),
            Kw333Protocol.parsePackedValues(packets),
        )
        assertTrue(Kw333Protocol.parsePackedValues(emptyList()).isEmpty())
    }

    @Test
    fun `time range query`() {
        assertFrame(
            "6F BE 70 0B 00 00 06 08 01 00 00 00 02 00 00 00 8F",
            Kw333Protocol.getActivityRangeCount(Kw333Protocol.ACTIVITY_SPO2, 1, 2),
        )
        assertFrame(
            "6F BE 70 0B 00 06 06 08 01 00 00 00 02 00 00 00 8F",
            Kw333Protocol.getActivityRange(Kw333Protocol.ACTIVITY_SPO2, 1, 2),
        )
        assertEquals(3, Kw333Protocol.parseActivityRangeCount(hex("05 01 09 06 02 03 00"), Kw333Protocol.ACTIVITY_SPO2))
        // Base time 1000 with 98, then base + 60 with 97, then base - 60 with 96.
        assertEquals(
            listOf(TimedValue(1_000_000L, 98), TimedValue(1_060_000L, 97), TimedValue(940_000L, 96)),
            Kw333Protocol.parseActivityRange(hex("00 E8 07 0B 62 01 3C 0B 61 02 3C 0B 60"), Kw333Protocol.RANGE_KEY_SPO2),
        )
    }

    @Test
    fun `sleep points become one session per night`() {
        fun point(minute: Long, state: Int) = SleepPoint(minute * 60_000, state)
        val sessions = SleepAssembler.assemble(
            listOf(
                point(0, 16), point(10, 1), point(70, 0), point(130, 5), point(160, 2), point(165, 1), point(200, 17),
                point(1500, 1), point(1530, 0), point(1560, 17),
            ),
        )
        assertEquals(2, sessions.size)
        val first = sessions[0]
        assertEquals(listOf(60, 105, 30, 5), with(first) { listOf(deepMinutes, lightMinutes, remMinutes, awakeMinutes) })
        assertEquals(0L to 200 * 60_000L, first.startMs to first.endMs)
        assertTrue(SleepAssembler.assemble(listOf(point(0, 2), point(30, 17))).isEmpty())
    }

    @Test
    fun `a reply goes out only when its recipient is certain`() {
        val router = ReplyRouter<String>()
        assertNull(router.find(null))
        router.add(ReplyCandidate("1", "Alice", "a"))
        assertEquals("a", router.find(null)!!.target)
        router.add(ReplyCandidate("2", "Bob", "b"))
        assertNull(router.find(null))
        assertEquals("b", router.find("bob ")!!.target)
        assertNull(router.find("Carol"))
        router.add(ReplyCandidate("3", "Bob", "other app"))
        assertNull(router.find("Bob"))
        router.remove("3")
        assertNotNull(router.find("Bob"))
    }
}
