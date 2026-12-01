package com.bhavishyadalal.pippo.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bhavishyadalal.pippo.R
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.delay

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
    showMoveMenuOnTap: Boolean = false,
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
    var fingerY by remember { mutableFloatStateOf(Float.NaN) }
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
    LaunchedEffect(dragging, viewport, edge, maxStep, showMoveMenuOnTap) {
        if (dragging == null || viewport == null || !showMoveMenuOnTap) return@LaunchedEffect
        var previousFrame = 0L
        var fraction = 0f
        while (true) {
            val now = withFrameNanos { it }
            if (dragging == null) break
            val frameScale = if (previousFrame == 0L) 1f else ((now - previousFrame) / 16_666_667f).coerceIn(0f, 2f)
            previousFrame = now
            val direction = when {
                !fingerY.isFinite() || viewport.bottom <= viewport.top -> 0f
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
    val context = LocalContext.current
    var saveToken by remember { mutableStateOf<Any?>(null) }
    var saveAcknowledged by remember { mutableStateOf(false) }
    var submittedOrder by remember { mutableStateOf<List<String>?>(null) }

    fun clearSave() {
        saveToken = null
        saveAcknowledged = false
        submittedOrder = null
        preview = null
    }

    fun save(next: List<String>) {
        val request = commit
        if (request == null) {
            preview = null
            onSave(next)
        } else {
            if (saveToken != null) return
            val token = Any()
            preview = next
            submittedOrder = next
            saveAcknowledged = false
            saveToken = token
            request(next) { succeeded ->
                if (saveToken === token) {
                    if (succeeded) saveAcknowledged = true else clearSave()
                }
            }
        }
    }
    LaunchedEffect(order, saveToken, saveAcknowledged, dragging) {
        val active = dragging
        if (active != null && active !in order) {
            dragging = null
            fingerY = Float.NaN
            preview = null
        }
        val expected = submittedOrder
        // An acknowledgement may reach the UI before collectAsState receives the
        // committed order. Keep the preview until both are observed.
        if (saveToken != null && saveAcknowledged && expected != null &&
            order.filter { it in expected } == expected.filter { it in order }
        ) clearSave()
        if (saveToken == null && dragging == null) preview = null
    }
    LaunchedEffect(saveToken) {
        val token = saveToken ?: return@LaunchedEffect
        delay(15_000L)
        if (saveToken === token) {
            clearSave()
            android.widget.Toast.makeText(context, R.string.pippo_download_order_save_pending,
                android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val rows = preview?.let { current -> current.filter { it in order } + order.filterNot { it in current } } ?: order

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
                        val actions = if (showMoveMenuOnTap) {
                            val up = stringResource(R.string.pippo_download_move_up)
                            val down = stringResource(R.string.pippo_download_move_down)
                            buildList {
                                fun moveTo(target: Int): Boolean {
                                    if (dragging != null || saveToken != null || latestOrder != order || savedIndex < 0) return false
                                    save(order.moveRow(savedIndex, target))
                                    return true
                                }
                                if (savedIndex > 0) add(CustomAccessibilityAction(up) { moveTo(savedIndex - 1) })
                                if (savedIndex in 0 until order.lastIndex) add(CustomAccessibilityAction(down) { moveTo(savedIndex + 1) })
                            }
                        } else emptyList()
                        var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                        var showMoveMenu by remember { mutableStateOf(false) }
                        RowReorderHandle(
                            name = name(id),
                            actions = actions,
                            onTap = if (actions.isNotEmpty()) {
                                {
                                    if (dragging != null || saveToken != null) false
                                    else {
                                        showMoveMenu = true
                                        true
                                    }
                                }
                            } else null,
                            menuOpen = showMoveMenu,
                            onDismissMenu = { showMoveMenu = false },
                            drag = Modifier.onGloballyPositioned { coordinates = it }.pointerInput(id, showMoveMenuOnTap) {
                                fun start() {
                                    if (dragging != null || saveToken != null) return
                                    val start = latestOrder.indexOf(id)
                                    if (start < 0) return
                                    dragPosition = start * latestSlot
                                    startingOrder = latestOrder
                                    preview = startingOrder
                                    fingerY = Float.NaN
                                    showMoveMenu = false
                                    dragging = id
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }

                                fun trackFinger(position: Offset) {
                                    if (showMoveMenuOnTap) {
                                        fingerY = coordinates?.takeIf { it.isAttached }?.localToRoot(position)?.y ?: Float.NaN
                                    }
                                }

                                fun finish(commitDrop: Boolean) {
                                    if (dragging != id) return
                                    val updated = preview
                                    releasedPosition = dragPosition
                                    dragging = null
                                    fingerY = Float.NaN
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

                                if (showMoveMenuOnTap) {
                                    // One recognizer owns both tap and hold-and-drag. Use Compose's
                                    // standard long-press/drag primitives, leaving pre-hold scrolling
                                    // to the parent. No separate clickable pointer handler.
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = true)
                                        if (dragging != null || saveToken != null) return@awaitEachGesture
                                        val initial = coordinates?.takeIf { it.isAttached }?.localToRoot(down.position)
                                            ?: return@awaitEachGesture
                                        val held = awaitLongPressOrCancellation(down.id)
                                        if (held == null) {
                                            val up = currentEvent.changes.singleOrNull()
                                            if (up != null && up.id == down.id && up.changedToUp()) {
                                                val root = coordinates?.takeIf { it.isAttached }?.localToRoot(up.position)
                                                if (root != null && (root - initial).getDistance() <= viewConfiguration.touchSlop &&
                                                    up.position.x >= 0f && up.position.x <= size.width.toFloat() &&
                                                    up.position.y >= 0f && up.position.y <= size.height.toFloat() &&
                                                    dragging == null && saveToken == null
                                                ) {
                                                    up.consume()
                                                    showMoveMenu = true
                                                }
                                            }
                                            return@awaitEachGesture
                                        }
                                        start()
                                        if (dragging != id) return@awaitEachGesture
                                        trackFinger(held.position)
                                        try {
                                            val completed = drag(held.id) { change ->
                                                val handle = coordinates?.takeIf { it.isAttached }
                                                if (handle != null && dragging == id) {
                                                    // Transform both samples using the same layout.
                                                    // Auto-scroll already accounts for content movement.
                                                    val root = handle.localToRoot(change.position)
                                                    val previous = handle.localToRoot(change.previousPosition)
                                                    fingerY = root.y
                                                    if (root.y.isFinite() && previous.y.isFinite()) movePreview(root.y - previous.y)
                                                }
                                                change.consume()
                                            }
                                            if (completed) currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                                            finish(commitDrop = completed)
                                        } finally {
                                            finish(commitDrop = false)
                                        }
                                    }
                                } else {
                                    // Preserve the existing streaming and module-list gesture.
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { start() },
                                        onDragEnd = { finish(commitDrop = true) },
                                        onDragCancel = { finish(commitDrop = false) },
                                        onDrag = { change, amount ->
                                            if (dragging == id) {
                                                change.consume()
                                                movePreview(amount.y)
                                            }
                                        },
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
private fun RowReorderHandle(
    name: String,
    actions: List<CustomAccessibilityAction>,
    onTap: (() -> Boolean)?,
    menuOpen: Boolean,
    onDismissMenu: () -> Unit,
    drag: Modifier,
) {
    val label = stringResource(R.string.quality_reorder_provider, name)
    Box {
        val interaction = remember { MutableInteractionSource() }
        val tap = if (onTap != null) Modifier
            .semantics {
                role = Role.Button
                onClick { onTap() }
            }
            .onKeyEvent { event ->
                when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (event.type == KeyEventType.KeyUp) onTap()
                        true
                    }
                    else -> false
                }
            }
            .indication(interaction, RemoteFocus)
            .focusable(interactionSource = interaction)
        else Modifier
        Canvas(
            Modifier.size(48.dp)
                .semantics {
                    contentDescription = label
                    customActions = actions
                }
                .then(drag)
                .then(tap),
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
        // A tap on a download handle offers the same up/down actions as accessibility.
        // Streaming and other long-press lists never open this menu.
        if (actions.isNotEmpty()) {
            DropdownMenu(expanded = menuOpen, onDismissRequest = onDismissMenu) {
                actions.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(item.label) },
                        onClick = { onDismissMenu(); item.action() },
                    )
                }
            }
        }
    }
}

private fun List<String>.moveRow(from: Int, to: Int): List<String> =
    toMutableList().apply { add(to, removeAt(from)) }
