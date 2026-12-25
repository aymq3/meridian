package com.meridian.watch.ble

import android.companion.CompanionDeviceService
import android.os.Build
import androidx.annotation.RequiresApi

/** Android wakes this service when the associated watch comes into range. Never started below API 31. */
@RequiresApi(Build.VERSION_CODES.S)
class MeridianCompanionService : CompanionDeviceService() {

    // The replacement taking AssociationInfo needs API 33 and calls this method by default.
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onDeviceAppeared(address: String) = MeridianBleService.tryStart(this)

    // Abstract on API 31 and 32. The Bluetooth connection reports the loss by itself.
    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onDeviceDisappeared(address: String) = Unit
}
