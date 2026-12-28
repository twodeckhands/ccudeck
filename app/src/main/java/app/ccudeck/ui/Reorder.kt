package app.ccudeck.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A row where the list last laid it out. */
data class Slot(val key: Any, val index: Int, val top: Float, val height: Float) {
	val middle get() = top + height / 2
}

/**
 * The slot the dragged row has to move to, or null if it is already in the right one. Rows give way when the
 * edge of the dragged row passes their middle. Afterwards that is no longer true, so nothing flips back and forth.
 */
fun dropSlot(dragged: Slot, top: Float, rows: List<Slot>): Slot? =
	rows.lastOrNull { it.index > dragged.index && it.middle < top + dragged.height }
		?: rows.firstOrNull { it.index < dragged.index && it.middle > top }

/**
 * Moving rows by their handles. The list holds the gesture, not the row: a row may be laid out anew, moved or
 * scrolled away at any time, and must not take the finger's grip with it.
 */
@Stable
class ReorderState(
	private val list: LazyListState,
	private val scope: CoroutineScope,
	private val isMovable: (key: Any) -> Boolean,
	private val onMove: (from: Any, to: Any) -> Unit,
) {
	private var dragged by mutableStateOf<Slot?>(null)
	private var finger by mutableFloatStateOf(0f)
	private var start = 0f
	private var grip = 0f
	private var settlingKey by mutableStateOf<Any?>(null)
	private var settlingShift by mutableFloatStateOf(0f)
	private var settling: Job? = null

	val draggedKey: Any? get() = dragged?.key

	/** Whether the row is off its place: under the finger, or on its way back after the release. */
	fun isLifted(key: Any) = key == draggedKey || key == settlingKey

	/** Where to draw the row, relative to its place in the list. */
	fun shift(key: Any): Float = when (key) {
		draggedKey -> slots().firstOrNull { it.key == key }?.let { finger - grip - it.top } ?: 0f
		settlingKey -> settlingShift
		else -> 0f
	}

	private fun slots(): List<Slot> = list.layoutInfo.run {
		visibleItemsInfo.filter { isMovable(it.key) }
			.map { Slot(it.key, it.index, (it.offset - viewportStartOffset).toFloat(), it.size.toFloat()) }
	}

	fun grab(y: Float): Boolean {
		val slot = slots().firstOrNull { y >= it.top && y < it.top + it.height } ?: return false
		settling?.cancel()
		settlingKey = null
		finger = y
		start = y
		grip = y - slot.top
		dragged = slot
		return true
	}

	fun drag(y: Float) {
		finger = y
	}

	fun release() {
		val key = draggedKey ?: return
		settlingShift = shift(key)
		settlingKey = key
		dragged = null
		settling = scope.launch {
			animate(settlingShift, 0f) { value, _ -> settlingShift = value }
			settlingKey = null
		}
	}

	/** Scrolls near the edges and keeps the dragged row's slot under the finger, all in step with the frames. */
	suspend fun follow(topPadding: Float, bottomPadding: Float, zone: Float, slop: Float, maxSpeed: Float) {
		var lastFrame = 0L
		var movedIn: LazyListLayoutInfo? = null
		while (true) withFrameNanos { now ->
			val seconds = if (lastFrame == 0L) 0f else (now - lastFrame) / 1e9f
			lastFrame = now
			val bottom = list.layoutInfo.viewportSize.height - bottomPadding
			val depth = when {
				// Only the way the finger went, so grabbing a row at the edge does not scroll by itself.
				finger > start + slop -> ((finger - bottom + zone) / zone).coerceIn(0f, 1f)
				finger < start - slop -> -((topPadding + zone - finger) / zone).coerceIn(0f, 1f)
				else -> 0f
			}
			if (depth != 0f) list.dispatchRawDelta(depth * kotlin.math.abs(depth) * maxSpeed * seconds)

			// The previous move has to be laid out first, otherwise it would be applied twice.
			if (list.layoutInfo === movedIn) return@withFrameNanos
			val rows = slots()
			val known = dragged ?: return@withFrameNanos
			val current = rows.firstOrNull { it.key == known.key } ?: known
			dragged = current
			val target = dropSlot(current, finger - grip, rows) ?: return@withFrameNanos
			val first = list.firstVisibleItemIndex
			// The list keeps its first row in view; without this it would run after that row.
			if (current.index == first || target.index == first) list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
			movedIn = list.layoutInfo
			onMove(current.key, target.key)
		}
	}
}

@Composable
fun rememberReorderState(
	list: LazyListState,
	padding: PaddingValues,
	isMovable: (key: Any) -> Boolean,
	onMove: (from: Any, to: Any) -> Unit,
): ReorderState {
	val scope = rememberCoroutineScope()
	val currentOnMove by rememberUpdatedState(onMove)
	val state = remember(list) { ReorderState(list, scope, isMovable) { from, to -> currentOnMove(from, to) } }
	val density = LocalDensity.current
	LaunchedEffect(state, state.draggedKey) {
		if (state.draggedKey != null) with(density) {
			state.follow(
				padding.calculateTopPadding().toPx(), padding.calculateBottomPadding().toPx(),
				zone = 88.dp.toPx(), slop = 8.dp.toPx(), maxSpeed = 1000.dp.toPx(),
			)
		}
	}
	return state
}

/** For the list: the right end of every row, over its full height, picks the row up. */
fun Modifier.reorderHandles(state: ReorderState): Modifier = pointerInput(state) {
	awaitEachGesture {
		// Initial pass: ahead of the list, which would take the finger for scrolling.
		val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
		if (down.position.x < size.width - 72.dp.toPx() || !state.grab(down.position.y)) return@awaitEachGesture
		down.consume()
		try {
			while (true) {
				val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
				change.consume()
				if (!change.pressed) break
				state.drag(change.position.y)
			}
		} finally {
			state.release()
		}
	}
}

/** For each row. */
@Composable
fun LazyItemScope.reorderable(state: ReorderState, key: Any): Modifier =
	if (state.isLifted(key)) Modifier.zIndex(1f).graphicsLayer { translationY = state.shift(key) } else Modifier.animateItem()
