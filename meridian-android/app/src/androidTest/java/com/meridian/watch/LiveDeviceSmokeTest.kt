package com.meridian.watch

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meridian.watch.ble.ConnectionStatus
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.data.db.BatterySample
import com.meridian.watch.data.db.MeridianDatabase
import com.meridian.watch.data.export.DataExporter
import com.meridian.watch.data.export.ExportData
import com.meridian.watch.data.health.HealthConnectManager
import com.meridian.watch.data.prefs.UserPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveDeviceSmokeTest {

    @Test
    fun roomDatabaseAndExporterWorkOnDevice() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val db = MeridianDatabase.getInstance(ctx)
        val now = System.currentTimeMillis()
        db.batteryDao().insert(BatterySample(timestampMs = now, levelPercent = 88, isCharging = false))
        val samples = db.batteryDao().observeAll().first()
        assertTrue("Expected at least 1 battery sample in Room", samples.any { it.timestampMs == now && it.levelPercent == 88 })

        val json = DataExporter.toJson(ExportData(battery = samples)).toString()
        assertTrue("Expected battery sample in JSON export", json.contains("88"))
    }

    @Test
    fun healthConnectAvailabilityDoesNotCrashOnApi30() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val hc = HealthConnectManager(ctx)
        val status = hc.availability()
        Log.i("MeridianSmokeTest", "HealthConnect availability on device: $status")
        assertNotNull(status)
    }

    @Test
    fun liveReadOnlyBleConnectAndReadWatchInfo() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        MeridianBleController.initialize(ctx)

        val mac = InstrumentationRegistry.getArguments().getString("watchMac")
            ?: "00:00:00:00:00:00"
        val connectResult = MeridianBleController.connectToDevice(mac, "ULTIMA PRO")
        assertTrue("connectToDevice failed: ${connectResult.exceptionOrNull()}", connectResult.isSuccess)

        // Wait up to 25 seconds for GATT connection + initial read-only sync (battery, firmware, watchfaces)
        val connectedState = withTimeoutOrNull(25_000L) {
            MeridianBleController.connectionState.first {
                it.status == ConnectionStatus.CONNECTED &&
                    it.batteryPercent != null &&
                    !it.firmwareVersion.isNullOrBlank()
            }
        }

        val current = MeridianBleController.connectionState.value
        Log.i(
            "MeridianSmokeTest",
            "LIVE BLE RESULT: status=${current.status}, battery=${current.batteryPercent}%, " +
                "charging=${current.isCharging}, fw=${current.firmwareVersion}, " +
                "watchfaces=${current.watchfaceNames}, switches=${current.debloatSwitches.size}, " +
                "lastError=${current.lastError}"
        )

        try {
            assertNotNull(
                "Watch did not complete initial read-only sync within 25s. Current state: $current",
                connectedState
            )
            assertEquals(ConnectionStatus.CONNECTED, connectedState!!.status)
            assertTrue("Expected battery 0..100, got ${connectedState.batteryPercent}", connectedState.batteryPercent in 0..100)
            assertTrue("Expected non-blank firmware version", !connectedState.firmwareVersion.isNullOrBlank())
        } finally {
            // Keep pairing saved, cleanly disconnect after smoke test
            MeridianBleController.disconnect()
            // Verify UserPreferences persisted the pairing
            val prefs = UserPreferences(ctx).settings.first()
            assertEquals(mac, prefs.pairedDeviceAddress)
        }
    }
}
