package com.meridian.watch.ui.device

import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.WatchEvent
import com.meridian.watch.ui.theme.MeridianTheme
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Rings until the user stops it here or ends the search on the watch. */
class FindPhoneActivity : ComponentActivity() {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        startAlert()
        lifecycleScope.launch {
            MeridianBleController.watchEvents.filterIsInstance<WatchEvent.FindPhoneStop>().first()
            finishAndRemoveAlert()
        }
        setContent {
            MeridianTheme {
                BackHandler(onBack = ::stopRinging)
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = null, Modifier.size(96.dp))
                        Text(
                            "Your watch is looking for this phone",
                            style = MaterialTheme.typography.headlineMedium,
                            textAlign = TextAlign.Center,
                        )
                        Button(onClick = ::stopRinging, Modifier.fillMaxWidth().height(96.dp)) {
                            Text("Stop Ringing", style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        stopAlert()
        super.onDestroy()
    }

    private fun startAlert() {
        // The alarm stream is audible when the ringer is silent, which is when phones get lost.
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ringtone = uri?.let { RingtoneManager.getRingtone(this, it) }?.apply {
            audioAttributes = attributes
            isLooping = true
            play()
        }
        vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(Vibrator::class.java)
        }
        @Suppress("DEPRECATION") // The replacement needs API 33.
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 400), 0), attributes)
    }

    private fun stopAlert() {
        ringtone?.stop()
        ringtone = null
        vibrator?.cancel()
        vibrator = null
    }

    private fun stopRinging() {
        // Outlives this activity, which finishes right away.
        (application as MeridianApp).applicationScope.launch { MeridianBleController.acknowledgePhoneFound() }
        finishAndRemoveAlert()
    }

    private fun finishAndRemoveAlert() {
        stopAlert()
        getSystemService(NotificationManager::class.java).cancel(FIND_PHONE_NOTIFICATION_ID)
        finish()
    }

    private companion object {
        /** Same value as ID_FIND_PHONE in MeridianBleService, which posts the notification. */
        const val FIND_PHONE_NOTIFICATION_ID = 3
    }
}
