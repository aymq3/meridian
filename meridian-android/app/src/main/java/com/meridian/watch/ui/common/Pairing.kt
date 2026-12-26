package com.meridian.watch.ui.common

import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Parcelable
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.io.IOException
import java.util.Locale
import java.util.regex.Pattern
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "Pairing"
private const val SCAN_DURATION_MS = 30_000L
private const val WATCH_NAME_REGEX = "(?i).*(KW333|ULTIMA ?PRO).*"

data class NearbyDevice(val address: String, val name: String?, val rssi: Int) {
    val isLikelyWatch: Boolean
        get() = name?.matches(Regex(WATCH_NAME_REGEX)) == true
}

private fun Context.bluetoothAdapter(): BluetoothAdapter? = getSystemService(BluetoothManager::class.java)?.adapter

/** Scans while collected. Fails with [IOException] if scanning is impossible. */
@SuppressLint("MissingPermission") // Callers check first; a permission revoked meanwhile is caught.
private fun scanNearby(context: Context): Flow<NearbyDevice> = callbackFlow {
    val scanner = context.bluetoothAdapter()?.bluetoothLeScanner
    if (scanner == null) {
        close(IOException("Bluetooth is off"))
        return@callbackFlow
    }
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            trySend(NearbyDevice(result.device.address, result.scanRecord?.deviceName, result.rssi))
        }

        override fun onScanFailed(errorCode: Int) {
            close(IOException("Scan failed (code $errorCode)"))
        }
    }
    try {
        // Unfiltered, because some watches put their name only in the scan response.
        scanner.startScan(
            null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback,
        )
    } catch (e: SecurityException) {
        close(IOException("Scanning is not permitted", e))
    } catch (e: IllegalStateException) {
        close(IOException("Bluetooth is off", e))
    }
    awaitClose {
        try {
            scanner.stopScan(callback)
        } catch (e: SecurityException) {
            Log.i(TAG, "Scan permission was revoked", e)
        } catch (e: IllegalStateException) {
            Log.i(TAG, "Bluetooth was turned off while scanning", e)
        }
    }
}

private fun companionManager(context: Context): CompanionDeviceManager? =
    if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) {
        context.getSystemService(CompanionDeviceManager::class.java)
    } else {
        null
    }

private fun CompanionDeviceManager.findWatch(onChooser: (IntentSender) -> Unit, onError: (String) -> Unit) {
    val filter = BluetoothLeDeviceFilter.Builder().setNamePattern(Pattern.compile(WATCH_NAME_REGEX)).build()
    val request = AssociationRequest.Builder().addDeviceFilter(filter).build()
    val callback = object : CompanionDeviceManager.Callback() {
        // Newer Android versions call onAssociationPending, which forwards to this method.
        @Deprecated("Deprecated in Java")
        override fun onDeviceFound(intentSender: IntentSender) = onChooser(intentSender)

        override fun onFailure(error: CharSequence?) = onError(error?.toString() ?: "No watch found")
    }
    try {
        associate(request, callback, null)
    } catch (e: RuntimeException) {
        Log.w(TAG, "System pairing is unavailable", e)
        onError("System pairing is unavailable")
    }
}

@SuppressLint("MissingPermission")
private fun associatedDevice(data: Intent): Pair<String, String?>? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val info = IntentCompat.getParcelableExtra(
            data, CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java,
        )
        // MacAddress prints in lower case, which BluetoothAdapter does not accept.
        val address = info?.deviceMacAddress?.toString()?.uppercase(Locale.ROOT)
        if (address != null) return address to info.displayName?.toString()
    }
    @Suppress("DEPRECATION")
    return when (val device = data.getParcelableExtra<Parcelable>(CompanionDeviceManager.EXTRA_DEVICE)) {
        is ScanResult -> device.device.address to device.scanRecord?.deviceName
        is BluetoothDevice -> device.address to null
        else -> null
    }
}

/** Lets Android wake the app when the associated watch comes into range. */
private fun CompanionDeviceManager.observePresence(address: String) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    try {
        @Suppress("DEPRECATION")
        startObservingDevicePresence(address)
    } catch (e: RuntimeException) {
        Log.w(TAG, "Presence is not observed", e)
    }
}

/**
 * Finds a watch by Android's companion pairing, by scanning, or by a typed address. Scanning starts by
 * itself, so a phone without companion support or a canceled system dialog still leaves a way to pair.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairWatchSheet(
    pairedAddress: String?,
    pairedName: String?,
    onConnect: (address: String, name: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var permitted by remember { mutableStateOf(context.hasBlePermissions()) }
    var bluetoothOn by remember { mutableStateOf(context.bluetoothAdapter()?.isEnabled == true) }
    var locationOn by remember { mutableStateOf(context.canScanWithLocationState()) }
    var attempt by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    var manualAddress by rememberSaveable { mutableStateOf("") }
    val nearby = remember { mutableStateMapOf<String, NearbyDevice>() }
    val companion = remember { companionManager(context) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permitted = context.hasBlePermissions()
        bluetoothOn = context.bluetoothAdapter()?.isEnabled == true
        locationOn = context.canScanWithLocationState()
    }
    val requestPermissions = rememberBlePermissionRequest { permitted = it }
    val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        bluetoothOn = context.bluetoothAdapter()?.isEnabled == true
    }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val device = result.data?.takeIf { result.resultCode == Activity.RESULT_OK }?.let(::associatedDevice)
        if (device == null) {
            notice = "System pairing was canceled. You can pick the watch from the list instead."
        } else {
            companion?.observePresence(device.first)
            onConnect(device.first, device.second)
        }
    }

    LaunchedEffect(permitted, bluetoothOn, locationOn, attempt) {
        if (!permitted || !bluetoothOn || !locationOn) return@LaunchedEffect
        scanning = true
        try {
            withTimeoutOrNull(SCAN_DURATION_MS) {
                scanNearby(context).collect { found ->
                    // Not every advertisement carries the name.
                    nearby[found.address] = found.copy(name = found.name ?: nearby[found.address]?.name)
                }
            }
        } catch (e: IOException) {
            notice = e.message
        } finally {
            scanning = false
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Connect your watch", style = MaterialTheme.typography.titleLarge)
            notice?.let { SupportingText(it) }

            if (!permitted) {
                Text(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        "Meridian needs the Nearby devices permission to find and connect to the watch."
                    } else {
                        "This Android version requires the location permission for Bluetooth scanning. " +
                            "Meridian does not read your location."
                    },
                )
                Button(onClick = requestPermissions, Modifier.fillMaxWidth()) { Text("Allow") }
            } else if (!bluetoothOn) {
                Text("Bluetooth is off.")
                Button(
                    onClick = { enableBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) },
                    Modifier.fillMaxWidth(),
                ) { Text("Turn on Bluetooth") }
            } else {
                if (pairedAddress != null) {
                    Button(onClick = { onConnect(pairedAddress, pairedName) }, Modifier.fillMaxWidth()) {
                        Text("Reconnect to ${pairedName ?: pairedAddress}")
                    }
                }
                if (companion != null) {
                    OutlinedButton(
                        onClick = {
                            notice = "Looking for your watch…"
                            companion.findWatch(
                                onChooser = {
                                    notice = null
                                    chooser.launch(IntentSenderRequest.Builder(it).build())
                                },
                                onError = { notice = "$it. You can pick the watch from the list instead." },
                            )
                        },
                        Modifier.fillMaxWidth(),
                    ) { Text("Pair with Android's watch setup") }
                }
                if (!locationOn) {
                    Text("Turn on location to scan. This Android version hides Bluetooth devices without it.")
                    OutlinedButton(
                        onClick = { context.openFirst(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) },
                        Modifier.fillMaxWidth(),
                    ) { Text("Open location settings") }
                } else {
                    NearbyDevices(
                        devices = nearby.values.filter { showAll || it.isLikelyWatch }
                            .sortedWith(compareByDescending<NearbyDevice> { it.isLikelyWatch }.thenByDescending { it.rssi }),
                        scanning = scanning,
                        showAll = showAll,
                        onToggleShowAll = { showAll = !showAll },
                        onRescan = { attempt++ },
                        onSelect = { onConnect(it.address, it.name) },
                    )
                }
            }

            HorizontalDivider()
            val address = manualAddress.trim().replace('-', ':').uppercase(Locale.ROOT)
            val isValid = BluetoothAdapter.checkBluetoothAddress(address)
            OutlinedTextField(
                value = manualAddress,
                onValueChange = { manualAddress = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Bluetooth address") },
                placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                singleLine = true,
                isError = manualAddress.isNotBlank() && !isValid,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
            OutlinedButton(
                onClick = { onConnect(address, null) },
                Modifier.fillMaxWidth(),
                enabled = isValid && permitted,
            ) { Text("Connect to this address") }
        }
    }
}

/** Before Android 12, scans return nothing while location is turned off. */
private fun Context.canScanWithLocationState(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ||
    getSystemService(LocationManager::class.java)?.let(LocationManagerCompat::isLocationEnabled) == true

@Composable
private fun NearbyDevices(
    devices: List<NearbyDevice>,
    scanning: Boolean,
    showAll: Boolean,
    onToggleShowAll: () -> Unit,
    onRescan: () -> Unit,
    onSelect: (NearbyDevice) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Nearby", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onToggleShowAll) { Text(if (showAll) "Only watches" else "Show all") }
        if (!scanning) TextButton(onClick = onRescan) { Text("Scan again") }
    }
    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (devices.isEmpty()) {
        SupportingText(
            if (scanning) {
                "Looking for KW333 and ULTIMA PRO watches…"
            } else {
                "No watch found. Wake it, keep it close, and disconnect it from other apps."
            },
        )
    }
    devices.forEach { device ->
        ListItem(
            headlineContent = { Text(device.name ?: "Unnamed device") },
            supportingContent = { Text(device.address) },
            leadingContent = { if (device.isLikelyWatch) Icon(Icons.Default.Watch, contentDescription = null) },
            trailingContent = { Text("${device.rssi} dBm") },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.clickable { onSelect(device) },
        )
    }
}
