package com.bhavishyadalal.pippo.ui.screens.update

import android.graphics.Canvas as AndroidCanvas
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.tan

private const val CompletedHoldMillis = 1500L
private const val ExitInkMillis = 180
private val WriteEase = CubicBezierEasing(.33f, .06f, .45f, 1f)
private val InkExitEase = CubicBezierEasing(.4f, 0f, .2f, 1f)

private data class CreditContour(val measure: PathMeasure, val length: Float)
private data class PreparedCreditPart(
    val path: Path,
    val translateX: Float,
    val paint: Paint,
    val contours: List<CreditContour>,
    val length: Float,
    val startMillis: Float,
    val durationMillis: Float,
)

// All paths and metallic paints are prepared once per Credits composition.
// Keep each path's individual weight and the approved scale/skew transform.
private class PreparedCreditSignature(design: CreditSignatureDesign) {
    private val bounds = RectF()
    private val skewX = tan(Math.toRadians(design.skewDegrees.toDouble())).toFloat()
    private val scaleX = design.scaleX
    private val scaleY = design.scaleY
    private val segment = Path()
    private val parts: List<PreparedCreditPart>
    val durationMillis: Int

    init {
        val group = Matrix().apply {
            setValues(floatArrayOf(scaleX, scaleX * skewX, 0f, 0f, scaleY, 0f, 0f, 0f, 1f))
        }
        val raw = design.paths.map { spec ->
            val path = PathParser().parsePathString(spec.data).toPath().asAndroidPath()
            val pathBounds = RectF()
            path.computeBounds(pathBounds, true)
            val paintedBounds = RectF(pathBounds).apply {
                inset(-spec.weight / 2f, -spec.weight / 2f)
                offset(spec.translateX, 0f)
            }
            group.mapRect(paintedBounds)
            bounds.union(paintedBounds)
            val contours = mutableListOf<CreditContour>()
            val measure = PathMeasure(path, false)
            do {
                val length = measure.length
                if (length > 0f) {
                    val contour = Path()
                    if (measure.getSegment(0f, length, contour, true)) {
                        val owned = PathMeasure(contour, false)
                        if (owned.length > 0f) contours.add(CreditContour(owned, owned.length))
                    }
                }
            } while (measure.nextContour())
            val length = contours.sumOf { it.length.toDouble() }.toFloat()
            require(length > 0f)
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = spec.weight
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                // Approximate the SVG's per-path object-bounds metallic gradient natively.
                shader = LinearGradient(
                    pathBounds.left, pathBounds.top,
                    pathBounds.left + pathBounds.width().coerceAtLeast(1f) * .12f,
                    pathBounds.top + pathBounds.height().coerceAtLeast(1f),
                    design.colors, floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP,
                )
            }
            PreparedCreditPart(path, spec.translateX, ink, contours, length, 0f, 0f)
        }
        require(raw.isNotEmpty() && bounds.width() > 0f && bounds.height() > 0f)
        bounds.inset(-5f, -5f)
        // Match the prototype's length-proportional pen cadence, including short dots
        // and final flourishes. Allow slight overlap rather than hard letter wipes.
        val totalLength = raw.sumOf { it.length.coerceAtLeast(15f).toDouble() }.toFloat()
        var start = 100f
        parts = raw.map { part ->
            val duration = (design.durationMillis * part.length.coerceAtLeast(15f) / totalLength).coerceAtLeast(85f)
            part.copy(startMillis = start, durationMillis = duration).also {
                start += duration * .94f
            }
        }
        durationMillis = parts.maxOf { (it.startMillis + it.durationMillis).toInt() + 1 }
    }

    fun draw(canvas: AndroidCanvas, width: Float, height: Float, progress: Float, opacity: Float) {
        if (width <= 0f || height <= 0f || opacity <= 0f) return
        val fit = minOf(width / bounds.width(), height / bounds.height())
        val saved = canvas.save()
        try {
            canvas.translate((width - bounds.width() * fit) / 2f, (height - bounds.height() * fit) / 2f)
            canvas.scale(fit, fit)
            canvas.translate(-bounds.left, -bounds.top)
            canvas.scale(scaleX, scaleY)
            canvas.skew(skewX, 0f)
            val elapsed = progress * durationMillis
            for (part in parts) {
                val fraction = ((elapsed - part.startMillis) / part.durationMillis).coerceIn(0f, 1f)
                if (fraction <= 0f) continue
                val partSave = canvas.save()
                try {
                    canvas.translate(part.translateX, 0f)
                    part.paint.alpha = (opacity.coerceIn(0f, 1f) * 255f).toInt()
                    if (fraction >= 1f || progress >= 1f) {
                        canvas.drawPath(part.path, part.paint)
                    } else {
                        var remaining = part.length * WriteEase.transform(fraction)
                        segment.reset()
                        for (contour in part.contours) {
                            if (remaining <= 0f) break
                            contour.measure.getSegment(0f, minOf(remaining, contour.length), segment, true)
                            remaining -= contour.length
                        }
                        canvas.drawPath(segment, part.paint)
                    }
                } finally {
                    canvas.restoreToCount(partSave)
                }
            }
        } finally {
            canvas.restoreToCount(saved)
        }
    }
}

// Replace the index and both animation states together. Lifecycle cancellation
// cannot leave the next signature paired with the previous zero-opacity state.
private class SignatureCycle(val index: Int) {
    val progress = Animatable(0f)
    val opacity = Animatable(1f)
}

@Composable
internal fun MonumentSignature(
    ready: Boolean,
    enabled: Boolean,
    reducedMotion: Boolean,
    compact: Boolean,
) {
    val prepared = remember {
        creditSignatureDesigns.mapNotNull { design ->
            try {
                PreparedCreditSignature(design)
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Could not prepare Credits signature %s", design.name)
                null
            }
        }
    }
    val slotHeight = if (compact) 82.dp else 118.dp
    Box(
        Modifier.fillMaxWidth().height(slotHeight).padding(top = 4.dp, bottom = 8.dp)
            .clearAndSetSemantics { }, // Decorative repetition of the existing accessible name heading.
        contentAlignment = Alignment.Center,
    ) {
        if (prepared.isEmpty()) {
            if (ready) Text("Bhavishya", color = Color(0xFFE6E2DD), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        } else {
            var cycle by remember { mutableStateOf(SignatureCycle(0)) }
            val lifecycle = LocalLifecycleOwner.current.lifecycle

            LaunchedEffect(ready, enabled, reducedMotion, lifecycle, prepared) {
                if (!enabled || !ready) return@LaunchedEffect
                if (reducedMotion || prepared.size == 1) {
                    cycle.progress.snapTo(1f)
                    cycle.opacity.snapTo(1f)
                    return@LaunchedEffect
                }
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (isActive) {
                        val current = cycle
                        val design = prepared[current.index]
                        val progress = current.progress
                        val opacity = current.opacity
                        if (progress.value < 1f) {
                            progress.animateTo(
                                1f,
                                tween(
                                    ((1f - progress.value) * design.durationMillis).toInt().coerceAtLeast(1),
                                    easing = LinearEasing,
                                ),
                            )
                        }
                        // Hold the complete signature for real wall-clock time,
                        // independent of the global animation speed preference.
                        if (opacity.value >= 1f) delay(CompletedHoldMillis)
                        if (opacity.value > 0f) opacity.animateTo(
                            0f, tween((opacity.value * ExitInkMillis).toInt().coerceAtLeast(1), easing = InkExitEase),
                        )
                        cycle = SignatureCycle((current.index + 1) % prepared.size)
                    }
                }
            }

            Canvas(
                Modifier.widthIn(max = if (compact) 204.dp else 232.dp)
                    .fillMaxWidth().height(if (compact) 60.dp else 82.dp)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                if (ready) {
                    drawIntoCanvas { canvas ->
                        val current = cycle
                        prepared[current.index].draw(
                            canvas.nativeCanvas, size.width, size.height,
                            if (reducedMotion || prepared.size == 1) 1f else current.progress.value,
                            if (reducedMotion || prepared.size == 1) 1f else current.opacity.value,
                        )
                    }
                }
            }
        }
    }
}
