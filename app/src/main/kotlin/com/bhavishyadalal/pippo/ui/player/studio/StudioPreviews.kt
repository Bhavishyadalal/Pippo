package com.bhavishyadalal.pippo.ui.player.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.bhavishyadalal.pippo.LocalPlayerConnection
import com.bhavishyadalal.pippo.constants.DefaultPlayerCoverStyle
import com.bhavishyadalal.pippo.constants.PlayerBackgroundStyle
import com.bhavishyadalal.pippo.constants.PlayerBackgroundStyleKey
import com.bhavishyadalal.pippo.constants.PlayerBottomBarStyle
import com.bhavishyadalal.pippo.constants.PlayerBottomBarStyleKey
import com.bhavishyadalal.pippo.constants.PlayerCoverStyle
import com.bhavishyadalal.pippo.constants.ArtworkFrameBackgroundStyleKey
import com.bhavishyadalal.pippo.constants.ArtworkFrameCoverStyleKey
import com.bhavishyadalal.pippo.constants.PlayerCoverStyleKey
import com.bhavishyadalal.pippo.constants.FlagshipBackgroundStyleKey
import com.bhavishyadalal.pippo.constants.FlagshipBottomBarStyleKey
import com.bhavishyadalal.pippo.constants.FlagshipTransportLayout
import com.bhavishyadalal.pippo.constants.FlagshipTransportLayoutKey
import com.bhavishyadalal.pippo.ui.player.flagship.AmbientBackdrop
import com.bhavishyadalal.pippo.ui.player.flagship.FlagshipBottomBar
import com.bhavishyadalal.pippo.ui.player.flagship.FlagshipTransportRow
import com.bhavishyadalal.pippo.ui.player.flagship.FollowPicture
import com.bhavishyadalal.pippo.ui.player.flagship.rememberAmbientColors
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import com.bhavishyadalal.pippo.ui.player.PlayerProgressSlider
import com.bhavishyadalal.pippo.ui.player.PlayerTransportRow
import com.bhavishyadalal.pippo.ui.player.PlayerVolumeBar
import com.bhavishyadalal.pippo.ui.player.PlayerVolumeLine
import com.bhavishyadalal.pippo.ui.player.StudioSessionArtHeight
import com.bhavishyadalal.pippo.ui.player.StudioSessionHeader
import com.bhavishyadalal.pippo.ui.player.StudioSessionTopClearance
import com.bhavishyadalal.pippo.ui.player.StudioSessionVolumeMinHeight
import com.bhavishyadalal.pippo.ui.player.FlagshipCardLook
import com.bhavishyadalal.pippo.ui.player.SongInfoRow
import com.bhavishyadalal.pippo.ui.player.customize.dimPlayerArtworkBackground
import com.bhavishyadalal.pippo.ui.player.customize.playerArtworkBackgroundStrength
import com.bhavishyadalal.pippo.ui.player.customize.playerArtworkOverlayStrength
import com.bhavishyadalal.pippo.ui.player.customize.DiscCoverStack
import com.bhavishyadalal.pippo.ui.player.customize.PlayerBackgroundPreview
import com.bhavishyadalal.pippo.ui.player.customize.coverArtBox
import com.bhavishyadalal.pippo.ui.player.customize.isDisc
import com.bhavishyadalal.pippo.ui.player.models.TrackInfo
import com.bhavishyadalal.pippo.ui.utils.resize
import com.bhavishyadalal.pippo.utils.rememberEnumPreference
import com.bhavishyadalal.pippo.ui.utils.stableStatusBars
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import com.bhavishyadalal.pippo.constants.ShowPlayerBottomCardKey
import com.bhavishyadalal.pippo.ui.component.GlassState
import com.bhavishyadalal.pippo.ui.player.ClassicCardLook
import com.bhavishyadalal.pippo.ui.player.ControlsDrawShift
import com.bhavishyadalal.pippo.ui.player.PlayerDeckHeight
import com.bhavishyadalal.pippo.ui.player.PlayerDeckPreview
import com.bhavishyadalal.pippo.ui.player.PlayerVolumeBarHeight
import com.bhavishyadalal.pippo.ui.player.SeamBlur
import com.bhavishyadalal.pippo.ui.player.SeekBarLift
import com.bhavishyadalal.pippo.ui.player.TransportGapAboveRow
import com.bhavishyadalal.pippo.ui.player.info.PlayerProviderMark
import com.bhavishyadalal.pippo.ui.player.TurntableControls
import com.bhavishyadalal.pippo.ui.player.TurntableControlsLift
import com.bhavishyadalal.pippo.ui.player.flagship.FlagshipBarHeight
import com.bhavishyadalal.pippo.ui.player.flagship.flagshipBarFootprint
import com.bhavishyadalal.pippo.ui.player.playerVolumeBarFootprint
import com.bhavishyadalal.pippo.utils.rememberPreference

/** swallows every touch, so a preview shows its content without playing it */
internal fun Modifier.inert(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

/** the cover as [style] draws it, filling its box: the same art the player shows */
@Composable
internal fun CoverArt(
    style: PlayerCoverStyle,
    trackInfo: TrackInfo,
    isPlaying: Boolean,
    queueIndex: Int,
    modifier: Modifier = Modifier,
    // the edge-to-edge cover fading its own bottom out, as the player does with blur off
    fadeBottom: Boolean = false,
) {
    if (style.isDisc) {
        DiscCoverStack(
            style = style,
            artworkUrl = trackInfo.thumbnailUrl,
            mediaId = trackInfo.mediaId,
            isPlaying = isPlaying,
            spinActive = true,
            editMode = true,
            modifier = modifier.fillMaxSize(),
        )
        return
    }
    val url = trackInfo.thumbnailUrl ?: return
    AsyncImage(
        model = ImageRequest.Builder(LocalContext.current)
            .data(url.resize(1200, 1200))
            .crossfade(200)
            .build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .fillMaxSize()
            .then(if (style == PlayerCoverStyle.SQUARED) Modifier.clip(RoundedCornerShape(22.dp)) else Modifier)
            .then(if (fadeBottom) Modifier.bottomEdgeFade() else Modifier),
    )
}

// how much of the cover, from its bottom up, fades out without blur: the player's own share
private const val EdgeFadeShare = 0.3f

// the no-blur player's bottom fade, eased so it has no visible start or end; a card's picture holds still, so the layer is drawn once
private fun Modifier.bottomEdgeFade(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val steps = 8
        val stops = Array(steps + 1) { i ->
            val t = i / steps.toFloat()
            val eased = t * t * (3f - 2f * t)
            t to Color.Black.copy(alpha = 1f - eased)
        }
        val mask = Brush.verticalGradient(*stops, startY = size.height * (1f - EdgeFadeShare), endY = size.height)
        onDrawWithContent {
            drawContent()
            drawRect(mask, blendMode = BlendMode.DstIn)
        }
    }

/**
 * The flagship player put together from its real parts - its background, the cover in the cover
 * style it's set to, the title row, the seek bar, the transport and the card - for its selector
 * card when another style is the live one. Laid out with the live player's own sums, in its
 * no-blur look, since a card can't blur the live player under it.
 */
@Composable
internal fun FlagshipPreview(
    modifier: Modifier = Modifier,
    /** the Turntable: the flagship around a record player, its arm for the seek bar */
    turntable: Boolean = false,
    // the new flagship: its own background and bar, its buttons, the cover melting into its colours
    flagship: Boolean = false,
    artworkFrame: Boolean = false,
    studioSession: Boolean = false,
) {
    val connection = LocalPlayerConnection.current ?: return
    val track by connection.uiState.trackInfo.collectAsState()
    val transport by connection.uiState.transportState.collectAsState()
    val queue by connection.uiState.queueState.collectAsState()
    val flagshipCover by rememberEnumPreference(PlayerCoverStyleKey, DefaultPlayerCoverStyle)
    val frameCover by rememberEnumPreference(ArtworkFrameCoverStyleKey, PlayerCoverStyle.SQUARED)
    val frameBackground by rememberEnumPreference(ArtworkFrameBackgroundStyleKey, PlayerBackgroundStyle.COVER_GRADIENT)
    val coverStyle = when {
        turntable -> PlayerCoverStyle.TURNTABLE
        studioSession -> PlayerCoverStyle.SQUARED
        artworkFrame -> frameCover
        else -> flagshipCover
    }
    val savedBackground by rememberEnumPreference(
        if (flagship) FlagshipBackgroundStyleKey else PlayerBackgroundStyleKey,
        if (flagship) PlayerBackgroundStyle.AMBIENT else PlayerBackgroundStyle.COVER_GRADIENT,
    )
    val artworkStrength = playerArtworkBackgroundStrength()
    val artworkOverlay = playerArtworkOverlayStrength(artworkStrength)
    val backgroundStyle = when {
        studioSession -> PlayerBackgroundStyle.COVER_GRADIENT
        artworkFrame -> frameBackground
        else -> savedBackground
    }
    // the Turntable is built on the new flagship, so it shares the new bottom bar, as on the live player
    val newBottomBar = flagship || turntable
    val barStyle by rememberEnumPreference(
        if (newBottomBar) FlagshipBottomBarStyleKey else PlayerBottomBarStyleKey,
        PlayerBottomBarStyle.FLAT,
    )
    val (showBottomCard) = rememberPreference(ShowPlayerBottomCardKey, defaultValue = true)
    val transportLayout by rememberEnumPreference(FlagshipTransportLayoutKey, FlagshipTransportLayout.THREE)
    val ambient = rememberAmbientColors()
    if (flagship && artworkStrength > 0f) FollowPicture(ambient, track.thumbnailUrl)
    val statusTop = WindowInsets.stableStatusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val edgeToEdge = coverStyle == PlayerCoverStyle.EDGE_TO_EDGE
    val showVolumeBar = barStyle != PlayerBottomBarStyle.STACK
    val useFlagshipBar = newBottomBar || barStyle == PlayerBottomBarStyle.FLAT
    val showDeck = showBottomCard && barStyle == PlayerBottomBarStyle.STACK
    BoxWithConstraints(modifier = modifier.fillMaxSize().inert()) {
        val backdropWidth = maxWidth
        val backdropHeight = maxHeight
        Box(Modifier.fillMaxSize().dimPlayerArtworkBackground(artworkStrength)) {
            if (artworkStrength > 0f) {
                if (flagship && backgroundStyle == PlayerBackgroundStyle.AMBIENT) {
                    // Hold still in the selector preview.
                    AmbientBackdrop(colors = ambient, time = { 0f }, modifier = Modifier.fillMaxSize())
                } else {
                    PlayerBackgroundPreview(
                        style = backgroundStyle,
                        thumbnailUrl = track.thumbnailUrl,
                        width = backdropWidth,
                        height = backdropHeight,
                        animate = false,
                        warp = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val artHeight = if (studioSession) maxHeight * StudioSessionArtHeight else maxHeight
        val artTop = statusTop + if (studioSession) StudioSessionTopClearance else 0.dp
        val box = coverArtBox(coverStyle, maxWidth, artHeight, artTop)
        if (studioSession) StudioSessionHeader(Modifier.align(Alignment.TopCenter).padding(top = statusTop + 26.dp))
        Box(
            modifier = Modifier
                .offset(box.x, box.y)
                .size(box.width, box.height),
        ) {
            CoverArt(coverStyle, track, transport.isPlaying, queue.currentIndex, fadeBottom = edgeToEdge)
        }
        if (flagship && edgeToEdge) {
            // the design's dark shade under the controls, as the live flagship lays it over its frost
            Spacer(
                modifier = Modifier
                    .offset(y = maxHeight * 0.538f)
                    .fillMaxWidth()
                    .height(maxHeight * 0.462f)
                    .drawWithCache {
                        val shade = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.46f to Color.Black.copy(alpha = 0.24f),
                            1f to Color.Black.copy(alpha = 0.24f),
                        )
                        onDrawBehind { drawRect(shade) }
                    },
            )
        } else if (!flagship && !turntable && artworkOverlay > 0f) {
            // the classic's band of the cover's colour behind the title, without the blur it has live
            SeamBlur(
                glassState = remember { GlassState() },
                progressProvider = { 1f },
                trackInfo = track,
                maxHeight = maxHeight,
                noBlur = true,
                fadeProvider = { artworkOverlay },
            )
        }

        // what sits under the controls, by the live player's own sums, so the buttons land where they do there
        val showSessionVolume = studioSession && showDeck && maxHeight >= StudioSessionVolumeMinHeight
        if (showSessionVolume) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 26.dp)
                .padding(bottom = PlayerDeckHeight + 2.dp)) {
                PlayerVolumeLine(listening = false)
            }
        }
        val belowControls = (if (showSessionVolume) 30.dp else 0.dp) + when {
            showVolumeBar && useFlagshipBar -> flagshipBarFootprint()
            showVolumeBar -> playerVolumeBarFootprint()
            showDeck -> PlayerDeckHeight
            else -> navBottom + 8.dp
        }
        if (turntable) {
            // the Turntable's own pills and title row, standing above the card as in its frame
            TurntableControls(
                isExpandMenuOpen = false,
                onToggleExpandMenu = {},
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = belowControls + TurntableControlsLift),
            )
        } else {
            val drawShift = if (edgeToEdge) ControlsDrawShift else 0.dp
            val transportGap = (maxHeight * 0.19f - 37.dp - belowControls + TransportGapAboveRow + drawShift) / 2f
            val transportSpacer = (transportGap - SeekBarLift - drawShift).coerceAtLeast(0.dp)
            val bottomGap = transportGap.coerceAtLeast(0.dp)
            val buttonsLift = (transportSpacer + SeekBarLift + drawShift - bottomGap) / 2f
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = belowControls + bottomGap),
            ) {
                Column(modifier = Modifier.offset(y = -drawShift)) {
                    Spacer(Modifier.height(20.dp))
                    SongInfoRow(animateTitle = false)
                    Spacer(Modifier.height(16.dp))
                    Column(modifier = Modifier.offset(y = -SeekBarLift)) {
                        PlayerProgressSlider(
                            centerLabel = if (flagship) {
                                { PlayerProviderMark(mediaId = track.mediaId, animate = false, onClick = null) }
                            } else null,
                        )
                    }
                }
                Spacer(Modifier.height(transportSpacer))
                Box(modifier = Modifier.offset(y = -buttonsLift)) {
                    if (flagship) FlagshipTransportRow(layout = transportLayout) else PlayerTransportRow()
                }
            }
        }

        when {
            showVolumeBar && useFlagshipBar -> FlagshipBottomBar(
                flat = barStyle == PlayerBottomBarStyle.FLAT,
                isActive = { false },
                onAction = {},
                preview = true,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = flagshipBarFootprint() - FlagshipBarHeight)
                    .padding(horizontal = 26.dp),
            )
            showVolumeBar -> PlayerVolumeBar(
                isActive = { false },
                onAction = {},
                preview = true,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = playerVolumeBarFootprint() - PlayerVolumeBarHeight)
                    .padding(horizontal = 26.dp),
            )
            // the deck as it rests on the live player: the front card running off the bottom, the one behind peeking over it
            showDeck -> PlayerDeckPreview(
                look = if (newBottomBar) FlagshipCardLook else ClassicCardLook,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 26.dp),
            )
        }
    }
}
