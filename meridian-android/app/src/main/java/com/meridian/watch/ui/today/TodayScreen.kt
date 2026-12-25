package com.meridian.watch.ui.today

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.data.db.BatterySample
import com.meridian.watch.data.db.SleepSession
import com.meridian.watch.data.prefs.TodayCards
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.MetricValue
import com.meridian.watch.ui.common.PairWatchSheet
import com.meridian.watch.ui.common.Ring
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.formatDuration
import com.meridian.watch.ui.common.relativeTime
import com.meridian.watch.ui.common.rememberNowMs
import com.meridian.watch.ui.theme.meridianColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Above this text size, side-by-side content is stacked. */
internal const val LARGE_FONT_SCALE = 1.3f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(onOpenWatchfaces: () -> Unit, viewModel: TodayViewModel = viewModel()) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val loadedSettings by viewModel.settings.collectAsStateWithLifecycle()
    val metrics by viewModel.metrics.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val isFinding by viewModel.isFinding.collectAsStateWithLifecycle()
    val nowMs by rememberNowMs()
    val snackbar = remember { SnackbarHostState() }
    var showPairing by rememberSaveable { mutableStateOf(false) }
    var showCustomize by rememberSaveable { mutableStateOf(false) }

    MessageEffect(viewModel.messages, snackbar)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Today") },
                actions = {
                    IconButton(onClick = { showCustomize = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Customize cards")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val settings = loadedSettings ?: return@Scaffold
        val isLargeText = LocalDensity.current.fontScale > LARGE_FONT_SCALE
        val cards = settings.visibleTodayCards.let { ids ->
            if (isLargeText) ids.map { it to BENTO_COLUMNS } else bentoSpans(ids)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(BENTO_COLUMNS),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "hero", span = { GridItemSpan(maxLineSpan) }) {
                HeroCard(
                    connection, settings, metrics.batteryDaysLeft, nowMs, isSyncing, isFinding,
                    onSync = viewModel::syncNow,
                    onFind = viewModel::findWatch,
                    onOpenWatchfaces = onOpenWatchfaces,
                    onPair = { showPairing = true },
                )
            }
            items(cards, key = { it.first }, span = { GridItemSpan(it.second) }) { (id, span) ->
                val isWide = span == BENTO_COLUMNS
                Box(Modifier.animateItem()) {
                    when (id) {
                        TodayCards.STEPS -> StepsCard(metrics.steps, settings.stepGoal, isWide)
                        TodayCards.HEART_RATE -> HeartRateCard(metrics, nowMs, isWide)
                        TodayCards.SLEEP -> SleepCard(metrics.sleep)
                        TodayCards.SPO2 -> SpO2Card(metrics, nowMs, isWide)
                        TodayCards.BATTERY_HISTORY -> BatteryHistoryCard(metrics.battery, isWide)
                    }
                }
            }
        }
    }

    val settings = loadedSettings
    if (showPairing && settings != null) {
        PairWatchSheet(
            pairedAddress = settings.pairedDeviceAddress,
            pairedName = settings.pairedDeviceName,
            onConnect = { address, name ->
                showPairing = false
                viewModel.connect(address, name)
            },
            onDismiss = { showPairing = false },
        )
    }
    if (showCustomize && settings != null) {
        CustomizeSheet(
            settings,
            onChange = viewModel::setVisibleCards,
            onStepGoalChange = viewModel::setStepGoal,
            onDismiss = { showCustomize = false },
        )
    }
}

// region Metric cards

/** Narrow cards share a minimum height that fits the tallest of them, so that neighbors line up. */
@Composable
private fun MetricCard(
    label: String,
    icon: ImageVector,
    accent: Color,
    isWide: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val minHeight = if (isWide) 0.dp else 240.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
    // Unlike Card, Surface passes the minimum height on, which the weighted spacers inside need.
    Surface(
        Modifier.fillMaxWidth().heightIn(min = minHeight),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, contentDescription = null, Modifier.size(18.dp), tint = accent)
                Text(
                    label,
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

/** Pushes what follows to the bottom of a narrow card. */
@Composable
private fun ColumnScope.Filler(isWide: Boolean) {
    if (!isWide) Spacer(Modifier.weight(1f))
}

@Composable
private fun StepsCard(steps: Int, goal: Int, isWide: Boolean) {
    val accent = MaterialTheme.meridianColors.good
    val ring = @Composable {
        Ring(steps.toFloat() / goal, accent, Modifier.size(96.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${steps * 100L / goal}%", style = MaterialTheme.typography.titleMedium)
                if (steps >= goal) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "Goal reached",
                        Modifier.size(18.dp),
                        tint = accent,
                    )
                }
            }
        }
    }
    val count = @Composable {
        Column {
            MetricValue("%,d".format(Locale.getDefault(), steps))
            SupportingText("of %,d".format(Locale.getDefault(), goal))
        }
    }
    MetricCard("Steps", Icons.AutoMirrored.Filled.DirectionsWalk, accent, isWide) {
        if (isWide) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                ring()
                count()
            }
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ring() }
            Filler(isWide)
            count()
        }
    }
}

@Composable
private fun HeartRateCard(metrics: TodayMetrics, nowMs: Long, isWide: Boolean) {
    val latest = metrics.latestHeartRate
    val accent = MaterialTheme.meridianColors.heart
    MetricCard("Heart rate", Icons.Default.Favorite, accent, isWide) {
        MetricValue(latest?.bpm?.toString() ?: "--", unit = "bpm".takeIf { latest != null })
        SupportingText(latest?.let { relativeTime(it.timestampMs, nowMs) } ?: "No readings yet")
        val min = metrics.minBpm
        val max = metrics.maxBpm
        if (min != null && max != null) {
            Filler(isWide)
            if (metrics.heartRates.size >= 2) {
                val points = remember(metrics.heartRates) {
                    metrics.heartRates.map { ChartPoint(it.timestampMs, it.bpm) }
                }
                Sparkline(points, min..max, accent, "Heart rate today, from $min to $max bpm")
            }
            SupportingText("$min–$max today")
        }
    }
}

@Composable
private fun SpO2Card(metrics: TodayMetrics, nowMs: Long, isWide: Boolean) {
    val latest = metrics.spO2
    val accent = MaterialTheme.meridianColors.spo2
    MetricCard("SpO2", Icons.Default.WaterDrop, accent, isWide) {
        MetricValue(latest?.percent?.toString() ?: "--", unit = "%".takeIf { latest != null })
        SupportingText(latest?.let { relativeTime(it.timestampMs, nowMs) } ?: "No readings yet")
        if (latest != null) {
            Filler(isWide)
            SpO2Scale(latest.percent, accent)
            Row {
                SupportingText("90", Modifier.weight(1f))
                SupportingText("100")
            }
        }
    }
}

private class SleepStage(val label: String, val minutes: Int, val color: Color)

@Composable
private fun SleepCard(session: SleepSession?) {
    val colors = MaterialTheme.meridianColors
    MetricCard("Sleep", Icons.Default.Bedtime, colors.sleepDeep, isWide = true) {
        if (session == null) {
            MetricValue("--")
            SupportingText("No sleep recorded yet")
            return@MetricCard
        }
        // Keep this order, which was checked for color vision deficiencies.
        val stages = listOf(
            SleepStage("Deep", session.deepMinutes, colors.sleepDeep),
            SleepStage("Light", session.lightMinutes, colors.sleepLight),
            SleepStage("REM", session.remMinutes, colors.sleepRem),
            SleepStage("Awake", session.awakeMinutes, colors.sleepAwake),
        )
        val endDate = Instant.ofEpochMilli(session.endMs).atZone(ZoneId.systemDefault()).toLocalDate()
        MetricValue(formatDuration(session.deepMinutes + session.lightMinutes + session.remMinutes))
        SupportingText(
            if (endDate == LocalDate.now()) {
                "Last night"
            } else {
                "Night ending ${endDate.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}"
            },
        )
        // The labels below state every value, so the bar itself needs no description. The well behind it
        // gives the stage colors enough contrast in both themes.
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(8.dp))
                .padding(4.dp)
                .height(20.dp)
                .clip(RoundedCornerShape(4.dp)),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            stages.filter { it.minutes > 0 }.forEach {
                Box(Modifier.weight(it.minutes.toFloat()).fillMaxHeight().background(it.color))
            }
        }
        stages.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEach { stage ->
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(10.dp).background(stage.color, CircleShape))
                        SupportingText("${stage.label} ${formatDuration(stage.minutes)}")
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryHistoryCard(samples: List<BatterySample>, isWide: Boolean) {
    val accent = MaterialTheme.colorScheme.primary
    MetricCard("Battery", Icons.Default.BatteryStd, accent, isWide) {
        if (samples.isEmpty()) {
            MetricValue("--")
            SupportingText("No readings yet")
            return@MetricCard
        }
        var selected by remember { mutableStateOf<Int?>(null) }
        val shown = samples[selected?.coerceAtMost(samples.lastIndex) ?: samples.lastIndex]
        MetricValue(shown.levelPercent.toString(), unit = "%")
        SupportingText(formatDateTime(shown.timestampMs) + if (shown.isCharging) ", charging" else "")
        Filler(isWide)
        if (samples.size < 2) {
            SupportingText("The chart appears after a few syncs.")
        } else {
            val points = remember(samples) { samples.map { ChartPoint(it.timestampMs, it.levelPercent) } }
            Sparkline(
                points, 0..100, accent,
                description = "Battery from ${samples.first().levelPercent}% to ${samples.last().levelPercent}%, " +
                    "lowest ${samples.minOf { it.levelPercent }}%",
                height = 56.dp,
                selected = selected,
                onSelect = { selected = it },
            )
            SupportingText("Last 7 days")
        }
    }
}

private fun formatDateTime(timestampMs: Long): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
        .format(Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault()))

// endregion
// region Customize

private fun cardTitle(id: String): String = when (id) {
    TodayCards.STEPS -> "Steps"
    TodayCards.HEART_RATE -> "Heart rate"
    TodayCards.SLEEP -> "Sleep"
    TodayCards.SPO2 -> "SpO2"
    TodayCards.BATTERY_HISTORY -> "Battery"
    else -> id
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomizeSheet(
    settings: UserSettings,
    onChange: (List<String>) -> Unit,
    onStepGoalChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val visible = settings.visibleTodayCards
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding()
                .animateContentSize(),
        ) {
            Text("Customize Today", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.titleLarge)
            visible.forEachIndexed { index, id ->
                CardRow(id, isVisible = true, onVisibleChange = { onChange(visible - id) }) {
                    IconButton(onClick = { onChange(visible.swap(index, index - 1)) }, enabled = index > 0) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Move ${cardTitle(id)} up")
                    }
                    IconButton(
                        onClick = { onChange(visible.swap(index, index + 1)) },
                        enabled = index < visible.lastIndex,
                    ) { Icon(Icons.Default.ArrowDownward, contentDescription = "Move ${cardTitle(id)} down") }
                }
            }
            (TodayCards.ALL - visible.toSet()).forEach { id ->
                CardRow(id, isVisible = false, onVisibleChange = { onChange(visible + id) })
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Step goal", Modifier.weight(1f))
                IconButton(
                    onClick = { onStepGoalChange(settings.stepGoal - STEP_GOAL_INCREMENT) },
                    enabled = settings.stepGoal > STEP_GOAL_INCREMENT,
                ) { Icon(Icons.Default.Remove, contentDescription = "Lower step goal") }
                Text("%,d".format(Locale.getDefault(), settings.stepGoal))
                IconButton(
                    onClick = { onStepGoalChange(settings.stepGoal + STEP_GOAL_INCREMENT) },
                    enabled = settings.stepGoal < MAX_STEP_GOAL,
                ) { Icon(Icons.Default.Add, contentDescription = "Raise step goal") }
            }
        }
    }
}

@Composable
private fun CardRow(
    id: String,
    isVisible: Boolean,
    onVisibleChange: (Boolean) -> Unit,
    moveButtons: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(cardTitle(id), Modifier.weight(1f))
        moveButtons()
        Switch(
            checked = isVisible,
            onCheckedChange = onVisibleChange,
            modifier = Modifier.semantics { contentDescription = "Show ${cardTitle(id)}" },
        )
    }
}

private fun List<String>.swap(a: Int, b: Int): List<String> =
    toMutableList().also { it[a] = this[b]; it[b] = this[a] }

private const val STEP_GOAL_INCREMENT = 500
private const val MAX_STEP_GOAL = 50_000

// endregion
