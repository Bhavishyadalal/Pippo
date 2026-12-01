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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.CrossfadePainter
import coil3.compose.asPainter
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
    var frame by remember(context, url, allowNetwork) { mutableStateOf<ArtworkFrame?>(null) }
    LaunchedEffect(context, url, large, allowNetwork, offline) {
        if (url == null || !allowNetwork) return@LaunchedEffect
        ArtworkLoader.display(context, url, large, allowNetwork) { image ->
            val previous = frame
            val pixels = maxOf(image.width, image.height)
            if (previous != null && previous.pixels >= pixels) return@display
            val next = image.asPainter(context, FilterQuality.Medium)
            val duration = if (previous == null) initialFadeMs else UpgradeFadeMs
            val painter = if (duration == 0) next else CrossfadePainter(
                start = previous?.still,
                end = next,
                contentScale = ContentScale.Crop,
                duration = duration.toLong().milliseconds,
                fadeStart = false,
            )
            frame = ArtworkFrame(next, painter, pixels)
        }
    }
    LaunchedEffect(frame) {
        val current = frame ?: return@LaunchedEffect
        if (current.still !== current.painter) {
            kotlinx.coroutines.delay(maxOf(initialFadeMs, UpgradeFadeMs).toLong())
            if (frame === current) frame = current.copy(painter = current.still)
        }
    }
    val painter = frame?.painter
    if (painter == null) {
        Spacer(modifier.background(Color(0xFF19191B)))
    } else {
        Image(painter, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    }
}

private data class ArtworkFrame(val still: Painter, val painter: Painter, val pixels: Int)
private const val UpgradeFadeMs = 180
