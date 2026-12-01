package com.mochyy.mochymusic.ui.screens

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mochyy.mochymusic.ui.utils.AppMotion
import kotlin.math.min
import kotlinx.coroutines.flow.collect

internal const val HomeAutographKey = "pippo_home_autograph"
private val autographCount get() = homeAutographDesigns.size

// One shuffled permutation per saved Home session. No repeat before all ten visits.
internal class HomeAutographRotation private constructor(
    private val order: List<Int>,
    startIndex: Int,
    wasVisited: Boolean,
    wasFinished: Boolean,
) {
    constructor() : this((0 until autographCount).shuffled(), 0, false, false)
    private var index by mutableIntStateOf(startIndex)
    val designIndex: Int get() = order[index]
    var visited by mutableStateOf(wasVisited)
        private set
    var finished by mutableStateOf(wasFinished)
        private set

    fun markVisited() { visited = true }
    fun markFinished() { finished = true }
    fun advance() {
        index = (index + 1) % order.size
        visited = false
        finished = false
    }

    companion object {
        val Saver = listSaver<HomeAutographRotation, Int>(
            save = { listOf(it.index, if (it.visited) 1 else 0, if (it.finished) 1 else 0) + it.order },
            restore = { saved ->
                val order = saved.drop(3)
                if (saved.size == autographCount + 3 &&
                    order.sorted() == (0 until autographCount).toList() &&
                    saved[0] in order.indices
                ) HomeAutographRotation(order, saved[0], saved[1] == 1, saved[2] == 1)
                else HomeAutographRotation()
            },
        )
    }
}

private enum class AutographVisibility { Entered, Between, Above }

@Composable
internal fun FollowHomeAutographScroll(
    list: LazyListState,
    rotation: HomeAutographRotation,
    enabled: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(list, rotation, enabled, lifecycle) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val layout = list.layoutInfo
                val item = layout.visibleItemsInfo.firstOrNull { it.key == HomeAutographKey }
                val visible = item?.let {
                    (minOf(it.offset + it.size, layout.viewportEndOffset - layout.afterContentPadding) -
                        maxOf(it.offset, layout.viewportStartOffset)).coerceAtLeast(0)
                } ?: 0
                when {
                    item != null && item.size > 0 && visible >= item.size * .60f -> AutographVisibility.Entered
                    item == null && list.lastScrolledBackward -> AutographVisibility.Above
                    else -> AutographVisibility.Between
                }
            }.collect { visibility ->
                when (visibility) {
                    AutographVisibility.Entered -> rotation.markVisited()
                    AutographVisibility.Above -> if (rotation.visited) rotation.advance()
                    AutographVisibility.Between -> Unit
                }
            }
        }
    }
}

private data class InkContour(val measure: PathMeasure, val length: Float)
private data class InkPart(
    val path: Path,
    val contours: List<InkContour>,
    val length: Float,
    val start: Float,
    val duration: Float,
)

// Vector geometry and paints are prepared once per visible design, not per frame.
// The filled Chancery glyphs retain their actual contours and counters.
private class PreparedAutograph(design: AutographDesign) {
    private val filled = design.glyphOffsets.isNotEmpty()
    private val stroke = design.weight
    private val bounds = RectF()
    private val parts: List<InkPart>
    private val metallic: LinearGradient
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val nib = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke * .74f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = AndroidColor.WHITE
    }
    private val segment = Path()
    private val easing = CubicBezierEasing(.35f, .1f, .55f, 1f)
    val durationMillis: Int

    init {
        var next = 100f
        parts = design.paths.mapIndexed { index, data ->
            val path = PathParser().parsePathString(data).toPath().asAndroidPath()
            if (filled) {
                val scale = .134259f
                path.transform(Matrix().apply {
                    setScale(scale, -scale)
                    postTranslate(35.940f + design.glyphOffsets[index] * scale, 104.704f)
                })
            }
            val pathBounds = RectF()
            path.computeBounds(pathBounds, true)
            if (index == 0) bounds.set(pathBounds) else bounds.union(pathBounds)
            val contours = mutableListOf<InkContour>()
            if (!filled) {
                val all = PathMeasure(path, false)
                do {
                    val length = all.length
                    if (length > 0f) {
                        val contour = Path()
                        if (all.getSegment(0f, length, contour, true)) {
                            val measure = PathMeasure(contour, false)
                            if (measure.length > 0f) contours.add(InkContour(measure, measure.length))
                        }
                    }
                } while (all.nextContour())
            }
            val duration = if (filled) 420f else when (index) {
                0 -> 650f
                design.paths.lastIndex -> 360f
                else -> 420f
            }
            val start = if (filled) index * 280f else next
            next += duration * .84f
            InkPart(path, contours, contours.sumOf { it.length.toDouble() }.toFloat(), start, duration)
        }
        bounds.inset(-maxOf(stroke, 3f), -maxOf(stroke, 3f))
        metallic = LinearGradient(
            bounds.left, bounds.top, bounds.left + bounds.width() * .10f,
            maxOf(bounds.bottom, bounds.top + 1f), design.palette, null, Shader.TileMode.CLAMP,
        )
        ink.shader = metallic
        durationMillis = parts.maxOf { (it.start + it.duration).toInt() } + 100
    }

    private fun drawRange(canvas: AndroidCanvas, part: InkPart, from: Float, to: Float, paint: Paint) {
        var offset = 0f
        segment.reset()
        for (contour in part.contours) {
            val start = (from - offset).coerceIn(0f, contour.length)
            val end = (to - offset).coerceIn(0f, contour.length)
            if (end > start) contour.measure.getSegment(start, end, segment, true)
            offset += contour.length
        }
        canvas.drawPath(segment, paint)
    }

    fun draw(canvas: AndroidCanvas, width: Float, height: Float, millis: Float) {
        if (width <= 0f || height <= 0f || bounds.width() <= 0f || bounds.height() <= 0f) return
        val scale = min(width / bounds.width(), height / bounds.height())
        val saved = canvas.save()
        try {
            canvas.translate((width - bounds.width() * scale) / 2f, (height - bounds.height() * scale) / 2f)
            canvas.scale(scale, scale)
            canvas.translate(-bounds.left, -bounds.top)
            for (part in parts) {
                val raw = ((millis - part.start) / part.duration).coerceIn(0f, 1f)
                if (raw <= 0f) continue
                if (filled) {
                    ink.alpha = (255 * easing.transform(raw)).toInt()
                    canvas.drawPath(part.path, ink)
                } else {
                    ink.alpha = 255
                    if (raw >= 1f) {
                        canvas.drawPath(part.path, ink)
                    } else {
                        val end = part.length * easing.transform(raw)
                        drawRange(canvas, part, 0f, end, ink)
                        // A short bright pen tip follows the same drawn geometry.
                        drawRange(canvas, part, maxOf(0f, end - part.length * .035f), end, nib)
                    }
                }
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}

@Composable
internal fun HomeAutographFooter(rotation: HomeAutographRotation) {
    val index = rotation.designIndex
    val prepared = remember(index) {
        try {
            PreparedAutograph(homeAutographDesigns[index])
        } catch (error: Exception) {
            timber.log.Timber.w(error, "Could not prepare Home signature")
            null
        }
    }
    if (prepared == null) {
        // Fixed artwork should never be able to crash Home if a renderer rejects a path.
        Box(Modifier.fillMaxWidth().height(112.dp), contentAlignment = Alignment.Center) {
            Text("Pippo", style = MaterialTheme.typography.headlineMedium, color = Color(0xFFD6D8DE))
        }
        return
    }
    val reducedMotion = AppMotion.durationScale.scaleFactor <= 0f
    val progress = remember(index) { Animatable(if (rotation.finished) 1f else 0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(index, rotation.visited, reducedMotion, lifecycle) {
        if (!rotation.visited) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (reducedMotion || rotation.finished) progress.snapTo(1f)
            else if (progress.value < 1f) {
                progress.animateTo(
                    1f,
                    tween(
                        durationMillis = ((1f - progress.value) * prepared.durationMillis).toInt().coerceAtLeast(1),
                        easing = LinearEasing,
                    ),
                )
            }
            if (rotation.designIndex == index) rotation.markFinished()
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth().height(112.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier.widthIn(max = 212.dp).fillMaxWidth().height(80.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .semantics { contentDescription = "Pippo" },
        ) {
            val fraction = if (reducedMotion) 1f else progress.value
            drawIntoCanvas { canvas ->
                prepared.draw(canvas.nativeCanvas, size.width, size.height, fraction * prepared.durationMillis)
            }
        }
    }
}
