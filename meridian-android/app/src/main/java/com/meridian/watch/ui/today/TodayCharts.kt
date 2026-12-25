package com.meridian.watch.ui.today

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

data class ChartPoint(val timeMs: Long, val value: Int)

/**
 * Line chart without axes. [points] are oldest first and need at least two entries. With [onSelect],
 * touching or dragging selects the nearest point, and lifting the finger clears the selection.
 */
@Composable
fun Sparkline(
    points: List<ChartPoint>,
    range: IntRange,
    color: Color,
    description: String,
    modifier: Modifier = Modifier,
    height: Dp = 48.dp,
    selected: Int? = null,
    onSelect: ((Int?) -> Unit)? = null,
) {
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val guide = MaterialTheme.colorScheme.outlineVariant
    val startMs = points.first().timeMs
    val spanMs = (points.last().timeMs - startMs).coerceAtLeast(1)

    // Drawn from left to right once, and not again when the card scrolls back into view.
    var wasRevealed by rememberSaveable { mutableStateOf(false) }
    val reveal = remember { Animatable(if (wasRevealed) 1f else 0f) }
    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(700))
        wasRevealed = true
    }

    val selection = if (onSelect == null) {
        Modifier
    } else {
        Modifier.pointerInput(points) {
            awaitEachGesture {
                fun select(x: Float) {
                    val time = startMs + (x / size.width * spanMs).toLong()
                    onSelect(points.indices.minBy { abs(points[it].timeMs - time) })
                }
                select(awaitFirstDown().position.x)
                do {
                    val event = awaitPointerEvent()
                    event.changes.firstOrNull { it.pressed }?.let { select(it.position.x) }
                } while (event.changes.any { it.pressed })
                onSelect(null)
            }
        }
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics { contentDescription = description }
            .then(selection),
    ) {
        val inset = 5.dp.toPx()
        val valueSpan = (range.last - range.first).coerceAtLeast(1)
        fun position(point: ChartPoint): Offset {
            val fraction = ((point.value - range.first).toFloat() / valueSpan).coerceIn(0f, 1f)
            return Offset(
                x = inset + (size.width - 2 * inset) * (point.timeMs - startMs) / spanMs,
                y = inset + (size.height - 2 * inset) * (1f - fraction),
            )
        }
        val line = Path()
        points.forEachIndexed { index, point ->
            val p = position(point)
            if (index == 0) line.moveTo(p.x, p.y) else line.lineTo(p.x, p.y)
        }
        val area = Path().apply {
            addPath(line)
            lineTo(size.width - inset, size.height)
            lineTo(inset, size.height)
            close()
        }
        clipRect(right = size.width * reveal.value) {
            drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.25f), color.copy(alpha = 0f))))
            drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val marked = position(points[selected?.coerceIn(points.indices) ?: points.lastIndex])
            if (selected != null) drawLine(guide, Offset(marked.x, 0f), Offset(marked.x, size.height), 1.dp.toPx())
            drawCircle(surface, 5.dp.toPx(), marked)
            drawCircle(color, 3.5.dp.toPx(), marked)
        }
    }
}

/** Marks [percent] on a scale from 90 to 100. Lower values sit at the left end. */
@Composable
fun SpO2Scale(percent: Int, color: Color, modifier: Modifier = Modifier) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val surface = MaterialTheme.colorScheme.surfaceContainer
    Canvas(modifier.fillMaxWidth().height(16.dp)) {
        val radius = 6.dp.toPx()
        val y = size.height / 2
        val start = Offset(radius, y)
        val end = Offset(size.width - radius, y)
        val x = start.x + (end.x - start.x) * ((percent - 90) / 10f).coerceIn(0f, 1f)
        drawLine(track, start, end, 6.dp.toPx(), StrokeCap.Round)
        drawCircle(surface, radius + 2.dp.toPx(), Offset(x, y))
        drawCircle(color, radius, Offset(x, y))
    }
}
