package com.meridian.watch.ui.device

import android.content.Intent
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.AlbumPhotos
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.ble.WatchHardwareSettings
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.ui.common.GroupRow
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.PairWatchSheet
import com.meridian.watch.ui.common.Pill
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SectionHeader
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.hasBlePermissions
import com.meridian.watch.ui.common.hasNotificationAccess
import com.meridian.watch.ui.common.isBatteryExempt
import com.meridian.watch.ui.common.openAppDetails
import com.meridian.watch.ui.common.openBatteryOptimizationSettings
import com.meridian.watch.ui.common.openNotificationAccessSettings
import com.meridian.watch.ui.common.rememberBlePermissionRequest
import com.meridian.watch.ui.theme.meridianColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(
    onOpenCamera: () -> Unit,
    onOpenWatchfaces: () -> Unit,
    onOpenWatchApps: () -> Unit,
    onOpenWatchSettings: () -> Unit,
    onOpenWatchUtilities: () -> Unit,
    onOpenWatchAlbum: () -> Unit,
    onOpenWorkouts: () -> Unit,
    onOpenDataManagement: () -> Unit,
    viewModel: DeviceViewModel = viewModel(),
    dataViewModel: DataViewModel = viewModel(),
    workoutsViewModel: WorkoutsViewModel = viewModel(),
) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val loadedSettings by viewModel.settings.collectAsStateWithLifecycle()
    val alarms by viewModel.alarms.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val hardware by viewModel.hardware.collectAsStateWithLifecycle()
    val isWorkoutActive by workoutsViewModel.isActive.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showPairing by rememberSaveable { mutableStateOf(false) }

    MessageEffect(viewModel.messages, snackbar)
    // An export or sync can finish after its own screen was closed.
    MessageEffect(dataViewModel.messages, snackbar)
    MessageEffect(workoutsViewModel.messages, snackbar)

    Scaffold(
        topBar = { TopAppBar(title = { Text("Device") }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val settings = loadedSettings ?: return@Scaffold
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("connection") {
                ConnectionHealthCard(
                    connection, settings, onPair = { showPairing = true }, onReconnect = viewModel::connect,
                )
            }
            item("actions") {
                QuickActions(
                    isConnected = connection.isConnected,
                    isFindBusy = DeviceAction.FIND_WATCH in running,
                    onFindWatch = viewModel::findWatch,
                    onOpenCamera = onOpenCamera,
                )
            }
            item("tools-header") { SectionHeader("Settings & tools") }
            item("tools") {
                val count = 7
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    LinkRow(
                        "Watchface Studio", describeWatchfaces(connection), Icons.Default.Widgets,
                        index = 0, count, onOpenWatchfaces,
                    )
                    LinkRow(
                        "Watch Apps & Features", "Disable unused watch features & AOD", Icons.Default.Apps,
                        index = 1, count, onOpenWatchApps,
                    )
                    LinkRow(
                        "Display & Watch Preferences", describePreferences(hardware), Icons.Default.Tune,
                        index = 2, count, onOpenWatchSettings,
                    )
                    LinkRow(
                        "Alarms, Contacts & Weather", describeUtilities(alarms.size, contacts.size, settings),
                        Icons.Default.Alarm, index = 3, count, onOpenWatchUtilities,
                    )
                    LinkRow(
                        "Workouts", if (isWorkoutActive) "Workout in progress" else "GPS tracking, history & GPX export",
                        Icons.AutoMirrored.Filled.DirectionsRun, index = 4, count, onOpenWorkouts,
                    )
                    LinkRow(
                        "Watch Photo Album", describeAlbum(hardware), Icons.Default.PhotoLibrary,
                        index = 5, count, onOpenWatchAlbum,
                    )
                    LinkRow(
                        "Health Connect & Data Export", "Sync health data & export CSV/JSON",
                        Icons.Default.HealthAndSafety, index = 6, count, onOpenDataManagement,
                    )
                }
            }
        }
    }

    val settings = loadedSettings
    if (showPairing && settings != null) {
        PairWatchSheet(
            pairedAddress = settings.pairedDeviceAddress,
            pairedName = settings.pairedDeviceName,
            onConnect = { address, name ->
                showPairing = false
                viewModel.connect(address, name)
            },
            onDismiss = { showPairing = false },
        )
    }
}

private fun counted(count: Int, noun: String) = "$count $noun${if (count == 1) "" else "s"}"

private fun describeWatchfaces(connection: WatchConnectionState): String =
    if (connection.watchfaceNames.isEmpty()) "Manage & install .zip faces"
    else "${counted(connection.watchfaceNames.size, "face")} installed"

/** The values read from the watch, or what the screen contains while there are none. */
private fun describePreferences(hardware: WatchHardwareSettings): String = listOfNotNull(
    hardware.brightness?.let { "Brightness $it%" },
    hardware.use24Hour?.let { if (it) "24h" else "12h" },
    hardware.useImperialUnits?.let { if (it) "mi" else "km" },
).joinToString(" · ").ifEmpty { "Brightness, units, profile, sensors & reboot" }

private fun describeAlbum(hardware: WatchHardwareSettings): String =
    if (hardware.albumIds.isEmpty()) "Add photos to the watch"
    else "${hardware.albumIds.size} of ${AlbumPhotos.MAX_PHOTOS} photos"

private fun describeUtilities(alarmCount: Int, contactCount: Int, settings: UserSettings): String = listOf(
    counted(alarmCount, "alarm"),
    counted(contactCount, "contact"),
    if (settings.weatherEnabled) settings.weatherCity.ifEmpty { "No city" } else "Weather off",
).joinToString(" · ")

// region Connection health

@Composable
private fun ConnectionHealthCard(
    connection: WatchConnectionState,
    settings: UserSettings,
    onPair: () -> Unit,
    onReconnect: (address: String, name: String?) -> Unit,
) {
    val context = LocalContext.current
    var hasBluetooth by remember { mutableStateOf(context.hasBlePermissions()) }
    var hasListener by remember { mutableStateOf(context.hasNotificationAccess()) }
    var isExempt by remember { mutableStateOf(context.isBatteryExempt()) }
    // The user changes these in system settings and then returns.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasBluetooth = context.hasBlePermissions()
        hasListener = context.hasNotificationAccess()
        isExempt = context.isBatteryExempt()
    }
    val address = settings.pairedDeviceAddress
    val reconnect = { if (address != null) onReconnect(address, settings.pairedDeviceName) else onPair() }
    val requestBluetooth = rememberBlePermissionRequest { granted ->
        hasBluetooth = granted
        if (granted && address != null && !connection.isConnected) reconnect()
    }

    val checks = listOf(
        ConnectionCheck(
            "Bluetooth permissions", hasBluetooth,
            if (hasBluetooth) "Allowed" else "Needed to find and reach the watch",
            if (hasBluetooth) "Settings" else "Allow",
        ) { if (hasBluetooth) context.openAppDetails() else requestBluetooth() },
        ConnectionCheck(
            "Watch paired", address != null,
            if (address != null) settings.pairedDeviceName ?: "Saved" else "No watch saved yet",
            if (address != null) "Change" else "Pair",
            onPair,
        ),
        ConnectionCheck(
            "Notification access", hasListener,
            if (hasListener) "Allowed" else "Needed to forward notifications",
            if (hasListener) "Settings" else "Allow",
        ) { context.openNotificationAccessSettings() },
        ConnectionCheck(
            "Battery optimization", isExempt,
            if (isExempt) "Meridian is exempt" else "Android may cut the connection in the background",
            if (isExempt) "Settings" else "Exempt",
        ) { context.openBatteryOptimizationSettings() },
        ConnectionCheck(
            "Watch connection", connection.isConnected,
            if (connection.isConnected) "Live" else connection.lastError ?: "Not connected",
            if (address == null) "Pair" else "Reconnect",
        ) { reconnect() },
    )
    val failing = checks.filterNot { it.isOk }
    var showAll by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        "Connection health",
        Icons.Default.NetworkCheck,
        Modifier.animateContentSize(),
        trailing = {
            Pill(
                if (failing.isEmpty()) "All good" else "${failing.size} to fix",
                if (failing.isEmpty()) MaterialTheme.meridianColors.good else MaterialTheme.meridianColors.warning,
            )
        },
    ) {
        val name = connection.deviceName ?: settings.pairedDeviceName
        val shownAddress = connection.deviceAddress ?: address
        Column {
            Text(
                name ?: if (shownAddress == null) "No watch paired" else "Watch",
                style = MaterialTheme.typography.titleLarge,
            )
            if (shownAddress != null) {
                SupportingText("$shownAddress · Firmware ${connection.firmwareVersion ?: "not read yet"}")
            }
        }
        (if (showAll) checks else failing).forEach { CheckRow(it) }
        TextButton(onClick = { showAll = !showAll }) {
            Text(if (showAll) "Show less" else "Show all ${checks.size} checks")
        }
    }
}

private class ConnectionCheck(
    val title: String,
    val isOk: Boolean,
    val detail: String,
    val action: String,
    val onAction: () -> Unit,
)

@Composable
private fun CheckRow(check: ConnectionCheck) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            if (check.isOk) Icons.Default.CheckCircle else Icons.Default.Warning,
            contentDescription = if (check.isOk) "OK" else "Needs attention",
            tint = if (check.isOk) MaterialTheme.meridianColors.good else MaterialTheme.meridianColors.warning,
        )
        Column(Modifier.weight(1f)) {
            Text(check.title)
            SupportingText(check.detail)
        }
        TextButton(
            onClick = check.onAction,
            Modifier.semantics { contentDescription = "${check.action}: ${check.title}" },
        ) { Text(check.action) }
    }
}

// endregion
// region Quick actions

@Composable
private fun QuickActions(
    isConnected: Boolean,
    isFindBusy: Boolean,
    onFindWatch: (start: Boolean) -> Unit,
    onOpenCamera: () -> Unit,
) {
    val context = LocalContext.current
    var isFinding by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val tile = Modifier.weight(1f).fillMaxHeight()
        QuickAction("Find Watch", Icons.Default.TravelExplore, tile, enabled = !isFindBusy) {
            // Without a connection this only reports why the watch cannot ring.
            onFindWatch(true)
            isFinding = isConnected
        }
        QuickAction("Find Phone", Icons.Default.PhoneAndroid, tile) {
            context.startActivity(Intent(context, FindPhoneActivity::class.java))
        }
        QuickAction("Camera Shutter", Icons.Default.PhotoCamera, tile, onClick = onOpenCamera)
    }
    if (isFinding) {
        AlertDialog(
            onDismissRequest = { isFinding = false },
            title = { Text("Find watch") },
            text = { Text("The watch rings if it is in range. Stop it once you have found it.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isFinding = false
                        onFindWatch(false)
                    },
                    enabled = !isFindBusy,
                ) { Text("Stop") }
            },
            dismissButton = {
                TextButton(onClick = { onFindWatch(true) }, enabled = !isFindBusy) { Text("Ring again") }
            },
        )
    }
}

@Composable
private fun QuickAction(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = Surface(
    onClick = onClick,
    modifier = modifier,
    enabled = enabled,
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
) {
    Column(
        Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RowIcon(icon)
        Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
    }
}

// endregion
// region Rows and layout shared by the Device screens

@Composable
private fun LinkRow(
    title: String,
    supporting: String,
    icon: ImageVector,
    index: Int,
    count: Int,
    onClick: () -> Unit,
) = GroupRow(
    title, index, count,
    supporting = supporting,
    leading = { RowIcon(icon) },
    trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
    onClick = onClick,
)

@Composable
internal fun RowIcon(icon: ImageVector) =
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)

/** A row inside a card with one text button. */
@Composable
internal fun ActionRow(
    title: String,
    supporting: String,
    icon: ImageVector,
    action: String,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RowIcon(icon)
        Column(Modifier.weight(1f)) {
            Text(title)
            SupportingText(supporting)
        }
        TextButton(
            onClick = onAction,
            Modifier.semantics { contentDescription = "$action: $title" },
            enabled = enabled,
        ) { Text(action) }
    }
}

/** A screen opened from the Device tab: a title with a Back button above a list of cards. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeviceSubScreen(
    title: String,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit,
) = Scaffold(
    topBar = {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            },
        )
    },
    snackbarHost = { SnackbarHost(snackbar) },
) { padding ->
    LazyColumn(
        Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

// endregion
