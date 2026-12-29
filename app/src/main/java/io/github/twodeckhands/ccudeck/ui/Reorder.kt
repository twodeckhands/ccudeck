package io.github.twodeckhands.ccudeck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.twodeckhands.ccudeck.DeckViewModel
import io.github.twodeckhands.ccudeck.R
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
	/** Rows only change places within their group; rows without one stay where they are. */
	private val group: (key: Any) -> Any?,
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
		visibleItemsInfo.filter { group(it.key) != null }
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
			val others = rows.filter { group(it.key) == group(current.key) }
			val target = dropSlot(current, finger - grip, others) ?: return@withFrameNanos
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
	group: (key: Any) -> Any?,
	onMove: (from: Any, to: Any) -> Unit,
): ReorderState {
	val scope = rememberCoroutineScope()
	val currentGroup by rememberUpdatedState(group)
	val currentOnMove by rememberUpdatedState(onMove)
	val state = remember(list) { ReorderState(list, scope, { currentGroup(it) }) { from, to -> currentOnMove(from, to) } }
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

/** The order of a list while the user is changing it. */
@Stable
class OrderEditor(private val ids: MutableState<List<Int>?>, private val save: (List<Int>) -> Unit) {
	val isActive get() = ids.value != null

	fun start(current: List<Int>) {
		ids.value = current
	}

	fun move(from: Int, to: Int) {
		ids.value = ids.value?.let { old -> (old - from).toMutableList().apply { add(old.indexOf(to), from) } }
	}

	fun finish(previous: List<Int>) {
		ids.value?.takeIf { it != previous }?.let(save)
		ids.value = null
	}

	fun sortByName() {
		save(emptyList())
		ids.value = null
	}

	/** The entries as they are to be shown now. */
	fun <T> arrange(entries: List<T>, id: (T) -> Int): List<T> {
		val order = ids.value ?: return entries
		val byId = entries.associateBy(id)
		return order.mapNotNull(byId::get)
	}
}

@Composable
fun rememberOrderEditor(viewModel: DeckViewModel, list: String): OrderEditor {
	val ids = rememberSaveable { mutableStateOf<List<Int>?>(null) }
	return remember(viewModel, list, ids) { OrderEditor(ids) { viewModel.saveOrder(list, it) } }
}

/** For the top bar: starts changing the order, or ends it. */
@Composable
fun OrderActions(editor: OrderEditor, current: List<Int>) {
	// The handles are where the gesture for "back" starts. Doing it by accident must not throw the new order away.
	BackHandler(editor.isActive) { editor.finish(current) }
	if (editor.isActive) {
		IconAction(R.drawable.ic_sort_by_alpha, R.string.sort_by_name, editor::sortByName)
		IconAction(R.drawable.ic_check, R.string.reorder_done, { editor.finish(current) })
	} else {
		IconAction(R.drawable.ic_swap_vert, R.string.reorder, { editor.start(current) }, enabled = current.size > 1)
	}
}

/** A list whose rows can be moved while [editor] is active. The key of a movable row is its number. */
@Composable
fun OrderedList(padding: PaddingValues, editor: OrderEditor?, group: (Int) -> Any = { Unit }, content: LazyListScope.(ReorderState) -> Unit) {
	val list = rememberLazyListState()
	val state = rememberReorderState(list, padding, { (it as? Int)?.let(group) }) { from, to -> editor?.move(from as Int, to as Int) }
	LazyColumn(
		if (editor?.isActive == true) Modifier.fillMaxSize().reorderHandles(state) else Modifier.fillMaxSize(),
		state = list, contentPadding = padding,
	) { content(state) }
}

@Composable
fun DragHandle() = Icon(painterResource(R.drawable.ic_drag_handle), stringResource(R.string.drag_handle), Modifier.padding(12.dp))

/** For each row. */
@Composable
fun LazyItemScope.reorderable(state: ReorderState, key: Any): Modifier =
	if (state.isLifted(key)) Modifier.zIndex(1f).graphicsLayer { translationY = state.shift(key) } else Modifier.animateItem()
