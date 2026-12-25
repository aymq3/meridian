package com.meridian.watch.notifications

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.meridian.watch.ble.MediaAction
import com.meridian.watch.ble.MusicPlayback
import com.meridian.watch.ble.WatchEvent
import com.meridian.watch.ble.WatchMusicInfo

/**
 * Follows the phone's most relevant media session and forwards playback commands to it. Needs
 * notification access. All methods must be called on the main thread, where callbacks also arrive.
 */
internal class MediaSessionTracker(context: Context, listener: ComponentName, private val onChanged: () -> Unit) {
    private val sessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = listener
    private val handler = Handler(Looper.getMainLooper())
    private var controllers: List<MediaController> = emptyList()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { update(it.orEmpty()) }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = onChanged()
        override fun onMetadataChanged(metadata: MediaMetadata?) = onChanged()
        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) = onChanged()
        override fun onSessionDestroyed() = onChanged()
    }

    fun start() {
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
            update(sessionManager.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            Log.w(TAG, "No access to media sessions", e)
        }
    }

    fun stop() {
        sessionManager.removeOnActiveSessionsChangedListener(sessionsListener)
        controllers.forEach { it.unregisterCallback(callback) }
        controllers = emptyList()
    }

    fun currentInfo(): WatchMusicInfo {
        val controller = current() ?: return WatchMusicInfo(MusicPlayback.NONE)
        val metadata = controller.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val volume = controller.playbackInfo
        return WatchMusicInfo(
            playback = if (controller.isPlaying()) MusicPlayback.PLAYING else MusicPlayback.PAUSED,
            name = listOfNotNull(title, artist).filter { it.isNotBlank() }.joinToString(" - ").ifEmpty { null },
            volumePercent = if (volume.maxVolume > 0) volume.currentVolume * 100 / volume.maxVolume else 0,
            durationSeconds = (metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0) / 1000,
            positionSeconds = controller.playbackState?.currentPositionMs()?.div(1000) ?: 0,
        )
    }

    fun handle(event: WatchEvent.MediaControl) {
        if (event.action == MediaAction.OPENED) return onChanged()
        val controller = current() ?: return
        val controls = controller.transportControls
        when (event.action) {
            MediaAction.PLAY -> controls.play()
            MediaAction.PAUSE -> controls.pause()
            MediaAction.PREVIOUS -> controls.skipToPrevious()
            MediaAction.NEXT -> controls.skipToNext()
            MediaAction.VOLUME_UP -> controller.adjustVolume(AudioManager.ADJUST_RAISE, 0)
            MediaAction.VOLUME_DOWN -> controller.adjustVolume(AudioManager.ADJUST_LOWER, 0)
            MediaAction.SET_VOLUME -> {
                val percent = event.volume?.coerceIn(0, 100) ?: return
                controller.setVolumeTo(percent * controller.playbackInfo.maxVolume / 100, 0)
            }
            MediaAction.OPENED -> Unit
        }
    }

    private fun update(sessions: List<MediaController>) {
        controllers.forEach { it.unregisterCallback(callback) }
        controllers = sessions
        controllers.forEach { it.registerCallback(callback, handler) }
        onChanged()
    }

    /** Android lists sessions by priority; one that is playing still beats a paused one above it. */
    private fun current(): MediaController? =
        controllers.firstOrNull { it.isPlaying() } ?: controllers.firstOrNull { it.metadata != null }

    private fun MediaController.isPlaying() = playbackState?.state == PlaybackState.STATE_PLAYING

    private fun PlaybackState.currentPositionMs(): Long {
        val sinceUpdate = if (state == PlaybackState.STATE_PLAYING) {
            ((SystemClock.elapsedRealtime() - lastPositionUpdateTime) * playbackSpeed).toLong()
        } else {
            0L
        }
        return (position + sinceUpdate).coerceAtLeast(0)
    }

    private companion object {
        const val TAG = "MediaSessionTracker"
    }
}
