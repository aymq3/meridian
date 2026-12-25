package com.meridian.watch.ble

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.meridian.watch.data.prefs.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Resumes the watch connection after a reboot or when Bluetooth is turned on, if a watch is paired. */
class BootAndBluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val shouldStart = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> true
            BluetoothAdapter.ACTION_STATE_CHANGED ->
                intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR) == BluetoothAdapter.STATE_ON
            else -> false
        }
        if (!shouldStart) return
        val appContext = context.applicationContext
        val result = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (UserPreferences(appContext).settings.first().pairedDeviceAddress != null) {
                    MeridianBleService.tryStart(appContext)
                }
            } finally {
                result.finish()
            }
        }
    }
}
