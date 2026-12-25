package com.meridian.watch.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Range queries are half-open, [startMs, endExclusiveMs), so adjacent days never share a row.
 *
 * Time-series inserts use REPLACE rather than @Upsert: @Upsert resolves conflicts by primary key,
 * which is still 0 on a freshly synced row, so a timestamp conflict would update nothing.
 */

@Dao
interface BatteryDao {
    @Query("SELECT * FROM battery_samples ORDER BY timestampMs DESC")
    fun observeAll(): Flow<List<BatterySample>>

    @Query("SELECT * FROM battery_samples ORDER BY timestampMs DESC LIMIT 1")
    fun observeLatest(): Flow<BatterySample?>

    @Query("SELECT * FROM battery_samples WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<BatterySample>>

    @Query("SELECT * FROM battery_samples WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<BatterySample>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: BatterySample): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<BatterySample>)

    @Delete
    suspend fun delete(item: BatterySample)

    @Query("DELETE FROM battery_samples WHERE timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM battery_samples")
    suspend fun deleteAll()
}

@Dao
interface StepDao {
    @Query("SELECT * FROM step_records ORDER BY timestampMs DESC")
    fun observeAll(): Flow<List<StepRecord>>

    @Query("SELECT * FROM step_records ORDER BY timestampMs DESC LIMIT 1")
    fun observeLatest(): Flow<StepRecord?>

    @Query("SELECT * FROM step_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<StepRecord>>

    @Query("SELECT * FROM step_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<StepRecord>

    @Query("SELECT COALESCE(SUM(steps), 0) FROM step_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs")
    fun observeTotalSteps(startMs: Long, endExclusiveMs: Long): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: StepRecord): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<StepRecord>)

    @Delete
    suspend fun delete(item: StepRecord)

    @Query("DELETE FROM step_records WHERE timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM step_records")
    suspend fun deleteAll()
}

@Dao
interface HeartRateDao {
    @Query("SELECT * FROM heart_rate_records ORDER BY timestampMs DESC")
    fun observeAll(): Flow<List<HeartRateRecord>>

    @Query("SELECT * FROM heart_rate_records ORDER BY timestampMs DESC LIMIT 1")
    fun observeLatest(): Flow<HeartRateRecord?>

    @Query("SELECT * FROM heart_rate_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<HeartRateRecord>>

    @Query("SELECT * FROM heart_rate_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<HeartRateRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: HeartRateRecord): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<HeartRateRecord>)

    @Delete
    suspend fun delete(item: HeartRateRecord)

    @Query("DELETE FROM heart_rate_records WHERE timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM heart_rate_records")
    suspend fun deleteAll()
}

/** Sessions are ranged by wake-up time, so a night belongs to the day it ends on. */
@Dao
interface SleepDao {
    @Query("SELECT * FROM sleep_sessions ORDER BY endMs DESC")
    fun observeAll(): Flow<List<SleepSession>>

    @Query("SELECT * FROM sleep_sessions ORDER BY endMs DESC LIMIT 1")
    fun observeLatest(): Flow<SleepSession?>

    @Query("SELECT * FROM sleep_sessions WHERE endMs >= :startMs AND endMs < :endExclusiveMs ORDER BY endMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<SleepSession>>

    @Query("SELECT * FROM sleep_sessions WHERE endMs >= :startMs AND endMs < :endExclusiveMs ORDER BY endMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<SleepSession>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SleepSession): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<SleepSession>)

    @Delete
    suspend fun delete(item: SleepSession)

    @Query("DELETE FROM sleep_sessions WHERE endMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM sleep_sessions")
    suspend fun deleteAll()
}

@Dao
interface SpO2Dao {
    @Query("SELECT * FROM spo2_records ORDER BY timestampMs DESC")
    fun observeAll(): Flow<List<SpO2Record>>

    @Query("SELECT * FROM spo2_records ORDER BY timestampMs DESC LIMIT 1")
    fun observeLatest(): Flow<SpO2Record?>

    @Query("SELECT * FROM spo2_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<SpO2Record>>

    @Query("SELECT * FROM spo2_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<SpO2Record>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: SpO2Record): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<SpO2Record>)

    @Delete
    suspend fun delete(item: SpO2Record)

    @Query("DELETE FROM spo2_records WHERE timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM spo2_records")
    suspend fun deleteAll()
}

@Dao
interface StressDao {
    @Query("SELECT * FROM stress_records ORDER BY timestampMs DESC")
    fun observeAll(): Flow<List<StressRecord>>

    @Query("SELECT * FROM stress_records ORDER BY timestampMs DESC LIMIT 1")
    fun observeLatest(): Flow<StressRecord?>

    @Query("SELECT * FROM stress_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<StressRecord>>

    @Query("SELECT * FROM stress_records WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<StressRecord>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: StressRecord): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<StressRecord>)

    @Delete
    suspend fun delete(item: StressRecord)

    @Query("DELETE FROM stress_records WHERE timestampMs < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM stress_records")
    suspend fun deleteAll()
}

/** Unlike sensor readings, workouts hold notes of the user, so a sync must never replace them. */
@Dao
interface WorkoutDao {
    @Query("SELECT * FROM workout_sessions ORDER BY startMs DESC")
    fun observeAll(): Flow<List<WorkoutSession>>

    @Query("SELECT * FROM workout_sessions WHERE startMs >= :startMs AND startMs < :endExclusiveMs ORDER BY startMs ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<WorkoutSession>>

    @Query("SELECT * FROM workout_sessions WHERE startMs >= :startMs AND startMs < :endExclusiveMs ORDER BY startMs ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<WorkoutSession>

    /** Adds a workout and fails if one with the same start time exists. */
    @Insert
    suspend fun insert(item: WorkoutSession): Long

    /** For syncing: keeps workouts that are already stored. The result holds -1 for each of those. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNew(items: List<WorkoutSession>): List<Long>

    /** Saves an edited workout, which is recognised by its ID. */
    @Upsert
    suspend fun upsert(item: WorkoutSession)

    @Delete
    suspend fun delete(item: WorkoutSession)

    @Query("DELETE FROM workout_sessions")
    suspend fun deleteAll()
}

@Dao
interface AppNotificationRuleDao {
    @Query("SELECT * FROM app_notification_rules ORDER BY appLabel COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<AppNotificationRule>>

    @Query("SELECT * FROM app_notification_rules WHERE packageName = :packageName")
    fun observe(packageName: String): Flow<AppNotificationRule?>

    @Query("SELECT * FROM app_notification_rules WHERE packageName = :packageName")
    suspend fun get(packageName: String): AppNotificationRule?

    @Upsert
    suspend fun upsert(rule: AppNotificationRule)

    @Upsert
    suspend fun upsertAll(rules: List<AppNotificationRule>)

    @Query("UPDATE app_notification_rules SET enabled = :enabled WHERE packageName = :packageName")
    suspend fun setEnabled(packageName: String, enabled: Boolean): Int

    @Delete
    suspend fun delete(rule: AppNotificationRule)

    @Query("DELETE FROM app_notification_rules")
    suspend fun deleteAll()
}

@Dao
interface NotificationLogDao {
    @Query("SELECT * FROM notification_log ORDER BY timestampMs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = MAX_ENTRIES): Flow<List<NotificationLogEntry>>

    @Query("SELECT * FROM notification_log WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC, id ASC")
    fun observeRange(startMs: Long, endExclusiveMs: Long): Flow<List<NotificationLogEntry>>

    @Query("SELECT * FROM notification_log WHERE timestampMs >= :startMs AND timestampMs < :endExclusiveMs ORDER BY timestampMs ASC, id ASC")
    suspend fun getRange(startMs: Long, endExclusiveMs: Long): List<NotificationLogEntry>

    @Insert
    suspend fun insert(entry: NotificationLogEntry): Long

    /** Deletes everything except the newest [keep] entries. */
    @Query("DELETE FROM notification_log WHERE id NOT IN (SELECT id FROM notification_log ORDER BY timestampMs DESC, id DESC LIMIT :keep)")
    suspend fun prune(keep: Int = MAX_ENTRIES): Int

    @Transaction
    suspend fun insertAndPrune(entry: NotificationLogEntry): Long {
        val id = insert(entry)
        prune()
        return id
    }

    @Delete
    suspend fun delete(entry: NotificationLogEntry)

    @Query("DELETE FROM notification_log")
    suspend fun deleteAll()

    companion object {
        const val MAX_ENTRIES = 200
    }
}

@Dao
interface WatchAlarmDao {
    @Query("SELECT * FROM watch_alarms ORDER BY slotIndex ASC")
    fun observeAll(): Flow<List<WatchAlarm>>

    @Query("SELECT * FROM watch_alarms ORDER BY slotIndex ASC")
    suspend fun getAll(): List<WatchAlarm>

    @Upsert
    suspend fun upsert(alarm: WatchAlarm)

    @Upsert
    suspend fun upsertAll(alarms: List<WatchAlarm>)

    @Delete
    suspend fun delete(alarm: WatchAlarm)

    @Query("DELETE FROM watch_alarms")
    suspend fun deleteAll()
}

@Dao
interface FavoriteContactDao {
    @Query("SELECT * FROM favorite_contacts ORDER BY name COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<FavoriteContact>>

    @Query("SELECT * FROM favorite_contacts ORDER BY name COLLATE NOCASE ASC")
    suspend fun getAll(): List<FavoriteContact>

    @Upsert
    suspend fun upsert(contact: FavoriteContact)

    @Upsert
    suspend fun upsertAll(contacts: List<FavoriteContact>)

    @Delete
    suspend fun delete(contact: FavoriteContact)

    @Query("DELETE FROM favorite_contacts")
    suspend fun deleteAll()
}
