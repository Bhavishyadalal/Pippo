package com.mochyy.mochymusic.ui.brand

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import com.mochyy.mochymusic.utils.AppIcons
import com.mochyy.mochymusic.utils.BrandBadgeCornerPercent

/** Selected bundled icon, framed identically to the custom launch flight. */
@Composable
fun PippoAppBadge(modifier: Modifier = Modifier) {
    val icon = AppIcons.rememberCurrent()
    val background = icon.background?.let { colorResource(it) } ?: Color.Black
    val scale = icon.brandForegroundScale
    Box(
        modifier.clip(RoundedCornerShape(BrandBadgeCornerPercent)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        // Bundled bitmap resources need no asynchronous request or tiny decode followed by upscale.
        Image(
            painter = painterResource(icon.foreground),
            contentDescription = "Pippo",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(scale.coerceAtMost(1f)).graphicsLayer {
                val overscan = scale.coerceAtLeast(1f)
                scaleX = overscan
                scaleY = overscan
            },
        )
    }
}
