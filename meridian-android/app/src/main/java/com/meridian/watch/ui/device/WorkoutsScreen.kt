package com.meridian.watch.ui.device

import android.Manifest
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.WorkoutTypes
import com.meridian.watch.data.db.WorkoutSession
import com.meridian.watch.data.export.GpxPoint
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.MetricValue
import com.meridian.watch.ui.common.Pill
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SectionHeader
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.SwitchRow
import com.meridian.watch.ui.common.findActivity
import com.meridian.watch.ui.common.isGranted
import com.meridian.watch.ui.common.openAppDetails
import com.meridian.watch.ui.theme.meridianColors
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Choices for logging a workout, as codes of [WorkoutTypes]. */
private val LOGGED_TYPES = listOf(2, 1, 5, 23, 14, 10, 17, 16, 109, 15, 4, 256)
private val DURATION_RANGE_MIN = 1..1440
private const val MAX_DISTANCE_KM = 1_000.0
private const val MAX_CALORIES_KCAL = 20_000.0

/** Tracking with the phone's GPS, manual entries and the history of workouts. */
@Composable
fun WorkoutsScreen(onBack: () -> Unit, viewModel: WorkoutsViewModel = viewModel()) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val active by viewModel.active.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var isLogging by rememberSaveable { mutableStateOf(false) }
    var exportedId by rememberSaveable { mutableStateOf<Long?>(null) }
    val exportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { target ->
            val id = exportedId
            if (target != null && id != null) viewModel.exportGpx(id, target)
            exportedId = null
        }

    MessageEffect(viewModel.messages, snackbar)

    DeviceSubScreen("Workouts", snackbar, onBack) {
        item("tracker") {
            val workout = active
            if (workout == null) {
                StartCard(connection.isConnected, onStart = viewModel::start, onMessage = viewModel::showMessage)
            } else {
                ActiveCard(workout, viewModel::pause, viewModel::resume, viewModel::finish)
            }
        }
        item("log") {
            OutlinedButton(onClick = { isLogging = true }, Modifier.fillMaxWidth()) { Text("Log custom workout") }
        }
        item("history-header") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionHeader("Workout history", Modifier.weight(1f))
                TextButton(onClick = viewModel::sync, enabled = connection.isConnected && !isSyncing) {
                    Text(if (isSyncing) "Syncing…" else "Sync from watch")
                }
            }
        }
        val entries = history ?: return@DeviceSubScreen
        if (entries.isEmpty()) {
            item("empty") { SupportingText("No workouts yet. Start one above, or sync those on your watch.") }
        }
        items(entries, key = { it.session.id }) { entry ->
            WorkoutCard(entry) {
                exportedId = entry.session.id
                exportLauncher.launch("workout_${entry.session.startMs}.gpx")
            }
        }
    }

    if (isLogging) {
        LogDialog(
            onSave = { type, minutes, km, kcal, notes ->
                isLogging = false
                viewModel.logCustom(type, minutes, km, kcal, notes)
            },
            onDismiss = { isLogging = false },
        )
    }
}

// region Tracker

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StartCard(
    isConnected: Boolean,
    onStart: (sport: TrackedSport, usesGps: Boolean) -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    var sport by rememberSaveable { mutableStateOf(TrackedSport.OUTDOOR_RUN) }
    var wantsGps by rememberSaveable { mutableStateOf(true) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.isGranted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            onStart(sport, true)
        } else {
            onMessage("The route needs precise location. Allow it, or turn off \"Use phone GPS\".")
            val activity = context.findActivity()
            // Android no longer shows its dialog, so only the settings page can help.
            if (activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(
                    activity, Manifest.permission.ACCESS_FINE_LOCATION,
                )
            ) {
                context.openAppDetails()
            }
        }
    }
    SectionCard("Start a workout", Icons.AutoMirrored.Filled.DirectionsRun) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TrackedSport.entries.forEach {
                FilterChip(selected = sport == it, onClick = { sport = it }, label = { Text(it.label) })
            }
        }
        if (sport.isOutdoor) {
            SwitchRow(
                "Use phone GPS", wantsGps, { wantsGps = it },
                supporting = "Records your route, distance and pace. Keep Meridian open, because Android stops " +
                    "its GPS in the background.",
            )
        }
        Button(
            onClick = {
                val usesGps = sport.isOutdoor && wantsGps
                if (!usesGps || context.isGranted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    onStart(sport, usesGps)
                } else {
                    // Android 12 and later ignore a request for precise location alone.
                    permissionLauncher.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                    )
                }
            },
            Modifier.fillMaxWidth(),
        ) { Text("Start") }
        SupportingText(
            if (isConnected) "The workout also starts on your watch."
            else "The watch is not connected, so only the phone records.",
        )
    }
}

@Composable
private fun ActiveCard(workout: ActiveWorkout, onPause: () -> Unit, onResume: () -> Unit, onFinish: () -> Unit) {
    if (workout.usesGps && !workout.isPaused) {
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }
    val colors = MaterialTheme.meridianColors
    SectionCard(
        workout.sport.label,
        Icons.AutoMirrored.Filled.DirectionsRun,
        trailing = {
            if (workout.isOnWatch) Pill("On watch", MaterialTheme.colorScheme.primary)
            Pill(if (workout.isPaused) "Paused" else "Live", if (workout.isPaused) colors.warning else colors.good)
        },
    ) {
        MetricValue(DateUtils.formatElapsedTime(workout.elapsedSec), style = MaterialTheme.typography.displayMedium)
        if (workout.usesGps) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Metric("Distance", formatKm(workout.distanceMeters), "km", Modifier.weight(1f))
                Metric("Pace", formatPace(workout.currentPace), "/km", Modifier.weight(1f))
                Metric("Average", formatPace(workout.averagePace), "/km", Modifier.weight(1f))
            }
            RoutePreview(workout.route)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = if (workout.isPaused) onResume else onPause, Modifier.weight(1f)) {
                Text(if (workout.isPaused) "Resume" else "Pause")
            }
            Button(onClick = onFinish, Modifier.weight(1f)) { Text("Finish") }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, unit: String, modifier: Modifier = Modifier) = Column(modifier) {
    SupportingText(label)
    MetricValue(value, unit, MaterialTheme.typography.titleLarge)
}

/** The route with north at the top, scaled to fit. Pauses leave gaps. */
@Composable
private fun RoutePreview(route: List<List<GpxPoint>>) {
    val lineColor = MaterialTheme.colorScheme.primary
    val startColor = MaterialTheme.meridianColors.good
    val points = route.flatten()
    Box(
        Modifier
            .fillMaxWidth()
            .height(180.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (points.isEmpty()) {
            SupportingText("Waiting for an accurate position…")
            return@Box
        }
        Canvas(Modifier.fillMaxSize().padding(20.dp).semantics { contentDescription = "Route so far" }) {
            val minLat = points.minOf { it.latitude }
            val maxLat = points.maxOf { it.latitude }
            val minLon = points.minOf { it.longitude }
            val maxLon = points.maxOf { it.longitude }
            // A degree of longitude gets shorter towards the poles.
            val lonScale = cos(Math.toRadians((minLat + maxLat) / 2))
            // At least about 50 m, so that the first steps do not fill the whole preview.
            val scale = minOf(
                size.width / max((maxLon - minLon) * lonScale, MIN_ROUTE_DEGREES),
                size.height / max(maxLat - minLat, MIN_ROUTE_DEGREES),
            )
            fun place(point: GpxPoint) = Offset(
                (center.x + (point.longitude - (minLon + maxLon) / 2) * lonScale * scale).toFloat(),
                (center.y - (point.latitude - (minLat + maxLat) / 2) * scale).toFloat(),
            )
            val style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            route.filter { it.size > 1 }.forEach { segment ->
                val path = Path()
                segment.forEachIndexed { index, point ->
                    val (x, y) = place(point)
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, lineColor, style = style)
            }
            drawCircle(startColor, 5.dp.toPx(), place(points.first()))
            drawCircle(lineColor, 7.dp.toPx(), place(points.last()))
        }
    }
}

private const val MIN_ROUTE_DEGREES = 0.00045

// endregion
// region Log dialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogDialog(
    onSave: (type: Int, minutes: Int, km: Double, kcal: Double, notes: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var type by rememberSaveable { mutableIntStateOf(LOGGED_TYPES.first()) }
    var duration by rememberSaveable { mutableStateOf("") }
    var distance by rememberSaveable { mutableStateOf("") }
    var calories by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    val minutes = duration.toIntOrNull()?.takeIf { it in DURATION_RANGE_MIN }
    val km = parseOptional(distance, MAX_DISTANCE_KM)
    val kcal = parseOptional(calories, MAX_CALORIES_KCAL)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Log custom workout") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LOGGED_TYPES.forEach {
                        FilterChip(selected = type == it, onClick = { type = it }, label = { Text(WorkoutTypes.name(it)) })
                    }
                }
                DecimalField("Duration (minutes)", duration, minutes != null, KeyboardType.Number) { duration = it }
                DecimalField("Distance (km, optional)", distance, km != null) { distance = it }
                DecimalField("Calories (kcal, optional)", calories, kcal != null) { calories = it }
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Notes") }, maxLines = 4)
                SupportingText("The workout is saved as ending now.")
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (minutes != null && km != null && kcal != null) onSave(type, minutes, km, kcal, notes) },
                enabled = minutes != null && km != null && kcal != null,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** 0 for an empty field and null for one that is not valid. Many keyboards offer only a decimal comma. */
private fun parseOptional(text: String, max: Double): Double? =
    if (text.isEmpty()) 0.0 else text.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..max }

@Composable
private fun DecimalField(
    label: String,
    value: String,
    isValid: Boolean,
    keyboardType: KeyboardType = KeyboardType.Decimal,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value,
    { text -> onChange(text.filter { it in '0'..'9' || it == '.' || it == ',' }.take(8)) },
    Modifier.fillMaxWidth(),
    label = { Text(label) },
    isError = value.isNotEmpty() && !isValid,
    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    singleLine = true,
)

// endregion
// region History

@Composable
private fun WorkoutCard(entry: WorkoutEntry, onExport: () -> Unit) {
    val context = LocalContext.current
    val session = entry.session
    Card(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(session.sportName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (session.isCustom) Pill("Custom", MaterialTheme.colorScheme.primary)
                if (entry.hasGpx) Pill("GPS", MaterialTheme.meridianColors.good)
            }
            SupportingText(
                DateUtils.formatDateTime(
                    context, session.startMs,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
                ),
            )
            Text(describe(session))
            if (session.notes.isNotEmpty()) SupportingText(session.notes)
            if (entry.hasGpx) TextButton(onClick = onExport) { Text("Export GPX") }
        }
    }
}

/** Leaves out what was not measured. */
private fun describe(session: WorkoutSession): String = listOfNotNull(
    DateUtils.formatElapsedTime(session.durationSec.toLong()),
    session.distanceMeters.takeIf { it > 0 }?.let { "${formatKm(it)} km" },
    session.caloriesKcal.takeIf { it > 0 }?.let { "${it.roundToInt()} kcal" },
    session.avgHr?.let { "avg $it bpm" },
    session.maxHr?.let { "max $it bpm" },
).joinToString(" · ")

private fun formatKm(meters: Double): String = String.format(Locale.getDefault(), "%.2f", meters / 1000)

private fun formatPace(secPerKm: Double?): String =
    secPerKm?.roundToLong()?.let { "%d:%02d".format(it / 60, it % 60) } ?: "–"

// endregion
