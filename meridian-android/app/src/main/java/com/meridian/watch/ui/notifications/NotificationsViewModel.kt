package com.meridian.watch.ui.notifications

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.FeatureSwitch
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.data.db.AppNotificationRule
import com.meridian.watch.data.db.NotificationLogEntry
import com.meridian.watch.data.prefs.DndSyncMode
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.notifications.MeridianNotificationListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class InstalledApp(val packageName: String, val label: String)

class NotificationsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeridianApp
    private val ruleDao = app.database.appNotificationRuleDao()
    private val logDao = app.database.notificationLogDao()
    private val editMutex = Mutex()

    private val installedApps = MutableStateFlow<List<InstalledApp>?>(null)
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /**
     * One rule per app matching the search, or null while loading. Apps without a stored rule show the
     * default, which is what the notification listener applies to them.
     */
    val rules: StateFlow<List<AppNotificationRule>?> =
        combine(installedApps, ruleDao.observeAll(), _query) { installed, stored, query ->
            if (installed == null) return@combine null
            val byPackage = stored.associateBy { it.packageName }
            val launchable = installed.map {
                byPackage[it.packageName] ?: AppNotificationRule(packageName = it.packageName, appLabel = it.label)
            }
            // Services without a launcher icon can also post notifications.
            val others = byPackage - installed.map { it.packageName }.toSet()
            val search = query.trim()
            (launchable + others.values)
                .filter {
                    it.appLabel.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true)
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.appLabel })
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Null until the stored settings are loaded. */
    val settings: StateFlow<UserSettings?> =
        app.preferences.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val log: StateFlow<List<NotificationLogEntry>> =
        logDao.observeRecent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    init {
        viewModelScope.launch { installedApps.value = withContext(Dispatchers.IO) { loadInstalledApps() } }
    }

    private fun loadInstalledApps(): List<InstalledApp> {
        val packageManager = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, PackageManager.MATCH_DISABLED_COMPONENTS)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != app.packageName }
            .map { InstalledApp(it.packageName, packageManager.getApplicationLabel(it).toString()) }
    }

    fun setQuery(query: String) {
        _query.value = query
    }

    /** Applies [change] to the stored rule, so that quick successive edits do not undo each other. */
    fun updateRule(shown: AppNotificationRule, change: (AppNotificationRule) -> AppNotificationRule) {
        viewModelScope.launch {
            editMutex.withLock { ruleDao.upsert(change(ruleDao.get(shown.packageName) ?: shown)) }
        }
    }

    fun setDndSyncMode(mode: DndSyncMode) {
        viewModelScope.launch { app.preferences.setDndSyncMode(mode) }
    }

    fun setAppNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { app.preferences.setAppNotificationsEnabled(enabled) }
    }

    fun setCallNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            app.preferences.setCallNotificationsEnabled(enabled)
            if (MeridianBleController.connectionState.value.isConnected) {
                MeridianBleController.applyDebloatSettings(
                    mapOf(
                        FeatureSwitch.CALLS_REMIND to enabled,
                        FeatureSwitch.MISSED_CALLS_REMIND to enabled,
                    ),
                )
            }
        }
    }

    fun updateQuickReplies(change: (List<String>) -> List<String>) {
        viewModelScope.launch {
            editMutex.withLock {
                app.preferences.setQuickReplies(change(app.preferences.settings.first().quickReplies))
            }
        }
    }

    fun syncQuickReplies() {
        viewModelScope.launch {
            val replies = app.preferences.settings.first().quickReplies
            report(MeridianBleController.syncQuickReplies(replies), "Quick replies sent to the watch")
        }
    }

    /** Runs in the application scope, so the result is logged even if the user leaves the app meanwhile. */
    fun sendTestNotification() {
        app.applicationScope.launch {
            val result = MeridianBleController.sendTestNotification()
            val now = System.currentTimeMillis()
            // Reported first, so a storage problem cannot hide the outcome.
            report(result, "Test notification sent")
            logDao.insertAndPrune(
                NotificationLogEntry(
                    timestampMs = now,
                    packageName = app.packageName,
                    appLabel = "Meridian",
                    title = "Meridian",
                    preview = "Test notification. Your watch is connected.",
                    status = result.fold(
                        { MeridianNotificationListener.STATUS_SENT },
                        { MeridianNotificationListener.STATUS_FAILED },
                    ),
                    reason = result.fold({ "Test notification" }, { it.message ?: "Could not reach the watch" }),
                ),
            )
            if (result.isSuccess) app.preferences.setLastNotificationSentMs(now)
        }
    }

    fun clearLog() {
        viewModelScope.launch { logDao.deleteAll() }
    }

    private fun report(result: Result<Unit>, success: String) {
        messageChannel.trySend(result.fold({ success }, { it.message ?: "The watch did not respond" }))
    }
}
