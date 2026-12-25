package com.meridian.watch

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.meridian.watch.ble.MeridianBleService
import com.meridian.watch.ui.common.hasBlePermissions
import com.meridian.watch.ui.device.CameraShutterScreen
import com.meridian.watch.ui.device.DataManagementScreen
import com.meridian.watch.ui.device.DeviceScreen
import com.meridian.watch.ui.device.WatchAlbumScreen
import com.meridian.watch.ui.device.WatchAppsScreen
import com.meridian.watch.ui.device.WatchSettingsScreen
import com.meridian.watch.ui.device.WatchUtilitiesScreen
import com.meridian.watch.ui.device.WorkoutsScreen
import com.meridian.watch.ui.notifications.NotificationsScreen
import com.meridian.watch.ui.theme.MeridianTheme
import com.meridian.watch.ui.today.TodayScreen
import com.meridian.watch.ui.watchface.WatchfaceStudioScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val ROUTE_CAMERA = "camera"
private const val ROUTE_WATCHFACES = "watchfaces"
private const val ROUTE_WATCH_APPS = "watch_apps"
private const val ROUTE_WATCH_SETTINGS = "watch_settings"
private const val ROUTE_WATCH_UTILITIES = "watch_utilities"
private const val ROUTE_WATCH_ALBUM = "watch_album"
private const val ROUTE_WORKOUTS = "workouts"
private const val ROUTE_DATA_MANAGEMENT = "data_management"

private enum class TopLevel(val route: String, val label: String, val icon: ImageVector) {
    TODAY("today", "Today", Icons.Default.Today),
    NOTIFICATIONS("notifications", "Notifications", Icons.Default.Notifications),
    DEVICE("device", "Device", Icons.Default.Watch),
}

class MainActivity : ComponentActivity() {
    private var showHealthRationale by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION") // Android 10 reports the keyboard height only in this mode.
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (savedInstanceState == null) {
            handleIntent(intent)
            resumeWatchConnection()
        }
        setContent {
            MeridianTheme {
                MeridianNavigation()
                if (showHealthRationale) HealthRationaleDialog(onDismiss = { showHealthRationale = false })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Health Connect opens the app this way when the user asks how health data is used. */
    private fun handleIntent(intent: Intent) {
        if (intent.action == ACTION_SHOW_HEALTH_RATIONALE || intent.action == Intent.ACTION_VIEW_PERMISSION_USAGE) {
            showHealthRationale = true
        }
    }

    private fun resumeWatchConnection() {
        lifecycleScope.launch {
            val address = (application as MeridianApp).preferences.settings.first().pairedDeviceAddress
            if (address != null && hasBlePermissions()) MeridianBleService.tryStart(this@MainActivity)
        }
    }

    private companion object {
        const val ACTION_SHOW_HEALTH_RATIONALE = "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE"
    }
}

@Composable
private fun MeridianNavigation() {
    val navController = rememberNavController()
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route
    Scaffold(
        // Each screen has its own app bar and handles the remaining insets.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (TopLevel.entries.any { it.route == currentRoute }) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    TopLevel.entries.forEach { destination ->
                        NavigationBarItem(
                            selected = destination.route == currentRoute,
                            onClick = { navController.navigateToTopLevel(destination) },
                            icon = { Icon(destination.icon, contentDescription = null) },
                            label = { Text(destination.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        fun open(route: String) = navController.navigate(route) { launchSingleTop = true }
        NavHost(
            navController,
            startDestination = TopLevel.TODAY.route,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding).imePadding(),
        ) {
            composable(TopLevel.TODAY.route) { TodayScreen(onOpenWatchfaces = { open(ROUTE_WATCHFACES) }) }
            composable(TopLevel.NOTIFICATIONS.route) { NotificationsScreen() }
            composable(TopLevel.DEVICE.route) {
                DeviceScreen(
                    onOpenCamera = { open(ROUTE_CAMERA) },
                    onOpenWatchfaces = { open(ROUTE_WATCHFACES) },
                    onOpenWatchApps = { open(ROUTE_WATCH_APPS) },
                    onOpenWatchSettings = { open(ROUTE_WATCH_SETTINGS) },
                    onOpenWatchUtilities = { open(ROUTE_WATCH_UTILITIES) },
                    onOpenWatchAlbum = { open(ROUTE_WATCH_ALBUM) },
                    onOpenWorkouts = { open(ROUTE_WORKOUTS) },
                    onOpenDataManagement = { open(ROUTE_DATA_MANAGEMENT) },
                )
            }
            composable(ROUTE_CAMERA) { CameraShutterScreen(onBack = navController::navigateUp) }
            composable(ROUTE_WATCH_APPS) { WatchAppsScreen(onBack = navController::navigateUp) }
            composable(ROUTE_WATCHFACES) { WatchfaceStudioScreen(onBack = navController::navigateUp) }
            composable(ROUTE_WATCH_SETTINGS) {
                WatchSettingsScreen(
                    onBack = navController::navigateUp,
                    viewModel = deviceTabViewModel(navController, it),
                )
            }
            composable(ROUTE_WATCH_UTILITIES) {
                WatchUtilitiesScreen(
                    onBack = navController::navigateUp,
                    viewModel = deviceTabViewModel(navController, it),
                )
            }
            composable(ROUTE_WATCH_ALBUM) { WatchAlbumScreen(onBack = navController::navigateUp) }
            composable(ROUTE_WORKOUTS) {
                WorkoutsScreen(
                    onBack = navController::navigateUp,
                    viewModel = deviceTabViewModel(navController, it),
                )
            }
            composable(ROUTE_DATA_MANAGEMENT) {
                DataManagementScreen(
                    onBack = navController::navigateUp,
                    viewModel = deviceTabViewModel(navController, it),
                )
            }
        }
    }
}

/**
 * The Device tab's own instance, for screens opened from that tab. A sync, export or workout that is running
 * then continues when the user leaves the screen.
 */
@Composable
private inline fun <reified T : ViewModel> deviceTabViewModel(
    navController: NavHostController,
    entry: NavBackStackEntry,
): T = viewModel(remember(entry) { navController.getBackStackEntry(TopLevel.DEVICE.route) })

private fun NavHostController.navigateToTopLevel(destination: TopLevel) = navigate(destination.route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
private fun HealthRationaleDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("How Meridian uses health data") },
        text = {
            Text(
                "Meridian writes the steps, heart rate, sleep and SpO2 readings from your watch to Health Connect " +
                    "when you tap Sync to Health Connect. It does not read health data from other apps, and your " +
                    "readings are never uploaded.",
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}
