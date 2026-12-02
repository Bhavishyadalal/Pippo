package com.bhavishyadalal.pippo.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.CrossfadePainter
import coil3.compose.asPainter
import com.bhavishyadalal.pippo.ui.utils.AppMotion
import com.bhavishyadalal.pippo.utils.ArtworkLoader
import com.bhavishyadalal.pippo.utils.OfflineMode
import kotlin.time.Duration.Companion.milliseconds

internal val LocalArtworkNetworkAllowed = staticCompositionLocalOf { true }

@Composable
internal fun AdaptiveArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    large: Boolean = true,
    initialFadeMs: Int = 300,
) {
    val context = LocalContext.current
    val allowNetwork = LocalArtworkNetworkAllowed.current
    val offline by OfflineMode.changes.collectAsState()
    val motionScale = AppMotion.durationScale.scaleFactor
    val currentMotionScale by rememberUpdatedState(motionScale)
    val currentInitialFade by rememberUpdatedState(initialFadeMs)
    var frame by remember(context, url) { mutableStateOf<ArtworkFrame?>(null) }
    LaunchedEffect(context, url, large, allowNetwork, offline) {
        if (url == null || !allowNetwork) return@LaunchedEffect
        ArtworkLoader.display(context, url, large, allowNetwork) { image ->
            val previous = frame
            val pixels = maxOf(image.width, image.height)
            if (previous != null && previous.pixels >= pixels) return@display
            val next = image.asPainter(context, FilterQuality.Medium)
            // Coil's painter has its own real-time clock; unlike Compose animations it
            // does not inherit the recomposer's MotionDurationScale automatically.
            val nominal = if (previous == null) currentInitialFade else UpgradeFadeMs
            val duration = (nominal.coerceAtLeast(0) * currentMotionScale).toInt().coerceIn(0, 3000)
            val painter = if (duration == 0) next else CrossfadePainter(
                start = previous?.still,
                end = next,
                contentScale = ContentScale.Crop,
                duration = duration.toLong().milliseconds,
                fadeStart = false,
            )
            frame = ArtworkFrame(next, painter, pixels, duration)
        }
    }
    LaunchedEffect(frame, motionScale == 0f) {
        val current = frame ?: return@LaunchedEffect
        if (current.still !== current.painter) {
            if (motionScale > 0f) kotlinx.coroutines.delay(current.fadeMillis.toLong())
            if (frame === current) frame = current.copy(painter = current.still)
        }
    }
    val painter = frame?.let { if (motionScale == 0f) it.still else it.painter }
    if (painter == null) {
        Spacer(modifier.background(Color(0xFF19191B)))
    } else {
        Image(painter, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    }
}

private data class ArtworkFrame(val still: Painter, val painter: Painter, val pixels: Int, val fadeMillis: Int)
private const val UpgradeFadeMs = 180
