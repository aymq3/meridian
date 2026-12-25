package com.meridian.watch.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BatterySample::class,
        StepRecord::class,
        HeartRateRecord::class,
        SleepSession::class,
        SpO2Record::class,
        StressRecord::class,
        WorkoutSession::class,
        AppNotificationRule::class,
        NotificationLogEntry::class,
        WatchAlarm::class,
        FavoriteContact::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class MeridianDatabase : RoomDatabase() {
    abstract fun batteryDao(): BatteryDao
    abstract fun stepDao(): StepDao
    abstract fun heartRateDao(): HeartRateDao
    abstract fun sleepDao(): SleepDao
    abstract fun spO2Dao(): SpO2Dao
    abstract fun stressDao(): StressDao
    abstract fun workoutDao(): WorkoutDao
    abstract fun appNotificationRuleDao(): AppNotificationRuleDao
    abstract fun notificationLogDao(): NotificationLogDao
    abstract fun watchAlarmDao(): WatchAlarmDao
    abstract fun favoriteContactDao(): FavoriteContactDao

    companion object {
        private const val DATABASE_NAME = "meridian.db"

        /** Adds workouts. Room checks the result against [WorkoutSession], so both must agree exactly. */
        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `workout_sessions` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`startMs` INTEGER NOT NULL, " +
                        "`durationSec` INTEGER NOT NULL, " +
                        "`sportType` INTEGER NOT NULL, " +
                        "`sportName` TEXT NOT NULL, " +
                        "`steps` INTEGER NOT NULL, " +
                        "`caloriesKcal` REAL NOT NULL, " +
                        "`distanceMeters` REAL NOT NULL, " +
                        "`avgHr` INTEGER, " +
                        "`maxHr` INTEGER, " +
                        "`notes` TEXT NOT NULL, " +
                        "`isCustom` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_workout_sessions_startMs` ON `workout_sessions` (`startMs`)",
                )
            }
        }

        @Volatile
        private var instance: MeridianDatabase? = null

        fun getInstance(context: Context): MeridianDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MeridianDatabase::class.java,
                    DATABASE_NAME,
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
    }
}
