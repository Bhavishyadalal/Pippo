package com.mochyy.mochymusic.ui.screens.audiolab

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import kotlin.math.roundToInt

private val ArrowGap = 26.dp

private fun List<String>.moveProvider(from: Int, to: Int): List<String> =
    toMutableList().apply { add(to, removeAt(from)) }

@Composable
fun ProviderOrder(
    order: List<String>,
    name: (String) -> String,
    logo: (String) -> Int?,
    usable: (String) -> Boolean,
    onReorder: (List<String>) -> Unit,
    /** the small line under a provider's name */
    status: (String) -> String? = { null },
    onTap: (String) -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    // rows sit on fixed slots so they can slide; a big system font makes the slots taller
    val rowHeight = 68.dp + 26.dp * (density.fontScale - 1f).coerceAtLeast(0f)
    val slotPx = with(density) { (rowHeight + ArrowGap).toPx() }
    var dragOrder by remember(order, slotPx) { mutableStateOf<List<String>?>(null) }
    var dragging by remember(order, slotPx) { mutableStateOf<String?>(null) }
    var dragPosition by remember(order, slotPx) { mutableFloatStateOf(0f) }
    val items = dragOrder ?: order
    val latestOrder by rememberUpdatedState(order)
    val currentOnReorder by rememberUpdatedState(onReorder)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(30.dp))
            .background(Color(0xFF1A1A1C))
            .padding(12.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(rowHeight * items.size + ArrowGap * (items.size - 1).coerceAtLeast(0))) {
            // the arrows stay put between the slots; the rows move over them
            for (i in 0 until items.size - 1) {
                Canvas(
                    Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = rowHeight * (i + 1) + ArrowGap * i)
                        .size(width = 24.dp, height = ArrowGap),
                ) {
                    // the mock's chevron: this one hands on to the next
                    val c = Color.White.copy(alpha = 0.3f)
                    val stroke = 2.dp.toPx()
                    val cx = size.width / 2
                    val cy = size.height / 2
                    val half = 7.dp.toPx()
                    drawLine(c, Offset(cx - half, cy - half / 2), Offset(cx, cy + half / 2), stroke, StrokeCap.Round)
                    drawLine(c, Offset(cx + half, cy - half / 2), Offset(cx, cy + half / 2), stroke, StrokeCap.Round)
                }
            }
            items.forEachIndexed { index, id ->
                key(id) {
                    val isDragged = dragging == id
                    // one position per row: follows the finger while held, springs to its slot after
                    val y = remember { Animatable(index * slotPx) }
                    var releasedPosition by remember { mutableStateOf<Float?>(null) }
                    var menuOpen by remember { mutableStateOf(false) }
                    LaunchedEffect(isDragged, index, slotPx) {
                        if (!isDragged) {
                            releasedPosition?.let { y.snapTo(it) }
                            releasedPosition = null
                            y.animateTo(index * slotPx, spring(dampingRatio = 0.8f, stiffness = 500f))
                        }
                    }
                    val lift by animateFloatAsState(if (isDragged) 1f else 0f, spring(dampingRatio = 0.7f, stiffness = 600f), label = "lift")
                    val on = usable(id)
                    Row(
                        modifier = Modifier
                            .zIndex(if (isDragged) 1f else 0f)
                            .offset {
                                IntOffset(0, (if (isDragged) dragPosition else releasedPosition ?: y.value).roundToInt())
                            }
                            .graphicsLayer {
                                scaleX = 1f + 0.03f * lift
                                scaleY = 1f + 0.03f * lift
                            }
                            .fillMaxWidth()
                            .height(rowHeight)
                            .clip(RoundedCornerShape(22.dp))
                            .background(if (isDragged) Color(0xFF242428) else Color(0xFF111113))
                            .clickable { onTap(id) }
                            .padding(start = 16.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.graphicsLayer { alpha = if (on) 1f else 0.45f }) {
                            ProviderLogo(logo(id), size = 38, name = name(id))
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f).graphicsLayer { alpha = if (on) 1f else 0.5f }) {
                            Text(name(id), fontFamily = InterFontFamily, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White, maxLines = 1)
                            status(id)?.let {
                                Text(it, fontFamily = InterFontFamily, fontSize = 11.sp, color = LabColors.Secondary, maxLines = 1)
                            }
                        }
                        if (items.size > 1) {
                            val reorderLabel = stringResource(R.string.quality_reorder_provider, name(id))
                            Box {
                                Canvas(
                                    Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .semantics { contentDescription = reorderLabel }
                                        .clickable { menuOpen = true }
                                        .pointerInput(id, order, slotPx) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = {
                                                    val from = order.indexOf(id)
                                                    dragPosition = from * slotPx
                                                    dragOrder = order
                                                    dragging = id
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                                onDrag = { change, amount ->
                                                    change.consume()
                                                    val list = dragOrder ?: return@detectDragGesturesAfterLongPress
                                                    val from = list.indexOf(id)
                                                    dragPosition = (dragPosition + amount.y)
                                                        .coerceIn(0f, list.lastIndex * slotPx)
                                                    val to = (dragPosition / slotPx).roundToInt()
                                                    if (to != from) {
                                                        dragOrder = list.moveProvider(from, to)
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    }
                                                },
                                                onDragEnd = {
                                                    val updated = dragOrder
                                                    releasedPosition = dragPosition
                                                    dragging = null
                                                    if (updated != null && updated != order && latestOrder == order) {
                                                        // Keep the preview in place until the saved order reaches the page.
                                                        currentOnReorder(updated)
                                                    } else {
                                                        dragOrder = null
                                                    }
                                                },
                                                onDragCancel = {
                                                    if (dragging == id) releasedPosition = dragPosition
                                                    dragging = null
                                                    dragOrder = null
                                                },
                                            )
                                        },
                                ) {
                                    val half = 12.dp.toPx()
                                    val centerX = size.width / 2
                                    val centerY = size.height / 2
                                    val gap = 4.dp.toPx()
                                    val stroke = 2.dp.toPx()
                                    drawLine(Color.White, Offset(centerX - half, centerY - gap), Offset(centerX + half, centerY - gap), stroke, StrokeCap.Round)
                                    drawLine(Color.White, Offset(centerX - half, centerY + gap), Offset(centerX + half, centerY + gap), stroke, StrokeCap.Round)
                                }
                                val savedIndex = order.indexOf(id)
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.quality_move_provider_up)) },
                                        enabled = savedIndex > 0,
                                        onClick = {
                                            menuOpen = false
                                            onReorder(order.moveProvider(savedIndex, savedIndex - 1))
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.quality_move_provider_down)) },
                                        enabled = savedIndex < order.lastIndex,
                                        onClick = {
                                            menuOpen = false
                                            onReorder(order.moveProvider(savedIndex, savedIndex + 1))
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
