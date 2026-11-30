package com.bhavishyadalal.pippo.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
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

@Composable
internal fun ReorderableRows(
    order: List<String>,
    rowHeight: Dp,
    rowGap: Dp,
    name: (String) -> String,
    onReorder: (List<String>) -> Unit,
    dragFromHandle: Boolean = false,
    row: @Composable (id: String, index: Int, lifted: Boolean, modifier: Modifier, handle: @Composable () -> Unit) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val slotPx = with(LocalDensity.current) { (rowHeight + rowGap).toPx() }
    var preview by remember(order, slotPx) { mutableStateOf<List<String>?>(null) }
    var dragging by remember(order, slotPx) { mutableStateOf<String?>(null) }
    var dragPosition by remember(order, slotPx) { mutableFloatStateOf(0f) }
    val latestOrder by rememberUpdatedState(order)
    val onSave by rememberUpdatedState(onReorder)
    val rows = preview ?: order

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
                    if (order.size > 1) {
                        val savedIndex = order.indexOf(id)
                        val actions = if (dragFromHandle) {
                            val up = stringResource(R.string.pippo_download_move_up)
                            val down = stringResource(R.string.pippo_download_move_down)
                            buildList {
                                fun moveTo(target: Int): Boolean {
                                    if (dragging != null || latestOrder != order) return false
                                    onSave(order.moveRow(savedIndex, target))
                                    return true
                                }
                                if (savedIndex > 0) add(CustomAccessibilityAction(up) { moveTo(savedIndex - 1) })
                                if (savedIndex < order.lastIndex) add(CustomAccessibilityAction(down) { moveTo(savedIndex + 1) })
                            }
                        } else emptyList()
                        RowReorderHandle(
                            name = name(id),
                            actions = actions,
                            drag = Modifier.pointerInput(id, order, slotPx, dragFromHandle) {
                                fun start() {
                                    if (dragging != null || latestOrder != order) return
                                    dragPosition = savedIndex * slotPx
                                    preview = order
                                    dragging = id
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }

                                fun drag(change: PointerInputChange, dy: Float) {
                                    if (dragging != id) return
                                    change.consume()
                                    val list = preview ?: return
                                    val from = list.indexOf(id)
                                    dragPosition = (dragPosition + dy).coerceIn(0f, list.lastIndex * slotPx)
                                    val to = (dragPosition / slotPx).roundToInt()
                                    if (from != to) {
                                        preview = list.moveRow(from, to)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }

                                fun finish(save: Boolean) {
                                    if (dragging != id) return
                                    val updated = preview
                                    releasedPosition = dragPosition
                                    dragging = null
                                    preview = null
                                    if (save && updated != null && updated != order && latestOrder == order) {
                                        onSave(updated)
                                    }
                                }

                                if (dragFromHandle) {
                                    detectVerticalDragGestures(
                                        onDragStart = { start() },
                                        onDragEnd = { finish(save = true) },
                                        onDragCancel = { finish(save = false) },
                                        onVerticalDrag = ::drag,
                                    )
                                } else {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { start() },
                                        onDragEnd = { finish(save = true) },
                                        onDragCancel = { finish(save = false) },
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
