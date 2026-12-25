package com.meridian.watch

import android.app.Application
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.WatchListSync
import com.meridian.watch.data.db.MeridianDatabase
import com.meridian.watch.data.export.DataExporter
import com.meridian.watch.data.health.HealthConnectManager
import com.meridian.watch.data.prefs.UserPreferences
import com.meridian.watch.data.weather.OpenMeteoClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MeridianApp : Application() {
    /** For short commands that must finish even if the screen that started them closes. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val database: MeridianDatabase by lazy { MeridianDatabase.getInstance(this) }
    val preferences: UserPreferences by lazy { UserPreferences(this) }
    val healthConnect: HealthConnectManager by lazy { HealthConnectManager(this) }
    val weatherClient: OpenMeteoClient by lazy { OpenMeteoClient() }

    /** Shared by all screens, so that two of them never replace the same list at once. */
    val alarmSync: WatchListSync by lazy {
        WatchListSync(applicationScope, ::isWatchConnected) {
            MeridianBleController.syncAlarms(database.watchAlarmDao().getAll())
        }
    }
    val contactSync: WatchListSync by lazy {
        WatchListSync(applicationScope, ::isWatchConnected) {
            MeridianBleController.syncContacts(database.favoriteContactDao().getAll())
        }
    }
    val dataExporter: DataExporter get() = DataExporter

    override fun onCreate() {
        super.onCreate()
        MeridianBleController.initialize(this)
    }

    private fun isWatchConnected() = MeridianBleController.connectionState.value.isConnected
}
