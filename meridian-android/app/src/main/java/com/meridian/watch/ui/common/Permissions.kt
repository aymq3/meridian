package com.meridian.watch.ui.common

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Permissions for finding and connecting to the watch. Before Android 12, scanning needs location. */
val blePermissions: List<String>
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

fun Context.isGranted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

fun Context.hasBlePermissions(): Boolean = blePermissions.all(::isGranted)

fun Context.hasNotificationAccess(): Boolean =
    packageName in NotificationManagerCompat.getEnabledListenerPackages(this)

fun Context.isBatteryExempt(): Boolean =
    getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/** Starts the first of [intents] that this phone supports. Manufacturers leave out some settings screens. */
fun Context.openFirst(vararg intents: Intent) {
    for (intent in intents) {
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            continue
        }
    }
    Toast.makeText(this, "This phone has no such screen", Toast.LENGTH_SHORT).show()
}

fun Context.openAppDetails() = openFirst(appDetailsIntent())

fun Context.openNotificationAccessSettings() =
    openFirst(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), appDetailsIntent())

@SuppressLint("BatteryLife") // A companion app has to keep its Bluetooth connection alive.
fun Context.openBatteryOptimizationSettings() {
    val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    if (isBatteryExempt()) {
        openFirst(list, appDetailsIntent())
    } else {
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        openFirst(request, list, appDetailsIntent())
    }
}

private fun Context.appDetailsIntent() =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

/**
 * Returns a function that asks for the Bluetooth permissions, plus notifications on Android 13+ so that
 * the connection status can be shown. [onResult] reports the Bluetooth permissions only. If Android no
 * longer shows the dialog, the app's settings page opens instead.
 */
@Composable
fun rememberBlePermissionRequest(onResult: (granted: Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val granted = context.hasBlePermissions()
        val activity = context.findActivity()
        if (!granted && activity != null) {
            val canAskAgain = blePermissions.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
            if (!canAskAgain) context.openAppDetails()
        }
        currentOnResult(granted)
    }
    return {
        val wanted = blePermissions.toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) wanted += Manifest.permission.POST_NOTIFICATIONS
        launcher.launch(wanted.toTypedArray())
    }
}
