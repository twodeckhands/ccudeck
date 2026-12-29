package io.github.twodeckhands.ccudeck.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.Ref
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.ZonedDateTime
import kotlin.math.abs

/**
 * Eight hues that people with colour vision deficiencies can tell from their neighbours, chosen separately for
 * light and dark backgrounds. The order is part of that and must not be changed.
 */
private val LIGHT_COLORS = listOf(0xFF257DE0, 0xFFF47230, 0xFF00B894, 0xFFF2A600, 0xFFEE7FAC, 0xFF008A17, 0xFF6A4CE2, 0xFFEC4647).map(::Color)
private val DARK_COLORS = listOf(0xFF338CED, 0xFFE76624, 0xFF00A888, 0xFFD28E05, 0xFFE24D8B, 0xFF0AAC23, 0xFF9887EF, 0xFFEB6263).map(::Color)

/** How a data source looks in the diagram and in the list below it. */
class LineStyle(val color: Color, private val dash: FloatArray?) {
	fun stroke(density: Density, width: Dp = 2.dp) = with(density) {
		Stroke(
			width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
			pathEffect = dash?.let { PathEffect.dashPathEffect(FloatArray(it.size) { i -> it[i].dp.toPx() }) },
		)
	}
}

/** Targets are dashed. From the ninth source on the colours start again, but dotted. */
@Composable
fun Plot.style(): LineStyle {
	val colors = if (isSystemInDarkTheme()) DARK_COLORS else LIGHT_COLORS
	val dash = when {
		isTarget -> floatArrayOf(5f, 5f)
		slot >= colors.size -> floatArrayOf(0.5f, 4.5f)
		else -> null
	}
	return LineStyle(colors[slot % colors.size], dash)
}

/** The area inside the axes; converts between values and pixels. */
private class Area(val data: ChartData, val scale: Scale, val rect: Rect) {
	fun x(time: Long) = rect.left + rect.width * (time - data.start) / (data.end - data.start)
	fun y(value: Double) = (rect.bottom - rect.height * (value - scale.min) / (scale.max - scale.min)).toFloat()
	fun time(x: Float) = data.start + ((data.end - data.start) * ((x - rect.left) / rect.width).coerceIn(0f, 1f)).toLong()
}

/**
 * One panel with its axes. A tap or a horizontal swipe moves the [cursor], a point in time; vertical swipes are left
 * to the page. Two fingers call [onMoveTime] or [onMoveValues] with the arguments of [Section.moved]; one finger moves
 * the time too if it [isTimeZoomed] and there is no cursor. The cursor is only read while drawing, so that moving it
 * does not lay out all lines again. [scales] are those of all panels.
 */
@Composable
fun Chart(
	panel: Panel,
	data: ChartData,
	scales: List<Scale>,
	highlighted: Int?,
	cursor: MutableState<Long?>,
	description: String,
	height: Dp,
	isTimeZoomed: Boolean,
	onMoveTime: (focus: Float, shift: Float, zoom: Float) -> Unit,
	onMoveValues: (focus: Float, shift: Float, zoom: Float) -> Unit,
) {
	val locale = LocalConfiguration.current.locales[0]
	val presenter = rememberPresenter()
	// Room for the labels of all panels.
	val measurer = rememberTextMeasurer(cacheSize = 64)
	val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
	val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
	val mutedColor = MaterialTheme.colorScheme.outlineVariant
	val cursorColor = MaterialTheme.colorScheme.onSurfaceVariant
	val surface = MaterialTheme.colorScheme.surface
	val styles = panel.plots.map { it.style() }
	val area = remember { Ref<Area>() }
	// The gestures must not start anew when the diagram changes under the fingers.
	val currentIsTimeZoomed by rememberUpdatedState(isTimeZoomed)
	val currentOnMoveTime by rememberUpdatedState(onMoveTime)
	val currentOnMoveValues by rememberUpdatedState(onMoveValues)

	Spacer(
		Modifier.fillMaxWidth().height(height)
			.semantics { contentDescription = description }
			.pointerInput(cursor) {
				detectTapGestures { at -> cursor.value = if (cursor.value == null) area.value?.time(at.x) else null }
			}
			.pointerInput(cursor) {
				detectHorizontalDragGestures { change, amount ->
					change.consume()
					val plotArea = area.value ?: return@detectHorizontalDragGestures
					if (currentIsTimeZoomed && cursor.value == null) currentOnMoveTime(0f, amount / plotArea.rect.width, 1f)
					else cursor.value = plotArea.time(change.position.x)
				}
			}
			.pointerInput(Unit) {
				detectTwoFingers { isUpright, center, pan, zoom ->
					val rect = area.value?.rect ?: return@detectTwoFingers
					if (isUpright) currentOnMoveValues((rect.bottom - center.y) / rect.height, -pan.y / rect.height, zoom)
					else currentOnMoveTime((center.x - rect.left) / rect.width, pan.x / rect.width, zoom)
				}
			}
			.drawWithCache {
				fun labels(scale: Scale) = scale.ticks.map { measurer.measure(presenter.quantity(it, scale.digits, "", minDigits = scale.digits), labelStyle) }
				val scale = scales[data.panels.indexOf(panel)]
				val yLabels = labels(scale)
				// The same for all panels, so that equal times are below each other.
				val axisWidth = scales.maxOf { other -> labels(other).maxOf { it.size.width } }
				val ticks = data.ticks
				val xLabels = ticks.map { measurer.measure(tickLabel(it, data.width, locale), labelStyle) }
				val lineHeight = yLabels.first().size.height
				val plotArea = Area(
					data, scale,
					Rect(
						left = axisWidth + 8.dp.toPx(), top = lineHeight / 2f + 2.dp.toPx(),
						right = size.width - 4.dp.toPx(), bottom = size.height - lineHeight - 8.dp.toPx(),
					),
				)
				area.value = plotArea
				// The highlighted source is drawn last, on top of all others.
				val order = panel.plots.indices.sortedWith(compareBy({ panel.plots[it].index == highlighted }, { !panel.plots[it].isTarget }))
				val band = panel.banded(highlighted)?.takeUnless { panel.isBars }
				val bandPath = band?.let { bandPath(it, plotArea) }
				val shapes = panel.plots.map { if (it.bars == null) linePath(it, plotArea) else barsPath(it, panel, plotArea) }

				onDrawBehind {
					for ((value, label) in scale.ticks.zip(yLabels)) {
						val y = plotArea.y(value)
						drawLine(gridColor, Offset(plotArea.rect.left, y), Offset(plotArea.rect.right, y), 1.dp.toPx())
						drawText(label, topLeft = Offset(plotArea.rect.left - 6.dp.toPx() - label.size.width, y - label.size.height / 2f))
					}
					timeAxis(ticks, xLabels, plotArea, gridColor)
					clipRect(plotArea.rect.left, plotArea.rect.top - 2.dp.toPx(), plotArea.rect.right, plotArea.rect.bottom + 2.dp.toPx()) {
						if (bandPath != null) drawPath(bandPath, styles[panel.plots.indexOf(band)].color, alpha = 0.18f)
						for (i in order) {
							val plot = panel.plots[i]
							val isMuted = highlighted != null && panel.plots.any { it.index == highlighted } && plot.index != highlighted
							val color = if (isMuted) mutedColor else styles[i].color
							if (plot.bars != null) drawPath(shapes[i], color)
							else drawPath(shapes[i], color, style = styles[i].stroke(this, if (isMuted || plot.isTarget) 1.5.dp else 2.dp))
						}
					}
					cursor.value?.let { time ->
						cursor(time, panel, plotArea, styles, highlighted, cursorColor, surface)
					}
				}
			},
	)
}

/**
 * Reports movements of two fingers and takes them away from everything else, such as scrolling the page. The first bit
 * of the way decides whether they go up and down or sideways, so that only one axis moves.
 */
private suspend fun PointerInputScope.detectTwoFingers(
	onMove: (isUpright: Boolean, center: Offset, pan: Offset, zoom: Float) -> Unit,
) = awaitEachGesture {
	awaitFirstDown(requireUnconsumed = false)
	var hasTwo = false
	var isUpright: Boolean? = null
	var way = Offset.Zero
	var growth = Offset.Zero
	do {
		val event = awaitPointerEvent()
		if (event.changes.count { it.pressed } >= 2) {
			hasTwo = true
			val pan = event.calculatePan()
			if (isUpright == null) {
				way += pan
				growth += event.spread { it.position } - event.spread { it.previousPosition }
				val sideways = maxOf(abs(way.x), abs(growth.x))
				val upright = maxOf(abs(way.y), abs(growth.y))
				// Fingers never rest completely.
				if (maxOf(sideways, upright) > viewConfiguration.touchSlop) isUpright = upright > sideways
			}
			isUpright?.let { onMove(it, event.calculateCentroid(useCurrent = false), pan, event.calculateZoom()) }
		}
		// Also the finger that stays a little longer.
		if (hasTwo) event.changes.forEach { it.consume() }
	} while (event.changes.any { it.pressed })
}

/** How far the fingers are apart in both directions. */
private fun PointerEvent.spread(position: (PointerInputChange) -> Offset): Offset {
	val fingers = changes.filter { it.pressed && it.previousPressed }.map(position)
	if (fingers.size < 2) return Offset.Zero
	return Offset(fingers.maxOf { it.x } - fingers.minOf { it.x }, fingers.maxOf { it.y } - fingers.minOf { it.y })
}

private fun DrawScope.timeAxis(ticks: List<ZonedDateTime>, labels: List<TextLayoutResult>, area: Area, color: Color) {
	var free = 0f
	for ((tick, label) in ticks.zip(labels)) {
		val x = area.x(tick.toEpochSecond())
		drawLine(color, Offset(x, area.rect.top), Offset(x, area.rect.bottom), 1.dp.toPx())
		val left = x - label.size.width / 2f
		if (left < free || left + label.size.width > size.width) continue
		drawText(label, topLeft = Offset(left, area.rect.bottom + 6.dp.toPx()))
		free = left + label.size.width + 6.dp.toPx()
	}
}

private fun DrawScope.cursor(time: Long, panel: Panel, area: Area, styles: List<LineStyle>, highlighted: Int?, color: Color, surface: Color) {
	val row = area.data.rowAt(time) ?: return
	val x = area.x(if (panel.isBars) time else area.data.middle(row))
	drawLine(color, Offset(x, area.rect.top), Offset(x, area.rect.bottom), 1.dp.toPx())
	if (panel.isBars) return
	panel.plots.forEachIndexed { i, plot ->
		if (plot.mean[row].isNaN() || highlighted != null && panel.plots.any { it.index == highlighted } && plot.index != highlighted) return@forEachIndexed
		if (plot.mean[row] !in area.scale.min..area.scale.max) return@forEachIndexed
		val center = Offset(x, area.y(plot.mean[row]))
		drawCircle(surface, 6.dp.toPx(), center)
		drawCircle(styles[i].color, 4.dp.toPx(), center)
	}
}

/** Interrupted where values are missing. Targets jump, everything else changes gradually. */
private fun linePath(plot: Plot, area: Area) = Path().apply {
	val halfSpan = area.data.span / 2
	var isDrawing = false
	for (row in plot.mean.indices) {
		val value = plot.mean[row]
		if (value.isNaN()) {
			isDrawing = false
			continue
		}
		val middle = area.data.middle(row)
		val y = area.y(value)
		if (plot.isTarget) {
			val left = area.x(middle - halfSpan)
			if (isDrawing) lineTo(left, y) else moveTo(left, y)
			lineTo(area.x(middle + halfSpan), y)
		} else {
			val x = area.x(middle)
			if (isDrawing) lineTo(x, y) else {
				moveTo(x, y)
				// Makes a single value visible as a dot.
				lineTo(x + 0.1f, y)
			}
		}
		isDrawing = true
	}
}

/** Between the lowest and the highest value of each row. */
private fun bandPath(plot: Plot, area: Area) = Path().apply {
	var first = 0
	while (first < plot.mean.size) {
		if (plot.low[first].isNaN() || plot.high[first].isNaN()) {
			first++
			continue
		}
		var last = first
		while (last + 1 < plot.mean.size && !plot.low[last + 1].isNaN() && !plot.high[last + 1].isNaN()) last++
		moveTo(area.x(area.data.middle(first)), area.y(plot.high[first]))
		for (row in first + 1..last) lineTo(area.x(area.data.middle(row)), area.y(plot.high[row]))
		for (row in last downTo first) lineTo(area.x(area.data.middle(row)), area.y(plot.low[row]))
		close()
		first = last + 1
	}
}

/** Several counters stand side by side within the time they belong to. */
private fun CacheDrawScope.barsPath(plot: Plot, panel: Panel, area: Area) = Path().apply {
	val gap = 2.dp.toPx()
	val position = panel.plots.indexOf(plot)
	for (bar in plot.bars.orEmpty()) {
		if (bar.amount <= 0) continue
		val left = area.x(bar.start)
		val slot = (area.x(bar.end) - left - gap) / panel.plots.size
		val width = (slot - if (panel.plots.size > 1) 1.dp.toPx() else 0f).coerceIn(1f, 24.dp.toPx())
		val start = left + gap / 2 + slot * position + (slot - width) / 2
		val radius = CornerRadius(minOf(4.dp.toPx(), width / 2))
		addRoundRect(RoundRect(Rect(Offset(start, area.y(bar.amount)), Size(width, area.rect.bottom - area.y(bar.amount))), topLeft = radius, topRight = radius))
	}
}
