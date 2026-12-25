package com.meridian.watch.ui.device

import android.annotation.SuppressLint
import android.app.Application
import android.database.SQLException
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationListenerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.ble.WorkoutTypes
import com.meridian.watch.data.db.WorkoutSession
import com.meridian.watch.data.export.GpxExporter
import com.meridian.watch.data.export.GpxPoint
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sports of the tracker. [type] is stored and [watchType] is sent to the watch, whose start command has
 * no room for codes above 255 such as Freestyle.
 */
enum class TrackedSport(val label: String, val type: Int, val isOutdoor: Boolean, val watchType: Int = type) {
    OUTDOOR_RUN("Outdoor Run", WorkoutTypes.OUTDOOR_RUNNING, isOutdoor = true),
    WALK("Walk", WorkoutTypes.OUTDOOR_WALKING, isOutdoor = true),
    CYCLING("Cycling", WorkoutTypes.OUTDOOR_CYCLING, isOutdoor = true),
    HIKING("Hiking", 23, isOutdoor = true),
    INDOOR_RUN("Indoor Run", 14, isOutdoor = false),
    FREESTYLE("Freestyle", 256, isOutdoor = false, watchType = 22),
}

/** What the screen shows of the running workout. Paces are in seconds per kilometer. */
data class ActiveWorkout(
    val sport: TrackedSport,
    val usesGps: Boolean,
    val isPaused: Boolean,
    val isOnWatch: Boolean,
    val elapsedSec: Long,
    val distanceMeters: Double,
    val currentPace: Double?,
    val averagePace: Double?,
    val route: List<List<GpxPoint>>,
)

data class WorkoutEntry(val session: WorkoutSession, val hasGpx: Boolean)

/** Tracks workouts with the phone's GPS and keeps the workout history. */
class WorkoutsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MeridianApp
    private val workoutDao = app.database.workoutDao()
    private val locationManager = app.getSystemService(LocationManager::class.java)
    private val gpxFolder = File(app.filesDir, "gpx")

    val connection: StateFlow<WatchConnectionState> = MeridianBleController.connectionState

    private val _active = MutableStateFlow<ActiveWorkout?>(null)
    val active: StateFlow<ActiveWorkout?> = _active.asStateFlow()
    val isActive: StateFlow<Boolean> =
        _active.map { it != null }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Changes when a route file was written, which the database does not notice. */
    private val gpxVersion = MutableStateFlow(0)

    /** Newest first, or null until loaded. */
    val history: StateFlow<List<WorkoutEntry>?> = combine(workoutDao.observeAll(), gpxVersion) { sessions, _ ->
        sessions.map { WorkoutEntry(it, gpxFile(it.startMs).exists()) }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private var recording: Recording? = null
    private var tickJob: Job? = null

    /** The latest command to the watch. Each one waits for the one before. */
    private var watchJob: Job? = null

    /** Used on the main thread, except for [isOnWatch]. */
    private class Recording(val sport: TrackedSport, val usesGps: Boolean) {
        val startMs = System.currentTimeMillis()
        val route = RouteRecorder()

        @Volatile
        var isOnWatch = false
        private var earlierMs = 0L

        /** Not the clock time, which may be adjusted during the workout. Null while paused. */
        var runningSinceMs: Long? = null
            private set

        fun run() {
            runningSinceMs = SystemClock.elapsedRealtime()
            route.startSegment()
        }

        fun pause() {
            earlierMs = elapsedMs()
            runningSinceMs = null
        }

        fun elapsedMs(): Long = earlierMs + (runningSinceMs?.let { SystemClock.elapsedRealtime() - it } ?: 0L)
    }

    // region Tracking

    /** With [usesGps], the caller must have the permission for precise location. */
    fun start(sport: TrackedSport, usesGps: Boolean) {
        if (recording != null) return
        val new = Recording(sport, usesGps)
        recording = new
        if (connection.value.isConnected) {
            sendToWatch {
                MeridianBleController.startWorkout(sport.watchType)
                    .onSuccess { new.isOnWatch = true }
                    .onFailure { showMessage("Recording on the phone only: ${it.message}") }
            }
        }
        run(new)
    }

    fun pause() {
        val current = recording ?: return
        if (current.runningSinceMs == null) return
        current.pause()
        tickJob?.cancel()
        locationManager.removeUpdates(locationListener)
        publish()
        sendToWatch {
            if (current.isOnWatch) {
                MeridianBleController.pauseWorkout().onFailure { showMessage("The watch did not pause: ${it.message}") }
            }
        }
    }

    fun resume() {
        val current = recording ?: return
        if (current.runningSinceMs != null) return
        sendToWatch {
            if (current.isOnWatch) {
                MeridianBleController.resumeWorkout()
                    .onFailure { showMessage("The watch did not resume: ${it.message}") }
            }
        }
        run(current)
    }

    private fun run(current: Recording) {
        current.run()
        if (current.usesGps) requestLocation()
        tickJob = viewModelScope.launch {
            while (true) {
                publish()
                // Wakes up just after the next full second.
                delay(1_000 - current.elapsedMs() % 1_000)
            }
        }
    }

    /** Ends and stores the workout, even if the app closes this screen right afterwards. */
    fun finish() {
        val done = recording ?: return
        done.pause()
        recording = null
        tickJob?.cancel()
        locationManager.removeUpdates(locationListener)
        _active.value = null
        val session = WorkoutSession(
            startMs = done.startMs,
            durationSec = TimeUnit.MILLISECONDS.toSeconds(done.elapsedMs()).toInt().coerceAtLeast(1),
            sportType = done.sport.type,
            sportName = WorkoutTypes.name(done.sport.type),
            distanceMeters = done.route.distanceMeters,
        )
        val route = done.route.segments
        // Does not wait for the watch, which may take long to answer.
        val saving = app.applicationScope.async { saved(session, route) }
        sendToWatch {
            if (!done.isOnWatch) return@sendToWatch
            MeridianBleController.stopWorkout()
                .onSuccess { saving.await()?.let { mergeWatchRecord(it) } }
                .onFailure { showMessage("Stop the workout on the watch too: ${it.message}") }
        }
    }

    /** The view model outlives the screen but not the app's window, so nothing must be lost here. */
    override fun onCleared() = finish()

    /** Runs in the application's scope, because a workout must also end on the watch if the app closes. */
    private fun sendToWatch(block: suspend () -> Unit) {
        val previous = watchJob
        watchJob = app.applicationScope.launch {
            previous?.join()
            block()
        }
    }

    private fun publish() {
        val current = recording ?: return
        val elapsedSec = current.elapsedMs() / 1000
        val isPaused = current.runningSinceMs == null
        _active.value = ActiveWorkout(
            sport = current.sport,
            usesGps = current.usesGps,
            isPaused = isPaused,
            isOnWatch = current.isOnWatch,
            elapsedSec = elapsedSec,
            distanceMeters = current.route.distanceMeters,
            currentPace = if (isPaused) null else current.route.currentPaceSecPerKm(System.currentTimeMillis()),
            averagePace = RouteRecorder.paceSecPerKm(current.route.distanceMeters, elapsedSec.toDouble()),
            route = current.route.segments,
        )
    }

    // The interface of the compat library has all methods that Android 10 calls.
    private val locationListener = object : LocationListenerCompat {
        override fun onLocationChanged(location: Location) = onLocation(location)
    }

    @SuppressLint("MissingPermission") // The screen asks for it before it calls start.
    private fun requestLocation() {
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { it in locationManager.allProviders }
        try {
            providers.forEach {
                locationManager.requestLocationUpdates(it, 1_000L, 0f, locationListener, Looper.getMainLooper())
            }
        } catch (_: SecurityException) {
            showMessage("Location is not allowed, so no route is recorded")
            return
        }
        if (providers.none(locationManager::isProviderEnabled)) {
            showMessage("Turn on the phone's location to record your route")
        }
    }

    private fun onLocation(location: Location) {
        val current = recording ?: return
        val runningSinceMs = current.runningSinceMs ?: return
        val fixMs = TimeUnit.NANOSECONDS.toMillis(location.elapsedRealtimeNanos)
        // Android may deliver an older fix first, for example from before a pause.
        if (fixMs < runningSinceMs || !location.hasAccuracy()) return
        val isGps = location.provider == LocationManager.GPS_PROVIDER
        val point = GpxPoint(
            latitude = location.latitude,
            longitude = location.longitude,
            // The providers use different clocks, so this takes the phone's.
            timeMs = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - fixMs),
            elevationMeters = if (isGps && location.hasAltitude()) location.altitude else null,
        )
        if (current.route.add(point, location.accuracy, isGps)) publish()
    }

    // endregion
    // region Storage

    private fun gpxFile(startMs: Long) = File(gpxFolder, "workout_$startMs.gpx")

    /** Returns the stored workout with its ID, or null if storing failed. */
    private suspend fun saved(session: WorkoutSession, route: List<List<GpxPoint>>): WorkoutSession? {
        val stored = try {
            session.copy(id = workoutDao.insert(session))
        } catch (e: SQLException) {
            showMessage("The workout could not be saved: ${e.message}")
            return null
        }
        if (route.all { it.isEmpty() }) {
            showMessage("Workout saved")
            return stored
        }
        try {
            withContext(Dispatchers.IO) {
                val start = Instant.ofEpochMilli(session.startMs).atZone(ZoneId.systemDefault())
                val name = "${session.sportName} ${GPX_NAME_TIME.format(start)}"
                gpxFolder.mkdirs()
                gpxFile(session.startMs).writeText(GpxExporter.toGpx(name, session.sportName, route))
            }
            showMessage("Workout and GPS route saved")
        } catch (e: IOException) {
            showMessage("Workout saved, but not its route: ${e.message}")
        }
        gpxVersion.update { it + 1 }
        return stored
    }

    /**
     * The watch recorded the same workout. This adds its heart rate, steps and calories to [session] and
     * takes over its start time, by which every later sync recognizes the workout instead of adding it again.
     */
    private suspend fun mergeWatchRecord(session: WorkoutSession) {
        repeat(MERGE_ATTEMPTS) { attempt ->
            // The watch may need a moment to store the workout.
            if (attempt > 0) delay(MERGE_RETRY_MS)
            MeridianBleController.syncWorkouts()
            val record = workoutDao.getRange(session.startMs - MERGE_BEFORE_MS, session.startMs + MERGE_AFTER_MS)
                .filter { it.id != session.id && !it.isCustom && it.startMs + it.durationSec * 1000L > session.startMs }
                .minByOrNull { abs(it.startMs - session.startMs) }
            if (record != null) {
                val gpx = gpxFile(session.startMs)
                val isMoved = withContext(Dispatchers.IO) { !gpx.exists() || gpx.renameTo(gpxFile(record.startMs)) }
                if (!isMoved) return
                try {
                    app.database.withTransaction {
                        workoutDao.delete(record)
                        workoutDao.upsert(session.mergedWith(record))
                    }
                } catch (e: SQLException) {
                    withContext(Dispatchers.IO) { gpxFile(record.startMs).renameTo(gpx) }
                    showMessage("The watch's data could not be added: ${e.message}")
                }
                gpxVersion.update { it + 1 }
                return
            }
        }
    }

    private fun WorkoutSession.mergedWith(record: WorkoutSession) = copy(
        startMs = record.startMs,
        steps = record.steps,
        caloriesKcal = record.caloriesKcal,
        distanceMeters = if (distanceMeters > 0) distanceMeters else record.distanceMeters,
        avgHr = record.avgHr,
        maxHr = record.maxHr,
    )

    /** Stores a workout that ended just now. */
    fun logCustom(type: Int, durationMin: Int, distanceKm: Double, caloriesKcal: Double, notes: String) {
        val session = WorkoutSession(
            startMs = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(durationMin.toLong()),
            durationSec = durationMin * 60,
            sportType = type,
            sportName = WorkoutTypes.name(type),
            caloriesKcal = caloriesKcal,
            distanceMeters = distanceKm * 1000,
            notes = notes.trim(),
            isCustom = true,
        )
        app.applicationScope.launch { saved(session, emptyList()) }
    }

    fun sync() {
        if (!_isSyncing.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val message = MeridianBleController.syncWorkouts().fold(
                    { if (it == 0) "No new workouts on the watch" else "New workouts from the watch: $it" },
                    { it.message ?: "The watch did not respond" },
                )
                showMessage(message)
            } finally {
                _isSyncing.value = false
            }
        }
    }

    /** Takes the ID, because merging with the watch's record may change the start time in the meantime. */
    fun exportGpx(workoutId: Long, target: Uri) {
        viewModelScope.launch {
            try {
                val session = workoutDao.observeAll().first().firstOrNull { it.id == workoutId }
                    ?: throw IOException("The workout no longer exists")
                withContext(Dispatchers.IO) {
                    val gpx = gpxFile(session.startMs).readBytes()
                    val stream = app.contentResolver.openOutputStream(target, "wt")
                        ?: throw IOException("The file could not be opened")
                    stream.use { it.write(gpx) }
                }
                showMessage("GPX exported")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Storage providers are other apps and may throw anything.
                showMessage("Export failed: ${e.message}")
            }
        }
    }

    // endregion

    fun showMessage(text: String) {
        messageChannel.trySend(text)
    }

    private companion object {
        val GPX_NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        const val MERGE_ATTEMPTS = 3
        const val MERGE_RETRY_MS = 3_000L
        const val MERGE_BEFORE_MS = 30_000L
        const val MERGE_AFTER_MS = 60_000L
    }
}
