package com.meridian.watch.ble

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.meridian.watch.data.db.BatterySample
import com.meridian.watch.data.db.MeridianDatabase
import com.meridian.watch.data.prefs.UserPreferences
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionStatus { DISCONNECTED, SCANNING, CONNECTING, CONNECTED }

/**
 * Settings stored on the watch. A null value has not been read, which stays so if the firmware does
 * not support the setting.
 */
data class WatchHardwareSettings(
    /** Percent. */
    val brightness: Int? = null,
    /** [Kw333Protocol.DISPLAY_ALWAYS_ON] means the screen stays on. */
    val displayDurationSec: Int? = null,
    /** 0 means vibration is off. */
    val vibrationLevel: Int? = null,
    val volumeLevel: Int? = null,
    val wearRightWrist: Boolean? = null,
    val useImperialUnits: Boolean? = null,
    val useFahrenheit: Boolean? = null,
    val use24Hour: Boolean? = null,
    val stepGoal: Int? = null,
    val hrAlarmEnabled: Boolean? = null,
    val hrAlarmHighBpm: Int? = null,
    val hrAlarmLowBpm: Int? = null,
    /** The watch cannot report its emergency contact, so this is only what was last sent to it. */
    val emergencyContactName: String? = null,
    val emergencyContactPhone: String? = null,
    /** Language codes are explained by [WatchLanguages]. The list is empty if the watch has none to report. */
    val languageCode: Int? = null,
    val supportedLanguages: List<Int> = emptyList(),
    val passcodeEnabled: Boolean? = null,
    /** Empty if the watch has no code. */
    val passcode: String? = null,
    val sedentarySchedule: ReminderSchedule? = null,
    val drinkWaterSchedule: ReminderSchedule? = null,
    /** IDs of the photos on the watch, for [MeridianBleController.deleteAlbumPhoto]. */
    val albumIds: List<String> = emptyList(),
    val albumFreeBytes: Long? = null,
) {
    /** Keeps the lock code out of logs. */
    override fun toString(): String = "WatchHardwareSettings(" +
        "brightness=$brightness, displayDurationSec=$displayDurationSec, vibrationLevel=$vibrationLevel, " +
        "volumeLevel=$volumeLevel, wearRightWrist=$wearRightWrist, useImperialUnits=$useImperialUnits, " +
        "useFahrenheit=$useFahrenheit, use24Hour=$use24Hour, stepGoal=$stepGoal, hrAlarmEnabled=$hrAlarmEnabled, " +
        "hrAlarmHighBpm=$hrAlarmHighBpm, hrAlarmLowBpm=$hrAlarmLowBpm, languageCode=$languageCode, " +
        "supportedLanguages=$supportedLanguages, passcodeEnabled=$passcodeEnabled, " +
        "sedentarySchedule=$sedentarySchedule, drinkWaterSchedule=$drinkWaterSchedule, albumIds=$albumIds, " +
        "albumFreeBytes=$albumFreeBytes)"
}

/** Null or empty values have not been read from the watch yet. */
data class WatchConnectionState(
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val deviceAddress: String? = null,
    val deviceName: String? = null,
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    val firmwareVersion: String? = null,
    val lastSyncMs: Long = 0L,
    val watchfaceNames: List<String> = emptyList(),
    val debloatSwitches: Map<FeatureSwitch, Boolean> = emptyMap(),
    val lastError: String? = null,
    val capabilities: DeviceCapabilities = DeviceCapabilities(),
    val hardwareSettings: WatchHardwareSettings = WatchHardwareSettings(),
    /** While true, notifications are held back; see [MeridianBleController.setDndOnWatch]. */
    val isDndActive: Boolean = false,
) {
    val isConnected: Boolean get() = status == ConnectionStatus.CONNECTED
}

/** Foreground service that keeps the watch connected. Use [MeridianBleController] to talk to it. */
class MeridianBleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val loopMutex = Mutex()
    private val syncMutex = Mutex()
    private val retryNow = Channel<Unit>(Channel.CONFLATED)
    private val bluetoothOn = MutableStateFlow(false)
    private var loopJob: Job? = null
    private var loopAddress: String? = null
    private var lowBatteryAlerted = false
    private var fullChargeAlerted = false

    private lateinit var queue: GattQueue
    private lateinit var database: MeridianDatabase
    private lateinit var preferences: UserPreferences
    internal lateinit var driver: Kw333Driver
        private set
    internal lateinit var pushDriver: SifliPushDriver
        private set

    private val notificationManager get() = getSystemService(NotificationManager::class.java)
    private val bluetoothAdapter: BluetoothAdapter?
        get() = getSystemService(BluetoothManager::class.java)?.adapter

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> onBluetoothStateChanged(
                    intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR),
                )
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> scope.launch {
                    if (connectionState.value.isConnected) reportErrors("set the time") { syncTime() }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        MeridianBleController.initialize(this)
        database = MeridianDatabase.getInstance(this)
        preferences = UserPreferences(this)
        queue = GattQueue(this)
        driver = Kw333Driver(queue, scope)
        pushDriver = SifliPushDriver(queue, scope)
        bluetoothOn.value = bluetoothAdapter?.isEnabled == true
        createChannels()
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch { driver.watchEvents.collect(::onWatchEvent) }
        scope.launch {
            connectionState.map { statusText(it) }.distinctUntilChanged().collect {
                if (active === this@MeridianBleService) notificationManager.notify(ID_CONNECTION, connectionNotification(it))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this,
                ID_CONNECTION,
                connectionNotification(statusText(connectionState.value)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: SecurityException) {
            return abandonStart("Bluetooth permission is missing", e)
        } catch (e: IllegalStateException) {
            return abandonStart("Android blocked the background connection. Open the app to reconnect.", e)
        }
        active = this
        ensureConnecting()
        return START_STICKY
    }

    private fun abandonStart(message: String, cause: Exception): Int {
        Log.w(TAG, message, cause)
        _connectionState.update { it.copy(lastError = message) }
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (active === this) active = null
        unregisterReceiver(systemReceiver)
        scope.cancel()
        queue.close()
        _connectionState.update { it.copy(status = ConnectionStatus.DISCONNECTED) }
        super.onDestroy()
    }

    /** Stops reconnecting and ends the service. The pairing stays saved. */
    internal fun shutDown() {
        active = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // region Connection

    private fun ensureConnecting() {
        scope.launch {
            loopMutex.withLock {
                val settings = preferences.settings.first()
                val address = settings.pairedDeviceAddress
                if (address == null || !BluetoothAdapter.checkBluetoothAddress(address)) {
                    shutDown()
                    return@launch
                }
                if (loopJob?.isActive == true && loopAddress == address) {
                    retryNow.trySend(Unit)
                    return@launch
                }
                loopJob?.cancelAndJoin()
                loopAddress = address
                _connectionState.update {
                    // Readings of a previously paired watch must not be shown for this one.
                    val base = if (it.deviceAddress == address) it else WatchConnectionState(isDndActive = it.isDndActive)
                    base.copy(
                        deviceAddress = address,
                        deviceName = settings.pairedDeviceName,
                        lastSyncMs = settings.lastSyncTimestampMs,
                    )
                }
                loopJob = scope.launch { connectionLoop(address) }
            }
        }
    }

    private suspend fun connectionLoop(address: String) {
        var failures = 0
        try {
            while (true) {
                if (!bluetoothOn.value) {
                    _connectionState.update { it.copy(lastError = "Bluetooth is off") }
                    bluetoothOn.first { it }
                    failures = 0
                }
                try {
                    runSession(address, scanFirst = failures > 0) { failures = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    onSessionFailed("Bluetooth permission is missing", e)
                } catch (e: Exception) {
                    onSessionFailed(e.message ?: "Connection failed", e)
                }
                _connectionState.update { it.copy(status = ConnectionStatus.DISCONNECTED) }
                withTimeoutOrNull(BACKOFF_MS[minOf(failures, BACKOFF_MS.lastIndex)]) { retryNow.receive() }
                failures++
            }
        } finally {
            queue.close()
            _connectionState.update { it.copy(status = ConnectionStatus.DISCONNECTED) }
        }
    }

    private fun onSessionFailed(message: String, cause: Exception) {
        Log.w(TAG, message, cause)
        queue.close()
        _connectionState.update { it.copy(lastError = message) }
    }

    /** Connects, syncs, and returns when the connection ends. */
    private suspend fun runSession(address: String, scanFirst: Boolean, onConnected: () -> Unit) {
        val adapter = bluetoothAdapter ?: throw GattException("This phone has no Bluetooth")
        // Scanning refreshes the address type Android needs, which it forgets when Bluetooth restarts.
        val device = (if (scanFirst) scanFor(adapter, address) else null) ?: adapter.getRemoteDevice(address)
        _connectionState.update { it.copy(status = ConnectionStatus.CONNECTING) }
        queue.connect(device)
        driver.initialize()
        onConnected()
        _connectionState.update {
            it.copy(
                status = ConnectionStatus.CONNECTED,
                lastError = null,
                capabilities = driver.capabilities.value,
            )
        }
        coroutineScope {
            val sync = launch { syncAll() }
            queue.awaitDisconnect()
            sync.cancel()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun scanFor(adapter: BluetoothAdapter, address: String): BluetoothDevice? {
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<BluetoothDevice?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                found.complete(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                found.complete(null)
            }
        }
        val filters = listOf(ScanFilter.Builder().setDeviceAddress(address).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        _connectionState.update { it.copy(status = ConnectionStatus.SCANNING) }
        return try {
            scanner.startScan(filters, settings, callback)
            try {
                withTimeoutOrNull(SCAN_TIMEOUT_MS) { found.await() }
            } finally {
                scanner.stopScan(callback)
            }
        } catch (e: SecurityException) {
            // Scanning needs its own permission; connecting directly may still work.
            Log.i(TAG, "Not allowed to scan", e)
            null
        } catch (e: IllegalStateException) {
            // CancellationException is an IllegalStateException and must not be swallowed.
            if (e is CancellationException) throw e
            Log.i(TAG, "Bluetooth was turned off while scanning", e)
            null
        }
    }

    private fun onBluetoothStateChanged(state: Int) {
        when (state) {
            BluetoothAdapter.STATE_ON -> {
                bluetoothOn.value = true
                retryNow.trySend(Unit)
            }
            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                bluetoothOn.value = false
                queue.close()
            }
        }
    }

    // endregion
    // region Sync

    /**
     * Reads everything from the watch and opens its notification filters. Parts it does not support
     * are skipped and named in lastError.
     */
    internal suspend fun syncAll() = syncMutex.withLock {
        val failed = mutableListOf<String>()
        suspend fun step(name: String, block: suspend () -> Unit) {
            try {
                block()
            } catch (e: WatchProtocolException) {
                Log.w(TAG, "Sync step failed: $name", e)
                failed += name
            }
        }
        step("time") { syncTime() }
        step("battery") { onBattery(driver.getBattery()) }
        step("firmware version") {
            val version = driver.getFirmwareVersion()
            _connectionState.update { it.copy(firmwareVersion = version) }
        }
        step("watchfaces") { refreshWatchfaces() }
        step("feature switches") { onFeatureMask(driver.getFeatureMask()) }
        if (failed.size == BASIC_SYNC_STEPS) throw WatchProtocolException("Watch is not answering")
        step("social app switches") { driver.enableAllSocialAppSwitches() }
        step("notification switches") { enableNotificationSwitches() }
        readHardwareSettings()
        HealthHistorySync(driver, database).sync()
        if (preferences.settings.first().weatherEnabled) {
            MeridianBleController.syncWeather().onFailure { Log.i(TAG, "Weather was not updated: ${it.message}") }
        }

        val now = System.currentTimeMillis()
        preferences.setLastSyncTimestampMs(now)
        _connectionState.update {
            val error = if (failed.isEmpty()) null else "Could not sync: ${failed.joinToString()}"
            it.copy(lastSyncMs = now, lastError = error)
        }
    }

    /** Setting the time also sets the clock format, so a format chosen for the watch must be kept. */
    private suspend fun syncTime() = driver.setDeviceTime(
        ZonedDateTime.now(),
        use24Hour = preferences.settings.first().watchUse24Hour ?: DateFormat.is24HourFormat(this),
    )

    /**
     * Reads what the firmware supports and keeps the previous value of everything else. Missing
     * settings are normal and not reported as errors.
     */
    private suspend fun readHardwareSettings() {
        var timeouts = 0
        suspend fun <T> read(name: String, block: suspend () -> T): T? {
            if (timeouts >= MAX_SETTING_TIMEOUTS) return null
            return try {
                block()
            } catch (e: WatchProtocolException) {
                Log.i(TAG, "Setting not read: $name (${e.message})")
                if (e is WatchTimeoutException) timeouts++
                null
            }
        }
        val brightness = read("brightness") { driver.getBrightness() }
        val displayDuration = read("display duration") { driver.getDisplayDuration() }
        val imperial = read("unit") { driver.getUnit() }
        val fahrenheit = read("temperature unit") { driver.getWeatherUnit() }
        val use24Hour = read("time format") { driver.getTimeFormat() }
        val goals = read("goals") { driver.getGoals() }
        val heartRateAlarm = read("heart rate alarm") { driver.getHeartRateAlarm() }
        // Firmware V1.2.0B49 lacks these three, so they come last.
        val vibration = read("vibration") { driver.getVibrationSettings() }
        val volume = read("volume") { driver.getVolume() }
        val rightWrist = read("wrist") { driver.getWearHabit() }
        // A separate allowance, so that the three above cannot keep these from being read.
        timeouts = 0
        val language = read("language") { driver.getLanguage() }
        val languages = read("language list") { driver.getSupportedLanguages() }
        val sedentary = read("sedentary reminder") { driver.getSedentaryReminder() }
        val drinkWater = read("drink water reminder") { driver.getDrinkWaterReminder() }
        val passcode = read("passcode") { driver.getPasscodeAndSwitch() }
        val albumIds = read("photo list") { driver.getAlbumIds() }
        val albumFreeBytes = read("photo storage") { driver.getAlbumIdleStorage() }
        updateHardwareSettings {
            it.copy(
                brightness = brightness ?: it.brightness,
                displayDurationSec = displayDuration ?: it.displayDurationSec,
                vibrationLevel = vibration?.level ?: it.vibrationLevel,
                volumeLevel = volume ?: it.volumeLevel,
                wearRightWrist = rightWrist ?: it.wearRightWrist,
                useImperialUnits = imperial ?: it.useImperialUnits,
                useFahrenheit = fahrenheit ?: it.useFahrenheit,
                use24Hour = use24Hour ?: it.use24Hour,
                stepGoal = goals?.steps ?: it.stepGoal,
                hrAlarmEnabled = heartRateAlarm?.enabled ?: it.hrAlarmEnabled,
                hrAlarmHighBpm = heartRateAlarm?.maxBpm ?: it.hrAlarmHighBpm,
                hrAlarmLowBpm = heartRateAlarm?.minBpm ?: it.hrAlarmLowBpm,
                languageCode = language ?: languages?.current ?: it.languageCode,
                supportedLanguages = languages?.supported ?: it.supportedLanguages,
                passcodeEnabled = passcode?.enabled ?: it.passcodeEnabled,
                passcode = passcode?.passcode ?: it.passcode,
                sedentarySchedule = sedentary ?: it.sedentarySchedule,
                drinkWaterSchedule = drinkWater ?: it.drinkWaterSchedule,
                albumIds = albumIds?.map(Int::toString) ?: it.albumIds,
                albumFreeBytes = albumFreeBytes ?: it.albumFreeBytes,
            )
        }
    }

    internal fun updateHardwareSettings(change: (WatchHardwareSettings) -> WatchHardwareSettings) =
        _connectionState.update { it.copy(hardwareSettings = change(it.hardwareSettings)) }

    /**
     * The watch silently drops messages while these are off. Which notifications to forward is
     * decided on the phone, by NotificationRuleEngine.
     */
    private suspend fun enableNotificationSwitches() {
        val required = listOf(FeatureSwitch.MESSAGE_REMIND, FeatureSwitch.SOCIAL_REMIND)
        val switches = onFeatureMask(driver.updateFeatureSwitches(required.associateWith { true }))
        val refused = required.filter { switches[it] != true }
        if (refused.isNotEmpty()) {
            throw WatchProtocolException("Watch did not enable: ${refused.joinToString { it.label }}")
        }
    }

    internal suspend fun refreshWatchfaces(): List<String> {
        val names = driver.getWatchfaceNames()
        _connectionState.update { it.copy(watchfaceNames = names) }
        return names
    }

    /** The free space is optional; a watch that cannot list its photos is an error. */
    internal suspend fun refreshAlbum(): List<Int> {
        val ids = driver.getAlbumIds()
        val freeBytes = try {
            driver.getAlbumIdleStorage()
        } catch (e: WatchProtocolException) {
            Log.i(TAG, "Photo storage not read: ${e.message}")
            null
        }
        updateHardwareSettings { it.copy(albumIds = ids.map(Int::toString), albumFreeBytes = freeBytes) }
        return ids
    }

    internal suspend fun syncWorkouts(): Int = syncMutex.withLock { HealthHistorySync(driver, database).syncWorkouts() }

    internal fun onFeatureMask(mask: Long): Map<FeatureSwitch, Boolean> {
        val switches = Kw333Protocol.switchesFromMask(mask)
        _connectionState.update { it.copy(debloatSwitches = switches) }
        return switches
    }

    private suspend fun onBattery(battery: WatchBattery) {
        _connectionState.update { it.copy(batteryPercent = battery.percent, isCharging = battery.isCharging) }
        database.batteryDao().insert(
            BatterySample(
                timestampMs = System.currentTimeMillis(),
                levelPercent = battery.percent,
                isCharging = battery.isCharging,
            ),
        )
        val settings = preferences.settings.first()
        val isLow = battery.percent < LOW_BATTERY_PERCENT && !battery.isCharging
        if (isLow && !lowBatteryAlerted && settings.lowBatteryAlertEnabled) {
            showAlert(ID_BATTERY, "Watch battery is low", "${battery.percent}% left")
        }
        lowBatteryAlerted = isLow
        val isFull = battery.percent == 100 && battery.isCharging
        if (isFull && !fullChargeAlerted && settings.fullChargeAlertEnabled) {
            showAlert(ID_BATTERY, "Watch is fully charged", "You can take it off the charger")
        }
        fullChargeAlerted = isFull
        if (!isLow && !isFull) notificationManager.cancel(ID_BATTERY)
    }

    // endregion
    // region Events

    private suspend fun onWatchEvent(event: WatchEvent) {
        when (event) {
            WatchEvent.FindPhoneStart -> startFindPhone()
            WatchEvent.FindPhoneStop -> notificationManager.cancel(ID_FIND_PHONE)
            is WatchEvent.BatteryUpdate -> reportErrors("store the battery level") { onBattery(event.battery) }
            else -> Unit
        }
        _watchEvents.emit(event)
    }

    /**
     * Opens the ringing screen. Android may block activity starts from the background, so a
     * full-screen notification covers that case.
     */
    private fun startFindPhone() {
        // Named by string because the screen belongs to the UI layer.
        val intent = Intent()
            .setClassName(this, FIND_PHONE_ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(
            this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_FIND_PHONE)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("Your watch is looking for this phone")
            .setContentText("Tap to stop ringing")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(pending)
            .setFullScreenIntent(pending, true)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(ID_FIND_PHONE, notification)
        try {
            startActivity(intent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not open the find-phone screen", e)
        }
    }

    private suspend fun reportErrors(action: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not $action", e)
        }
    }

    // endregion
    // region Notifications

    private fun createChannels() = notificationManager.createNotificationChannels(
        listOf(
            NotificationChannel(CHANNEL_CONNECTION, "Watch connection", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
            NotificationChannel(CHANNEL_BATTERY, "Watch battery", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_FIND_PHONE, "Find my phone", NotificationManager.IMPORTANCE_HIGH),
        ),
    )

    private fun statusText(state: WatchConnectionState): String {
        val name = state.deviceName ?: "Watch"
        return when (state.status) {
            ConnectionStatus.CONNECTED -> state.batteryPercent?.let { "$name connected, $it%" } ?: "$name connected"
            ConnectionStatus.CONNECTING -> "Connecting to $name"
            ConnectionStatus.SCANNING -> "Looking for $name"
            ConnectionStatus.DISCONNECTED -> "$name is not connected"
        }
    }

    private fun connectionNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_CONNECTION)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(text)
            .setContentIntent(openAppIntent())
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun showAlert(id: Int, title: String, text: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_BATTERY)
            .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        notificationManager.notify(id, notification)
    }

    private fun openAppIntent(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
    }

    // endregion

    companion object {
        private const val TAG = "MeridianBleService"
        private const val FIND_PHONE_ACTIVITY = "com.meridian.watch.ui.device.FindPhoneActivity"
        private const val CHANNEL_CONNECTION = "watch_connection"
        private const val CHANNEL_BATTERY = "watch_battery"
        private const val CHANNEL_FIND_PHONE = "find_phone"
        private const val ID_CONNECTION = 1
        private const val ID_BATTERY = 2
        private const val ID_FIND_PHONE = 3
        private const val LOW_BATTERY_PERCENT = 15
        private const val BASIC_SYNC_STEPS = 5
        private const val MAX_SETTING_TIMEOUTS = 2
        private const val SCAN_TIMEOUT_MS = 10_000L
        private val BACKOFF_MS = longArrayOf(2_000, 4_000, 8_000, 16_000, 30_000)

        private val _connectionState = MutableStateFlow(WatchConnectionState())
        val connectionState: StateFlow<WatchConnectionState> = _connectionState.asStateFlow()

        private val _watchEvents = MutableSharedFlow<WatchEvent>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val watchEvents: SharedFlow<WatchEvent> = _watchEvents.asSharedFlow()

        /** The running service, or null. */
        @Volatile
        internal var active: MeridianBleService? = null
            private set

        internal fun setDndActive(enabled: Boolean) = _connectionState.update { it.copy(isDndActive = enabled) }

        /** Throws [IllegalStateException] if Android does not allow a background start right now. */
        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, MeridianBleService::class.java))

        /** Like [start], for callers that can do nothing about a refusal. */
        internal fun tryStart(context: Context) {
            try {
                start(context)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Android refused to start the watch service", e)
            }
        }
    }
}
