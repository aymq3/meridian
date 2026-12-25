package com.meridian.watch.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Time-series tables carry a unique index on their timestamp, so syncing the same watch data twice
 * replaces rows instead of duplicating them.
 */

@Entity(tableName = "battery_samples", indices = [Index(value = ["timestampMs"], unique = true)])
data class BatterySample(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val levelPercent: Int,
    val isCharging: Boolean,
)

/** Activity accrued during the sample window ending at [timestampMs]; not a running daily total. */
@Entity(tableName = "step_records", indices = [Index(value = ["timestampMs"], unique = true)])
data class StepRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val steps: Int,
    val caloriesKcal: Double,
    val distanceMeters: Double,
)

@Entity(tableName = "heart_rate_records", indices = [Index(value = ["timestampMs"], unique = true)])
data class HeartRateRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val bpm: Int,
)

/** One sleep session. The watch reports only total minutes per stage, not when each stage occurred. */
@Entity(
    tableName = "sleep_sessions",
    indices = [Index(value = ["startMs"], unique = true), Index(value = ["endMs"])],
)
data class SleepSession(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startMs: Long,
    val endMs: Long,
    val deepMinutes: Int,
    val lightMinutes: Int,
    val remMinutes: Int,
    val awakeMinutes: Int,
)

@Entity(tableName = "spo2_records", indices = [Index(value = ["timestampMs"], unique = true)])
data class SpO2Record(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val percent: Int,
)

@Entity(tableName = "stress_records", indices = [Index(value = ["timestampMs"], unique = true)])
data class StressRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val score: Int,
)

/** A workout read from the watch, or one the user entered if [isCustom]. */
@Entity(tableName = "workout_sessions", indices = [Index(value = ["startMs"], unique = true)])
data class WorkoutSession(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startMs: Long,
    val durationSec: Int,
    /** A code of WorkoutTypes. [sportName] is stored too, so that it survives changes to that list. */
    val sportType: Int,
    val sportName: String,
    val steps: Int = 0,
    val caloriesKcal: Double = 0.0,
    val distanceMeters: Double = 0.0,
    /** Null without a heart rate reading, like [maxHr]. */
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    val notes: String = "",
    val isCustom: Boolean = false,
)

/**
 * Per-app notification forwarding rule.
 *
 * Quiet hours are minutes of the day (0..1439), start inclusive and end exclusive. The window may
 * wrap past midnight; equal start and end values mean quiet hours are off.
 */
@Entity(tableName = "app_notification_rules")
data class AppNotificationRule(
    @PrimaryKey val packageName: String,
    val appLabel: String,
    val enabled: Boolean = true,
    val allowKeywordsCsv: String = "",
    val muteKeywordsCsv: String = "",
    val quietStartMinute: Int = 0,
    val quietEndMinute: Int = 0,
    val onlyWhenScreenOff: Boolean = false,
    val minCooldownSeconds: Int = 0,
)

@Entity(tableName = "notification_log", indices = [Index(value = ["timestampMs"])])
data class NotificationLogEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val preview: String,
    val status: String,
    val reason: String,
)

/** Alarm slot on the watch. Bit 0 of [daysMask] is Monday and bit 6 is Sunday; 0 means one-shot. */
@Entity(tableName = "watch_alarms")
data class WatchAlarm(
    @PrimaryKey val slotIndex: Int,
    val hour: Int,
    val minute: Int,
    val daysMask: Int = 0,
    val enabled: Boolean = true,
    val label: String = "",
)

@Entity(tableName = "favorite_contacts")
data class FavoriteContact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val phoneNumber: String,
)
