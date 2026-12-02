package com.bhavishyadalal.pippo.ui.screens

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bhavishyadalal.pippo.ui.utils.AppMotion
import kotlin.math.min
import kotlinx.coroutines.flow.collect

internal const val HomeAutographKey = "pippo_home_autograph"
private val autographCount get() = homeAutographDesigns.size
private val AutographFooterHeight = 96.dp
private val AutographArtworkWidth = 168.dp
private val AutographArtworkHeight = 64.dp

// One shuffled permutation per saved Home session. No repeat before all ten visits.
internal class HomeAutographRotation private constructor(
    private val order: List<Int>,
    startIndex: Int,
    wasVisited: Boolean,
    wasFinished: Boolean,
    restoredProgress: Float = 0f,
) {
    constructor() : this((0 until autographCount).shuffled(), 0, false, false)
    private var index by mutableIntStateOf(startIndex)
    val designIndex: Int get() = order[index]
    var visited by mutableStateOf(wasVisited)
        private set
    var finished by mutableStateOf(wasFinished)
        private set

    // Visibility is deliberately not saved: the new viewport must establish it again.
    var visible by mutableStateOf(false)
        private set
    // Main-owned progress is only sampled when creating the Animatable or saving state.
    // Avoid a second observable frame clock alongside Animatable.value.
    private var savedProgress = if (wasFinished) 1f else restoredProgress.coerceIn(0f, 1f)
    fun initialProgress(): Float = savedProgress
    fun rememberProgress(owner: Int, value: Float) {
        if (designIndex == owner) savedProgress = value.coerceIn(0f, 1f)
    }
    fun updateVisibility(value: Boolean) { visible = value }
    fun markVisited() { visited = true }
    fun markFinished() { savedProgress = 1f; finished = true }
    fun advance() {
        index = (index + 1) % order.size
        visited = false
        finished = false
        visible = false
        savedProgress = 0f
    }

    companion object {
        val Saver = listSaver<HomeAutographRotation, Int>(
            save = { listOf(it.index, if (it.visited) 1 else 0, if (it.finished) 1 else 0) +
                it.order + (it.savedProgress * 1000f).toInt().coerceIn(0, 1000) },
            restore = { saved ->
                // V16–V20.6 saved exactly three flags followed by the ten design indices.
                val order = saved.drop(3).take(autographCount)
                if (saved.size in (autographCount + 3)..(autographCount + 4) &&
                    order.sorted() == (0 until autographCount).toList() &&
                    saved[0] in order.indices
                ) HomeAutographRotation(
                    order, saved[0], saved[1] == 1, saved[2] == 1,
                    (saved.getOrNull(autographCount + 3) ?: 0).coerceIn(0, 1000) / 1000f,
                ) else HomeAutographRotation()
            },
        )
    }
}

private enum class AutographVisibility { Entered, Partial, Between, Above }

@Composable
internal fun FollowHomeAutographScroll(
    list: LazyListState,
    rotation: HomeAutographRotation,
    enabled: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(list, rotation, enabled, lifecycle) {
        if (!enabled) {
            rotation.updateVisibility(false)
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                snapshotFlow {
                    val layout = list.layoutInfo
                    val item = layout.visibleItemsInfo.firstOrNull { it.key == HomeAutographKey }
                    val visible = item?.let {
                        (minOf(it.offset + it.size, layout.viewportEndOffset - layout.afterContentPadding) -
                            maxOf(it.offset, layout.viewportStartOffset)).coerceAtLeast(0)
                    } ?: 0
                    when {
                        item != null && item.size > 0 && visible >= item.size * .60f -> AutographVisibility.Entered
                        item != null && item.size > 0 && visible >= item.size * .20f -> AutographVisibility.Partial
                        item == null && list.lastScrolledBackward -> AutographVisibility.Above
                        else -> AutographVisibility.Between
                    }
                }.collect { visibility ->
                    when (visibility) {
                        AutographVisibility.Entered -> {
                            rotation.markVisited()
                            rotation.updateVisibility(true)
                        }
                        AutographVisibility.Partial -> rotation.updateVisibility(rotation.visited)
                        AutographVisibility.Above -> {
                            rotation.updateVisibility(false)
                            if (rotation.visited) rotation.advance()
                        }
                        AutographVisibility.Between -> rotation.updateVisibility(false)
                    }
                }
            } finally {
                rotation.updateVisibility(false)
            }
        }
    }
}

private data class InkContour(val measure: PathMeasure, val length: Float)
private data class InkPart(
    val path: Path,
    val bounds: RectF,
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
    private val motion = design.motion
    private val bounds = RectF()
    private val parts: List<InkPart>
    private val metallic: LinearGradient
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = if (filled) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val nib = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke * .55f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = AndroidColor.WHITE
    }
    private val segment = Path()
    private val easing = CubicBezierEasing(.34f, .08f, .42f, 1f)
    val durationMillis: Int

    init {
        require(motion.partMillis.size == design.paths.size && motion.partMillis.all { it > 0 })
        require(!filled || design.glyphOffsets.size == design.paths.size)
        var next = 65f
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
            val duration = motion.partMillis[index].toFloat()
            val start = next
            next += duration * (1f - motion.overlap)
            InkPart(path, pathBounds, contours, contours.sumOf { it.length.toDouble() }.toFloat(), start, duration)
        }
        bounds.inset(-maxOf(stroke, 3f), -maxOf(stroke, 3f))
        metallic = LinearGradient(
            bounds.left, bounds.top, bounds.left + bounds.width() * .16f,
            maxOf(bounds.bottom, bounds.top + 1f), design.palette, null, Shader.TileMode.CLAMP,
        )
        ink.shader = metallic
        durationMillis = parts.maxOf { (it.start + it.duration).toInt() } + 85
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
                ink.alpha = 255
                if (raw >= 1f) {
                    canvas.drawPath(part.path, ink)
                } else if (filled) {
                    // Filled Chancery outlines have no pen centerline. Reveal the actual glyph
                    // with a progressive sweep, never trace its outer/inner contours as letters.
                    val edge = part.bounds.left - stroke +
                        (part.bounds.width() + 2f * stroke) * easing.transform(raw)
                    val clip = canvas.save()
                    try {
                        canvas.clipRect(part.bounds.left - stroke, part.bounds.top - stroke,
                            edge, part.bounds.bottom + stroke)
                        canvas.drawPath(part.path, ink)
                    } finally {
                        canvas.restoreToCount(clip)
                    }
                } else {
                    val end = part.length * easing.transform(raw)
                    drawRange(canvas, part, 0f, end, ink)
                    // A short satin highlight fades in and out at the moving tip, no idle loop.
                    val tipAlpha = minOf(1f, raw * 8f, (1f - raw) * 8f)
                    nib.alpha = (185f * tipAlpha).toInt()
                    drawRange(canvas, part, maxOf(0f, end - part.length * motion.tipFraction), end, nib)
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
        Box(Modifier.fillMaxWidth().height(AutographFooterHeight).padding(bottom = 4.dp), contentAlignment = Alignment.Center) {
            Text("Pippo", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                color = Color(0xFFE1E3E8), maxLines = 1)
        }
        return
    }
    val reducedMotion = AppMotion.durationScale.scaleFactor <= 0f
    val progress = remember(index) { Animatable(rotation.initialProgress()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(index, rotation.visited, rotation.visible, reducedMotion, lifecycle) {
        if (!rotation.visited || rotation.finished) return@LaunchedEffect
        if (reducedMotion) {
            progress.snapTo(1f)
            if (rotation.designIndex == index) rotation.markFinished()
            return@LaunchedEffect
        }
        if (!rotation.visible) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (progress.value < 1f) {
                progress.animateTo(
                    1f,
                    tween(
                        durationMillis = ((1f - progress.value) * prepared.durationMillis).toInt().coerceAtLeast(1),
                        easing = LinearEasing,
                    ),
                ) { rotation.rememberProgress(index, value) }
            }
            if (rotation.designIndex == index) rotation.markFinished()
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth().height(AutographFooterHeight).padding(bottom = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier.widthIn(max = AutographArtworkWidth).fillMaxWidth().height(AutographArtworkHeight)
                .padding(horizontal = 6.dp, vertical = 4.dp)
                .semantics { contentDescription = "Pippo" },
        ) {
            val fraction = if (reducedMotion || rotation.finished) 1f else progress.value
            drawIntoCanvas { canvas ->
                prepared.draw(canvas.nativeCanvas, size.width, size.height, fraction * prepared.durationMillis)
            }
        }
    }
}
