package com.meridian.watch.ui.today

import android.text.format.DateFormat
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meridian.watch.ble.ConnectionStatus
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.ui.common.MetricValue
import com.meridian.watch.ui.common.Pill
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.relativeTime
import com.meridian.watch.ui.theme.meridianColors
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val LOW_BATTERY_PERCENT = 20

@Composable
internal fun HeroCard(
    connection: WatchConnectionState,
    settings: UserSettings,
    daysLeft: Double?,
    nowMs: Long,
    isSyncing: Boolean,
    isFinding: Boolean,
    onSync: () -> Unit,
    onFind: (start: Boolean) -> Unit,
    onOpenWatchfaces: () -> Unit,
    onPair: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val brush = Brush.linearGradient(
        0f to scheme.primary.copy(alpha = 0.16f).compositeOver(scheme.surfaceContainerHigh),
        0.6f to scheme.surfaceContainerHigh,
        1f to scheme.surfaceContainer,
    )
    val isPaired = connection.deviceAddress != null || settings.pairedDeviceAddress != null
    val lastSyncMs = maxOf(connection.lastSyncMs, settings.lastSyncTimestampMs)
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(brush).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val summary = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    connection.deviceName ?: settings.pairedDeviceName ?: if (isPaired) "Watch" else "No watch paired",
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusPill(connection.status)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MetricValue(
                        connection.batteryPercent?.toString() ?: "--",
                        unit = "%".takeIf { connection.batteryPercent != null },
                        style = MaterialTheme.typography.displayMedium,
                    )
                    if (connection.isCharging) {
                        Icon(
                            Icons.Default.Bolt,
                            contentDescription = "Charging",
                            tint = MaterialTheme.meridianColors.good,
                        )
                    }
                }
                val remaining = daysLeft?.takeUnless { connection.isCharging }
                    ?.let { String.format(Locale.getDefault(), "~%.1f days left", it) }
                if (remaining != null) SupportingText(remaining)
                SupportingText("Last sync: ${relativeTime(lastSyncMs, nowMs)}")
            }
        }
        // Very large text needs the full width.
        if (LocalDensity.current.fontScale > LARGE_FONT_SCALE) {
            WatchSilhouette(connection, nowMs)
            summary()
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                WatchSilhouette(connection, nowMs)
                Box(Modifier.weight(1f)) { summary() }
            }
        }
        connection.lastError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        if (connection.isConnected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onSync,
                    Modifier.weight(1f).heightIn(min = 48.dp),
                    enabled = !isSyncing,
                    contentPadding = ACTION_PADDING,
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        ActionLabel("Sync")
                    } else {
                        ActionContent(Icons.Default.Sync, "Sync")
                    }
                }
                HeroAction(
                    if (isFinding) Icons.Default.Stop else Icons.Default.TravelExplore,
                    if (isFinding) "Stop" else "Find",
                ) { onFind(!isFinding) }
                HeroAction(Icons.Default.Widgets, "Faces", onOpenWatchfaces)
            }
        } else {
            Button(onClick = onPair, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(if (isPaired) "Connect watch" else "Pair watch")
            }
        }
    }
}

private val ACTION_PADDING = PaddingValues(horizontal = 8.dp)

@Composable
private fun RowScope.HeroAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        Modifier.weight(1f).heightIn(min = 48.dp),
        contentPadding = ACTION_PADDING,
    ) { ActionContent(icon, label) }
}

@Composable
private fun ActionContent(icon: ImageVector, label: String) {
    Icon(icon, contentDescription = null, Modifier.size(18.dp))
    ActionLabel(label)
}

@Composable
private fun ActionLabel(label: String) =
    Text(label, Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun StatusPill(status: ConnectionStatus) {
    val (label, color) = when (status) {
        ConnectionStatus.CONNECTED -> "Connected" to MaterialTheme.meridianColors.good
        ConnectionStatus.CONNECTING -> "Connecting" to MaterialTheme.meridianColors.warning
        ConnectionStatus.SCANNING -> "Scanning" to MaterialTheme.meridianColors.warning
        ConnectionStatus.DISCONNECTED -> "Disconnected" to MaterialTheme.colorScheme.outline
    }
    Pill(label, color) { StatusDot(color, pulsing = status != ConnectionStatus.DISCONNECTED) }
}

@Composable
private fun StatusDot(color: Color, pulsing: Boolean) {
    Box(Modifier.size(12.dp), contentAlignment = Alignment.Center) {
        if (pulsing) {
            val phase = rememberInfiniteTransition(label = "pulse")
                .animateFloat(0f, 1f, infiniteRepeatable(tween(1600)), label = "phase")
            // Reading the phase only while drawing keeps the card from recomposing on every frame.
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer {
                        scaleX = 1f + phase.value
                        scaleY = 1f + phase.value
                        alpha = 0.5f * (1f - phase.value)
                    }
                    .background(color, CircleShape),
            )
        }
        Box(Modifier.size(8.dp).background(color, CircleShape))
    }
}

/**
 * The watch, whose bezel fills clockwise with the battery level. Its display has the proportions of the
 * real one (410 x 502). Purely decorative: the text next to it states the same facts.
 */
@Composable
private fun WatchSilhouette(connection: WatchConnectionState, nowMs: Long) {
    val scheme = MaterialTheme.colorScheme
    val percent = connection.batteryPercent
    val levelColor = when {
        connection.isCharging -> MaterialTheme.meridianColors.good
        percent != null && percent <= LOW_BATTERY_PERCENT -> MaterialTheme.meridianColors.warning
        else -> scheme.primary
    }.copy(alpha = if (connection.isConnected) 1f else 0.35f)
    val track = scheme.surfaceContainerHighest
    val case = scheme.outlineVariant
    val level by animateFloatAsState((percent ?: 0) / 100f, tween(700), label = "battery")

    Box(
        Modifier
            .size(width = 122.dp, height = 142.dp)
            .clearAndSetSemantics {}
            .drawBehind {
                val crownWidth = 5.dp.toPx()
                val caseSize = Size(size.width - crownWidth, size.height)
                // The crown and the side button.
                drawRoundRect(
                    case, Offset(caseSize.width - crownWidth, size.height * 0.28f),
                    Size(2 * crownWidth, 24.dp.toPx()), CornerRadius(crownWidth / 2),
                )
                drawRoundRect(
                    case, Offset(caseSize.width - crownWidth, size.height * 0.56f),
                    Size(1.6f * crownWidth, 28.dp.toPx()), CornerRadius(crownWidth / 2),
                )
                drawRoundRect(FACE, size = caseSize, cornerRadius = CornerRadius(34.dp.toPx()))

                val stroke = 7.dp.toPx()
                val bounds = Rect(Offset.Zero, caseSize).deflate(stroke / 2)
                val bezel = bezelPath(bounds, 34.dp.toPx() - stroke / 2)
                val style = Stroke(stroke, cap = StrokeCap.Round)
                drawPath(bezel, track, style = style)
                if (level > 0f) {
                    val measure = PathMeasure().apply { setPath(bezel, false) }
                    val filled = Path()
                    measure.getSegment(0f, measure.length * level, filled, true)
                    drawPath(filled, levelColor, style = style)
                }
            }
            // Centers the time on the case, without the crown.
            .padding(end = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        val context = LocalContext.current
        val now: ZonedDateTime = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        val timePattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm"
        // Part of a drawing, so it does not grow with the text size.
        val density = LocalDensity.current
        val timeSize = with(density) { 28.dp.toSp() }
        val dateSize = with(density) { 12.dp.toSp() }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                now.format(DateTimeFormatter.ofPattern(timePattern)),
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = timeSize, lineHeight = timeSize),
                maxLines = 1,
            )
            Text(
                now.format(DateTimeFormatter.ofPattern("EEE d")),
                Modifier.padding(top = 4.dp),
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelMedium.copy(fontSize = dateSize, lineHeight = dateSize),
                maxLines = 1,
            )
        }
    }
}

/** The display is black in both themes. */
private val FACE = Color(0xFF040508)

/** Rounded rectangle that starts at the top center and runs clockwise. */
private fun bezelPath(bounds: Rect, radius: Float) = Path().apply {
    val d = 2 * radius
    moveTo(bounds.center.x, bounds.top)
    lineTo(bounds.right - radius, bounds.top)
    arcTo(Rect(Offset(bounds.right - d, bounds.top), Size(d, d)), -90f, 90f, false)
    lineTo(bounds.right, bounds.bottom - radius)
    arcTo(Rect(Offset(bounds.right - d, bounds.bottom - d), Size(d, d)), 0f, 90f, false)
    lineTo(bounds.left + radius, bounds.bottom)
    arcTo(Rect(Offset(bounds.left, bounds.bottom - d), Size(d, d)), 90f, 90f, false)
    lineTo(bounds.left, bounds.top + radius)
    arcTo(Rect(Offset(bounds.left, bounds.top), Size(d, d)), 180f, 90f, false)
    close()
}
