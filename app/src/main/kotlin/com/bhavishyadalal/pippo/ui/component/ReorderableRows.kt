package com.bhavishyadalal.pippo.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bhavishyadalal.pippo.R
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.sign

internal class ReorderViewport(val scroll: ScrollState) {
    var top = 0f
    var bottom = 0f
}

internal val LocalReorderViewport = staticCompositionLocalOf<ReorderViewport?> { null }

@Composable
internal fun ReorderableRows(
    order: List<String>,
    rowHeight: Dp,
    rowGap: Dp,
    name: (String) -> String,
    onReorder: (List<String>) -> Unit,
    dragFromHandle: Boolean = false,
    onCommit: ((List<String>, (Boolean) -> Unit) -> Unit)? = null,
    row: @Composable (id: String, index: Int, lifted: Boolean, modifier: Modifier, handle: @Composable () -> Unit) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val slotPx = with(LocalDensity.current) { (rowHeight + rowGap).toPx() }
    var preview by remember { mutableStateOf<List<String>?>(null) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var startingOrder by remember { mutableStateOf(emptyList<String>()) }
    var dragPosition by remember { mutableFloatStateOf(0f) }
    val latestSlot by rememberUpdatedState(slotPx)
    val latestOrder by rememberUpdatedState(order)
    val viewport = LocalReorderViewport.current
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    val maxStep = with(LocalDensity.current) { 12.dp.toPx() }
    var fingerY by remember { mutableFloatStateOf(0f) }
    fun movePreview(dy: Float) {
        val id = dragging ?: return
        val list = preview ?: return
        val from = list.indexOf(id)
        if (from < 0) return
        val slot = latestSlot
        dragPosition = (dragPosition + dy).coerceIn(0f, list.lastIndex * slot)
        val to = (dragPosition / slot).roundToInt()
        if (from != to) {
            preview = list.moveRow(from, to)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    LaunchedEffect(dragging, viewport, edge, maxStep, dragFromHandle) {
        if (dragging == null || viewport == null || !dragFromHandle) return@LaunchedEffect
        var previousFrame = 0L
        var fraction = 0f
        while (true) {
            val now = withFrameNanos { it }
            val frameScale = if (previousFrame == 0L) 1f else ((now - previousFrame) / 16_666_667f).coerceIn(0f, 2f)
            previousFrame = now
            val direction = when {
                fingerY < viewport.top + edge -> -((viewport.top + edge - fingerY) / edge).coerceIn(0f, 1f)
                fingerY > viewport.bottom - edge -> ((fingerY - viewport.bottom + edge) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (direction == 0f || (fraction != 0f && sign(fraction) != sign(direction))) fraction = 0f
            val delta = direction * maxStep * frameScale + fraction
            val step = delta.toInt()
            fraction = delta - step
            if (step != 0) movePreview(viewport.scroll.dispatchRawDelta(step.toFloat()))
        }
    }
    val onSave by rememberUpdatedState(onReorder)
    val commit by rememberUpdatedState(onCommit)
    var saving by remember { mutableStateOf(false) }
    fun save(next: List<String>) {
        val request = commit
        if (request == null) onSave(next)
        else {
            preview = next
            saving = true
            request(next) { succeeded ->
                saving = false
                if (!succeeded) preview = null
            }
        }
    }
    LaunchedEffect(order, saving, dragging) {
        if (!saving && (dragging == null || order.none { it == dragging })) {
            dragging = null
            preview = null
        }
    }
    val rows = preview?.filter { it in order } ?: order

    Box(Modifier.fillMaxWidth().height(rowHeight * rows.size + rowGap * (rows.size - 1).coerceAtLeast(0))) {
        rows.forEachIndexed { index, id ->
            key(id) {
                val lifted = dragging == id
                val y = remember { Animatable(index * slotPx) }
                var releasedPosition by remember { mutableStateOf<Float?>(null) }
                LaunchedEffect(lifted, index, slotPx) {
                    if (!lifted) {
                        releasedPosition?.let { y.snapTo(it) }
                        releasedPosition = null
                        y.animateTo(index * slotPx, spring(dampingRatio = 0.8f, stiffness = 500f))
                    }
                }
                val lift by animateFloatAsState(if (lifted) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 600f), label = "row lift")
                val modifier = Modifier
                    .zIndex(if (lifted) 1f else 0f)
                    .offset {
                        val position = if (lifted) dragPosition else releasedPosition ?: y.value
                        IntOffset(0, position.roundToInt())
                    }
                    .graphicsLayer {
                        scaleX = 1f + 0.025f * lift
                        scaleY = 1f + 0.025f * lift
                    }
                    .fillMaxWidth()
                    .height(rowHeight)
                row(id, index, lifted, modifier) {
                    if (rows.size > 1) {
                        val savedIndex = order.indexOf(id)
                        val actions = if (dragFromHandle) {
                            val up = stringResource(R.string.pippo_download_move_up)
                            val down = stringResource(R.string.pippo_download_move_down)
                            buildList {
                                fun moveTo(target: Int): Boolean {
                                    if (dragging != null || saving || latestOrder != order) return false
                                    save(order.moveRow(savedIndex, target))
                                    return true
                                }
                                if (savedIndex > 0) add(CustomAccessibilityAction(up) { moveTo(savedIndex - 1) })
                                if (savedIndex in 0 until order.lastIndex) add(CustomAccessibilityAction(down) { moveTo(savedIndex + 1) })
                            }
                        } else emptyList()
                        var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        RowReorderHandle(
                            name = name(id),
                            actions = actions,
                            drag = Modifier.onGloballyPositioned { coordinates = it }.pointerInput(id, dragFromHandle) {
                                fun start() {
                                    if (dragging != null || saving) return
                                    val start = latestOrder.indexOf(id)
                                    if (start < 0) return
                                    dragPosition = start * latestSlot
                                    startingOrder = latestOrder
                                    preview = startingOrder
                                    dragging = id
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }

                                fun drag(change: PointerInputChange, dy: Float) {
                                    if (dragging != id) return
                                    change.consume()
                                    fingerY += dy
                                    movePreview(dy)
                                }

                                fun finish(commitDrop: Boolean) {
                                    if (dragging != id) return
                                    val updated = preview
                                    releasedPosition = dragPosition
                                    dragging = null
                                    preview = null
                                    if (commitDrop && updated != null && updated != startingOrder && id in latestOrder) {
                                        val current = latestOrder
                                        val movedDown = updated.indexOf(id) > startingOrder.indexOf(id)
                                        val neighbors = if (movedDown) updated.takeWhile { it != id }.asReversed()
                                            else updated.dropWhile { it != id }.drop(1)
                                        val anchor = neighbors.firstOrNull { it in current } ?: return
                                        val merged = current.toMutableList().apply {
                                            remove(id)
                                            add(indexOf(anchor) + if (movedDown) 1 else 0, id)
                                        }
                                        if (merged != current) save(merged)
                                    }
                                }

                                if (dragFromHandle) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                        var total = Offset.Zero
                                        try {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                                if (!change.pressed) {
                                                    if (dragging == id) change.consume()
                                                    finish(commitDrop = true)
                                                    break
                                                }
                                                val delta = change.position - change.previousPosition
                                                if (dragging == id) {
                                                    drag(change, delta.y)
                                                } else {
                                                    total += delta
                                                    val slop = viewConfiguration.touchSlop
                                                    if (abs(total.x) > slop && abs(total.x) >= abs(total.y)) break
                                                    if (abs(total.y) > slop) {
                                                        val handle = coordinates?.takeIf { it.isAttached } ?: break
                                                        fingerY = handle.localToRoot(change.position).y
                                                        start()
                                                        if (dragging != id) break
                                                        change.consume()
                                                        movePreview(total.y - sign(total.y) * slop)
                                                    }
                                                }
                                            }
                                        } finally {
                                            finish(commitDrop = false)
                                        }
                                    }
                                } else {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { start() },
                                        onDragEnd = { finish(commitDrop = true) },
                                        onDragCancel = { finish(commitDrop = false) },
                                        onDrag = { change, amount -> drag(change, amount.y) },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowReorderHandle(name: String, actions: List<CustomAccessibilityAction>, drag: Modifier) {
    val label = stringResource(R.string.quality_reorder_provider, name)
    Canvas(
        Modifier.size(48.dp)
            .semantics {
                contentDescription = label
                customActions = actions
            }
            .then(drag),
    ) {
        val half = 11.dp.toPx()
        val gap = 4.dp.toPx()
        for (line in -1..1 step 2) {
            val centerY = size.height / 2 + gap * line
            drawLine(
                Color.White, Offset(size.width / 2 - half, centerY), Offset(size.width / 2 + half, centerY),
                strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
            )
        }
    }
}

private fun List<String>.moveRow(from: Int, to: Int): List<String> =
    toMutableList().apply { add(to, removeAt(from)) }
