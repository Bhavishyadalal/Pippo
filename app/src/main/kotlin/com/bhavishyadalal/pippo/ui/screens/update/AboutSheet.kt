package com.bhavishyadalal.pippo.ui.screens.update

import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bhavishyadalal.pippo.BuildConfig
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.ui.component.PopupSheetHandle
import com.bhavishyadalal.pippo.ui.component.PopupSheetState
import com.bhavishyadalal.pippo.ui.component.RemoteFocus
import com.bhavishyadalal.pippo.ui.component.pressBounce
import com.bhavishyadalal.pippo.ui.utils.AppMotion
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AboutLink(
    @StringRes val label: Int,
    val account: String,
    val url: String,
    @DrawableRes val icon: Int,
    val accent: Color,
    val tint: Color,
    val edge: Color,
)

private val aboutLinks = listOf(
    AboutLink(
        R.string.pippo_about_instagram, "@bhavishya_dalal_",
        "https://www.instagram.com/bhavishya_dalal_/", R.drawable.pippo_instagram,
        Color(0xFFFFAB80), Color(0xFF22140F), Color(0xFF65402D),
    ),
    AboutLink(
        R.string.pippo_monument_github, "Bhavishyadalal",
        "https://github.com/Bhavishyadalal", R.drawable.github,
        Color(0xFFF0F0F0), Color(0xFF191919), Color(0xFF555555),
    ),
    AboutLink(
        R.string.pippo_monument_source, "Bhavishyadalal/Pippo",
        "https://github.com/Bhavishyadalal/Pippo", R.drawable.pippo_source_code,
        Color(0xFFB3E2BB), Color(0xFF101E14), Color(0xFF355D40),
    ),
)

// Deliberately independent of the selectable app/look font: Monument is a fixed
// brand composition, using the Inter weights already bundled in every APK.
private val MonumentFont = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_black, FontWeight.Black),
)
private val MonumentEase = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val MonumentExitEase = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
private const val EntranceDuration = 1090
private const val ExitDuration = 230
private const val CreditNoticeUrl = "https://github.com/Bhavishyadalal/Pippo/blob/main/NOTICE.md"

@Suppress("UNUSED_PARAMETER")
fun PopupSheetState.showAboutSheet(onOpenDevSpace: (Int) -> Unit = {}) {
    var handle: PopupSheetHandle? = null
    handle = showWithHandle(fullBleed = true, surface = Color.Black) {
        if (handle?.isClosing != true) {
            AboutCredits(onDone = { handle?.dismiss() })
        }
    }
}

@Composable
private fun AboutCredits(onDone: () -> Unit) {
    val reducedMotion = AppMotion.durationScale.scaleFactor <= 0f
    val finish by rememberUpdatedState(onDone)
    var showLicense by rememberSaveable { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val entrance = remember { Animatable(if (reducedMotion || showLicense) 1f else 0f) }
    val departure = remember { Animatable(1f) }
    val phase = { if (reducedMotion) 1f else entrance.value }
    val entranceComplete by remember(entrance) { derivedStateOf { entrance.value >= 1f } }
    val close: () -> Unit = {
        if (!closing) {
            if (showLicense) showLicense = false
            else closing = true
        }
    }

    // A bounded timeline drives the original entrance stagger. The separate
    // signature cycle below starts only after this finishes and owns its lifecycle.
    LaunchedEffect(reducedMotion, closing) {
        if (!closing) {
            if (reducedMotion) entrance.snapTo(1f)
            else if (entrance.value < 1f) {
                entrance.animateTo(1f, tween(
                    durationMillis = (EntranceDuration * (1f - entrance.value)).toInt().coerceAtLeast(1),
                    easing = LinearEasing,
                ))
            }
        }
    }
    LaunchedEffect(closing, reducedMotion) {
        if (closing) {
            if (reducedMotion) departure.snapTo(0f)
            else departure.animateTo(0f, tween(ExitDuration, easing = MonumentExitEase))
            finish()
        }
    }

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.TopCenter,
        ) {
            BoxWithConstraints(
                Modifier.fillMaxSize().safeDrawingPadding().graphicsLayer {
                    alpha = if (reducedMotion) 1f else departure.value
                    translationY = (1f - departure.value) * 8.dp.toPx()
                    val scale = 0.985f + 0.015f * departure.value
                    scaleX = scale
                    scaleY = scale
                },
                contentAlignment = Alignment.TopCenter,
            ) {
                val availableHeight = maxHeight
                val availableWidth = maxWidth.coerceAtMost(560.dp)
                val compact = availableHeight < 560.dp
                val side = if (availableWidth < 340.dp) 16.dp else 24.dp
                val vertical = if (compact) 10.dp else 16.dp
                val innerWidth = (availableWidth - side * 2).coerceAtLeast(0.dp)
                val fontScale = LocalDensity.current.fontScale
                val creditsScroll = rememberScrollState()

                if (showLicense) {
                    Column(
                        Modifier.widthIn(max = 560.dp).fillMaxWidth().height(availableHeight)
                            .padding(horizontal = side, vertical = vertical),
                    ) {
                        MonumentHeader(true, !closing, reducedMotion, close)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            stringResource(R.string.pippo_about_license),
                            color = Color.White, fontFamily = MonumentFont,
                            fontWeight = FontWeight.Bold, fontSize = 18.sp,
                            modifier = Modifier.semantics { heading() },
                        )
                        AboutLicense(Modifier.weight(1f).fillMaxWidth())
                    }
                } else {
                    Column(
                        Modifier.widthIn(max = 560.dp).fillMaxWidth()
                            .verticalScroll(creditsScroll)
                            .heightIn(min = availableHeight)
                            .padding(horizontal = side, vertical = vertical),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().monumentReveal(phase, 0, 480, 7.dp)) {
                            MonumentHeader(false, !closing, reducedMotion, close)
                        }
                        Column(
                            Modifier.fillMaxWidth().padding(
                                top = if (compact) 22.dp else 40.dp,
                                bottom = if (compact) 10.dp else 28.dp,
                            ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(if (compact) 27.dp else 44.dp),
                        ) {
                            MonumentName(phase, availableWidth, compact, fontScale)
                            val openLink = rememberLinkOpener()
                            val iconSize = if (availableWidth < 340.dp) 54.dp else 60.dp
                            // Avoid narrow, truncated hit targets at large accessibility scales.
                            if (innerWidth < 210.dp || fontScale > 1.6f) {
                                Column(
                                    Modifier.widthIn(max = 340.dp).fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    aboutLinks.forEachIndexed { index, link ->
                                        MonumentSocialLink(
                                            link, iconSize, !closing, reducedMotion,
                                            Modifier.fillMaxWidth().monumentReveal(phase, 460 + index * 65, 980 + index * 65, 13.dp, 0.94f),
                                        ) { openLink(link.url) }
                                    }
                                }
                            } else {
                                Row(
                                    Modifier.widthIn(max = 340.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    aboutLinks.forEachIndexed { index, link ->
                                        MonumentSocialLink(
                                            link, iconSize, !closing, reducedMotion,
                                            Modifier.weight(1f).monumentReveal(phase, 460 + index * 65, 980 + index * 65, 13.dp, 0.94f),
                                        ) { openLink(link.url) }
                                    }
                                }
                            }
                        }
                        // Anchor the artwork above legal links, below the social row.
                        // The scrollable minimum-height layout still expands on compact
                        // devices and at larger font scales, with no overlapping elements.
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            MonumentSignature(
                                ready = entranceComplete || reducedMotion,
                                enabled = !closing,
                                reducedMotion = reducedMotion,
                                compact = compact,
                            )
                            MonumentFooter(
                                phase = phase, enabled = !closing,
                                stacked = innerWidth < 280.dp || fontScale > 1.3f,
                                onLicense = { if (!closing) showLicense = true },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberLinkOpener(): (String) -> Unit {
    val context = LocalContext.current
    val handler = LocalUriHandler.current
    val error = stringResource(R.string.pippo_about_link_error)
    return { url ->
        runCatching { handler.openUri(url) }.onFailure {
            // A toast is visible above the full-screen dialog as well.
            Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun MonumentHeader(license: Boolean, enabled: Boolean, reducedMotion: Boolean, onClose: () -> Unit) {
    val label = stringResource(if (license) R.string.pippo_monument_back else R.string.pippo_monument_close)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val fill by animateColorAsState(
        if (pressed || focused) Color(0xFF1B1B1B) else Color(0xFF0C0C0C),
        animationSpec = tween(if (reducedMotion) 0 else 180), label = "credits close fill",
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "pippo.", fontFamily = MonumentFont, fontWeight = FontWeight.Black,
            color = Color.White, fontSize = 23.sp, letterSpacing = (-0.075f).em,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier.size(48.dp)
                .then(if (reducedMotion) Modifier else Modifier.pressBounce(interaction, pressedScale = 0.92f))
                .clip(CircleShape).background(fill)
                .border(1.dp, if (focused) Color.White else Color(0xFF292929), CircleShape)
                .semantics { contentDescription = label }
                .clickable(interactionSource = interaction, indication = RemoteFocus, enabled = enabled, role = Role.Button, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(20.dp)) {
                val a = size.width * 0.25f
                val b = size.width * 0.75f
                if (license) {
                    drawLine(Color.White, Offset(b, a), Offset(a, size.height / 2f), 1.7.dp.toPx(), StrokeCap.Round)
                    drawLine(Color.White, Offset(a, size.height / 2f), Offset(b, b), 1.7.dp.toPx(), StrokeCap.Round)
                } else {
                    drawLine(Color.White, Offset(a, a), Offset(b, b), 1.7.dp.toPx(), StrokeCap.Round)
                    drawLine(Color.White, Offset(b, a), Offset(a, b), 1.7.dp.toPx(), StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun MonumentName(phase: () -> Float, width: Dp, compact: Boolean, fontScale: Float) {
    val name = stringResource(R.string.pippo_credits_creator_title)
    // The original prototype scales with page width. Preserve wrapping at very
    // narrow widths rather than forcing text outside the viewport.
    val size = ((width.value * if (compact) 0.12f else 0.154f) /
        fontScale.coerceAtLeast(1f)).coerceIn(24f, if (compact) 62f else 82f)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            stringResource(R.string.pippo_monument_role),
            modifier = Modifier.monumentReveal(phase, 80, 550, 7.dp),
            color = Color(0xFFA6A6A6), fontFamily = MonumentFont, fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp, lineHeight = 16.sp, letterSpacing = 0.19.em,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Column(
            Modifier.fillMaxWidth().clearAndSetSemantics {
                heading()
                contentDescription = name.replace('\n', ' ')
            },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            name.lines().forEachIndexed { index, line ->
                val start = if (index == 0) 130 else 220
                Box(Modifier.fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
                    Text(
                        line,
                        color = Color.White, fontFamily = MonumentFont, fontWeight = FontWeight.Black,
                        fontSize = size.sp, lineHeight = (size * 1.03f).sp,
                        letterSpacing = (-0.065f).em, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().graphicsLayer {
                            val reveal = monumentRamp(phase(), start, start + 660)
                            alpha = reveal
                            translationY = this.size.height * 1.05f * (1f - reveal)
                            scaleX = 0.98f + 0.02f * reveal
                            scaleY = scaleX
                            transformOrigin = TransformOrigin(0.5f, 1f)
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
        Box(
            Modifier.width(32.dp).height(2.dp).graphicsLayer {
                val reveal = monumentRamp(phase(), 400, 920)
                scaleX = reveal
                alpha = reveal
            }.background(Color.White),
        )
    }
}

@Composable
private fun MonumentSocialLink(
    link: AboutLink,
    iconSize: Dp,
    enabled: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val label = stringResource(link.label)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val fill by animateColorAsState(
        if (pressed || focused) link.tint else Color(0xFF0C0C0C),
        animationSpec = tween(if (reducedMotion) 0 else 220), label = "credits social fill",
    )
    val borderColor by animateColorAsState(
        if (focused) link.accent else if (pressed) link.edge else Color(0xFF303030),
        animationSpec = tween(if (reducedMotion) 0 else 220), label = "credits social border",
    )
    Column(
        modifier.heightIn(min = 85.dp)
            .semantics { contentDescription = "${label} — ${link.account}" }
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = RemoteFocus, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.size(iconSize)
                .then(if (reducedMotion) Modifier else Modifier.pressBounce(interaction, pressedScale = 0.90f))
                .clip(CircleShape).background(fill).border(1.dp, borderColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(link.icon), contentDescription = null, tint = link.accent, modifier = Modifier.size(25.dp))
        }
        Text(
            label, color = Color(0xFFE6E6E6), fontFamily = MonumentFont,
            fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 17.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun MonumentFooter(phase: () -> Float, enabled: Boolean, stacked: Boolean, onLicense: () -> Unit) {
    val openLink = rememberLinkOpener()
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier.fillMaxWidth().height(1.dp).graphicsLayer {
                val reveal = monumentRamp(phase(), 530, 1090)
                scaleX = reveal
                alpha = reveal
            }.background(Color(0xFF252525)),
        )
        val version = stringResource(R.string.pippo_about_version, BuildConfig.VERSION_NAME)
        val footer = Modifier.fillMaxWidth().monumentReveal(phase, 590, 1050, 7.dp).padding(top = 10.dp)
        if (stacked) {
            Column(footer, horizontalAlignment = Alignment.CenterHorizontally) {
                MonumentVersion(version)
                MonumentLegalLinks(enabled, { openLink(CreditNoticeUrl) }, onLicense)
            }
        } else {
            Row(footer, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.weight(1f)) { MonumentVersion(version) }
                MonumentLegalLinks(enabled, { openLink(CreditNoticeUrl) }, onLicense)
            }
        }
    }
}

@Composable
private fun MonumentVersion(version: String) {
    Text(version, color = Color(0xFFA0A0A0), fontFamily = MonumentFont, fontSize = 11.sp)
}

@Composable
private fun MonumentLegalLinks(enabled: Boolean, onNotices: () -> Unit, onLicense: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        MonumentLegalAction(stringResource(R.string.pippo_monument_notices), enabled, onNotices)
        Text("/", color = Color(0xFF777777), fontSize = 11.sp, fontFamily = MonumentFont)
        MonumentLegalAction(stringResource(R.string.pippo_credits_license), enabled, onLicense)
    }
}

@Composable
private fun MonumentLegalAction(label: String, enabled: Boolean, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
            .clickable(interactionSource = interaction, indication = RemoteFocus, enabled = enabled, role = Role.Button, onClick = action)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color(0xFFA0A0A0), fontFamily = MonumentFont, fontSize = 11.sp)
    }
}

private fun monumentRamp(phase: Float, start: Int, end: Int): Float =
    MonumentEase.transform(((phase * EntranceDuration - start) / (end - start)).coerceIn(0f, 1f))

private fun Modifier.monumentReveal(
    phase: () -> Float, start: Int, end: Int, travel: Dp, fromScale: Float = 1f,
): Modifier = graphicsLayer {
    val reveal = monumentRamp(phase(), start, end)
    alpha = reveal
    translationY = (1f - reveal) * travel.toPx()
    scaleX = fromScale + (1f - fromScale) * reveal
    scaleY = scaleX
}

@Composable
private fun AboutLicense(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val license by produceState<String?>(initialValue = "", context) {
        value = try {
            withContext(Dispatchers.IO) {
                context.assets.open("LICENSE.txt").bufferedReader().use { it.readText() }
            }
        } catch (_: IOException) {
            null
        }
    }
    Text(
        text = license ?: stringResource(R.string.pippo_about_license_unavailable),
        modifier = modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        fontFamily = MonumentFont, fontSize = 12.sp, lineHeight = 18.sp,
        color = Color.White,
    )
}
