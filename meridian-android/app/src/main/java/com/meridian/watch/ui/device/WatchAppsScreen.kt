package com.meridian.watch.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.FeatureSwitch
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.ui.common.ConfirmDialog
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.SwitchRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WatchAppsScreen(onBack: () -> Unit, viewModel: WatchAppsViewModel = viewModel()) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var toDelete by rememberSaveable { mutableStateOf<String?>(null) }
    val canEdit = connection.isConnected && !isBusy

    MessageEffect(viewModel.messages, snackbar)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Watch Apps & Features") },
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
        ) {
            item("actions") {
                ActionsCard(
                    connection,
                    enabled = canEdit && pending.isEmpty(),
                    isRefreshing = isBusy,
                    onDisableUnused = viewModel::disableUnused,
                    onRefresh = viewModel::refresh,
                )
            }
            items(WatchFeatureCategory.entries, key = { it.name }) { category ->
                SectionCard(category.title, category.icon) {
                    category.features.forEach { feature ->
                        val reported = connection.debloatSwitches[feature]
                        SwitchRow(
                            feature.label,
                            checked = pending[feature] ?: reported ?: false,
                            onCheckedChange = { viewModel.setFeature(feature, it) },
                            supporting = if (reported == null) "Not read from the watch yet" else feature.hint,
                            enabled = canEdit && reported != null && feature !in pending,
                        )
                    }
                }
            }
            item("watchfaces") {
                WatchfacesCard(connection, enabled = canEdit && pending.isEmpty(), onDelete = { toDelete = it })
            }
            item("info") { FirmwareInfoCard() }
        }
    }

    toDelete?.let { name ->
        ConfirmDialog(
            title = "Delete $name?",
            text = "It is removed from the watch. Meridian keeps no copy.",
            confirm = "Delete",
            onConfirm = { viewModel.deleteWatchface(name) },
            onDismiss = { toDelete = null },
        )
    }
}

@Composable
private fun ActionsCard(
    connection: WatchConnectionState,
    enabled: Boolean,
    isRefreshing: Boolean,
    onDisableUnused: () -> Unit,
    onRefresh: () -> Unit,
) {
    val switches = connection.debloatSwitches
    val unusedOn = UNUSED_FEATURES.count { switches[it] == true }
    SectionCard("Save battery", Icons.Default.PowerSettingsNew) {
        Text(
            when {
                !connection.isConnected -> "Connect the watch to change its features."
                switches.isEmpty() -> "Refresh to read the features from the watch."
                unusedOn == 0 -> "All non-essential features are off."
                else -> "$unusedOn non-essential ${if (unusedOn == 1) "feature is" else "features are"} on."
            },
        )
        Button(
            onClick = onDisableUnused,
            Modifier.fillMaxWidth().heightIn(min = 52.dp),
            enabled = enabled && unusedOn > 0,
        ) {
            Icon(Icons.Default.PowerSettingsNew, contentDescription = null, Modifier.size(18.dp))
            Text("Hide / Disable Unused", Modifier.padding(start = 8.dp))
        }
        SupportingText(
            "Turns off sleep, SpO2 and stress tracking, sport mode, activity reminders, the anti-lost alert, " +
                "super alarm and repeat alerts. Sleep and SpO2 on Today then stop updating.",
        )
        FilledTonalButton(onClick = onRefresh, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) {
            Icon(Icons.Default.Refresh, contentDescription = null, Modifier.size(18.dp))
            Text(if (isRefreshing) "Working…" else "Refresh from Watch", Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun WatchfacesCard(connection: WatchConnectionState, enabled: Boolean, onDelete: (String) -> Unit) {
    SectionCard("Custom watchfaces & QuickJS apps", Icons.Default.Widgets) {
        if (connection.watchfaceNames.isEmpty()) {
            SupportingText(
                if (connection.isConnected) "The watch reported none." else "Connect the watch to see what is installed.",
            )
        }
        connection.watchfaceNames.forEach { name ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                IconButton(onClick = { onDelete(name) }, enabled = enabled) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete $name")
                }
            }
        }
    }
}

@Composable
private fun FirmwareInfoCard() {
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Info, contentDescription = null)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Why do the icons stay on the watch?", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Built-in launcher icons are part of the watch's read-only firmware and cannot be deleted over " +
                        "Bluetooth. Disabling a feature here stops its background service and saves battery, but its " +
                        "icon stays in the watch menu.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

private val WatchFeatureCategory.icon: ImageVector
    get() = when (this) {
        WatchFeatureCategory.HEALTH -> Icons.Default.MonitorHeart
        WatchFeatureCategory.FITNESS -> Icons.AutoMirrored.Filled.DirectionsRun
        WatchFeatureCategory.ALERTS -> Icons.Default.Notifications
        WatchFeatureCategory.DISPLAY -> Icons.Default.Vibration
    }

/** Consequences that the label alone does not make clear. */
private val FeatureSwitch.hint: String?
    get() = when (this) {
        FeatureSwitch.MESSAGE_REMIND, FeatureSwitch.SOCIAL_REMIND ->
            "Needed for phone notifications, so Meridian turns it back on at every sync. " +
                "Mute apps in Notifications instead."
        FeatureSwitch.SCREEN_ALWAYS_ON -> "Keeps the active screen awake longer; uses noticeably more battery"
        FeatureSwitch.OFF_SCREEN_DISPLAY -> "Shows a dim Always-On clock when the watch screen sleeps"
        else -> null
    }
