package com.mochyy.mochymusic.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mochyy.mochymusic.R
import kotlin.math.roundToInt

@Composable
internal fun ReorderableRows(
    order: List<String>,
    rowHeight: Dp,
    rowGap: Dp,
    name: (String) -> String,
    onReorder: (List<String>) -> Unit,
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
                        RowReorderHandle(
                            name = name(id),
                            canMoveUp = savedIndex > 0,
                            canMoveDown = savedIndex < order.lastIndex,
                            onMove = { amount ->
                                if (dragging == null && latestOrder == order) {
                                    onSave(order.moveRow(savedIndex, savedIndex + amount))
                                }
                            },
                            drag = Modifier.pointerInput(id, order, slotPx) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = {
                                        if (dragging == null && latestOrder == order) {
                                            dragPosition = savedIndex * slotPx
                                            preview = order
                                            dragging = id
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                    },
                                    onDrag = { change, amount ->
                                        if (dragging != id) return@detectDragGesturesAfterLongPress
                                        change.consume()
                                        val list = preview ?: return@detectDragGesturesAfterLongPress
                                        val from = list.indexOf(id)
                                        dragPosition = (dragPosition + amount.y).coerceIn(0f, list.lastIndex * slotPx)
                                        val to = (dragPosition / slotPx).roundToInt()
                                        if (from != to) {
                                            preview = list.moveRow(from, to)
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    },
                                    onDragEnd = {
                                        if (dragging == id) {
                                            val updated = preview
                                            releasedPosition = dragPosition
                                            dragging = null
                                            preview = null
                                            if (updated != null && updated != order && latestOrder == order) onSave(updated)
                                        }
                                    },
                                    onDragCancel = {
                                        if (dragging == id) {
                                            releasedPosition = dragPosition
                                            dragging = null
                                            preview = null
                                        }
                                    },
                                )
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
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMove: (Int) -> Unit,
    drag: Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val label = stringResource(R.string.quality_reorder_provider, name)
    Box {
        Canvas(
            Modifier.size(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .semantics { contentDescription = label }
                .clickable { menuOpen = true }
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
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.quality_move_provider_up)) },
                enabled = canMoveUp,
                onClick = {
                    menuOpen = false
                    onMove(-1)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.quality_move_provider_down)) },
                enabled = canMoveDown,
                onClick = {
                    menuOpen = false
                    onMove(1)
                },
            )
        }
    }
}

private fun List<String>.moveRow(from: Int, to: Int): List<String> =
    toMutableList().apply { add(to, removeAt(from)) }
