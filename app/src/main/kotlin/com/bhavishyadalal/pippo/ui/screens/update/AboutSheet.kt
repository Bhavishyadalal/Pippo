package com.bhavishyadalal.pippo.ui.screens.update

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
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
import androidx.compose.ui.text.font.FontWeight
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
import com.bhavishyadalal.pippo.ui.component.TopToaster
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
)

private val aboutLinks = listOf(
    AboutLink(
        R.string.pippo_about_instagram, "@bhavishya_dalal_",
        "https://www.instagram.com/bhavishya_dalal_/", R.drawable.pippo_instagram, Color(0xFFFFBBD9),
    ),
    AboutLink(
        R.string.pippo_about_github, "Bhavishyadalal",
        "https://github.com/Bhavishyadalal", R.drawable.github, Color(0xFFC9C3F6),
    ),
    AboutLink(
        R.string.pippo_about_source, "Bhavishyadalal/Pippo",
        "https://github.com/Bhavishyadalal/Pippo", R.drawable.pippo_source_code, Color(0xFFBCDCCA),
    ),
)

fun PopupSheetState.showAboutSheet(onOpenDevSpace: (Int) -> Unit = {}) {
    var handle: PopupSheetHandle? = null
    handle = showWithHandle(fullBleed = true, surface = Color.Black) {
        val closing = handle?.isClosing == true
        if (!closing) {
            AboutCredits(onDone = { handle?.dismiss() })
        }
    }
}

private val SceneDurations = listOf(3_200, 3_650, 3_850)
private val SceneColors = listOf(Color(0xFFAA73FF), Color(0xFF78D9EE), Color(0xFFD8A8FF))
private const val EndCard = 3
private const val CreditNoticeUrl = "https://github.com/Bhavishyadalal/Pippo/blob/main/NOTICE.md"

@Composable
private fun AboutCredits(onDone: () -> Unit) {
    val motion = AppMotion.durationScale.scaleFactor
    var stage by rememberSaveable { mutableIntStateOf(0) }
    var replay by rememberSaveable { mutableIntStateOf(0) }
    var showLicense by rememberSaveable { mutableStateOf(false) }
    val timeline = remember { Animatable(0f) }
    val landing = remember { Animatable(0f) }
    val currentStage = if (motion <= 0f) EndCard else stage
    val finalScroll = rememberScrollState()

    LaunchedEffect(motion, replay, stage == EndCard) {
        if (motion <= 0f) {
            stage = EndCard
            return@LaunchedEffect
        }
        if (stage == EndCard) return@LaunchedEffect
        landing.snapTo(0f)
        for (index in stage until EndCard) {
            timeline.snapTo(0f)
            stage = index
            timeline.animateTo(1f, tween(SceneDurations[index], easing = LinearEasing))
            if (stage == EndCard) return@LaunchedEffect
        }
        stage = EndCard
    }
    LaunchedEffect(currentStage, motion) {
        if (currentStage == EndCard && motion > 0f) {
            landing.snapTo(0f)
            landing.animateTo(1f, tween(820, easing = LinearEasing))
        }
    }

    Dialog(
        onDismissRequest = { if (showLicense) showLicense = false else onDone() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color(0xFF050407))) {
            if (!showLicense) {
                val accent = SceneColors[currentStage.coerceAtMost(SceneColors.lastIndex)]
                CreditGrooves(
                    accent = accent,
                    final = currentStage == EndCard,
                    phase = { if (currentStage == EndCard) 0.65f else timeline.value },
                )
            }
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Pippo.", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = {
                        when {
                            showLicense -> showLicense = false
                            currentStage < EndCard -> stage = EndCard
                            else -> onDone()
                        }
                    }) {
                        val label = when {
                            showLicense -> R.string.yt_login_back
                            currentStage < EndCard -> R.string.pippo_credits_skip
                            else -> R.string.done
                        }
                        Text(stringResource(label), color = Color.White)
                    }
                }

                if (currentStage < EndCard) {
                    val heading = stringResource(
                        when (currentStage) {
                            0 -> R.string.pippo_credits_intro_title
                            1 -> R.string.pippo_credits_origin_title
                            else -> R.string.pippo_credits_creator_title
                        },
                    )
                    val detail = stringResource(
                        when (currentStage) {
                            0 -> R.string.pippo_credits_open
                            1 -> R.string.pippo_credits_origin
                            else -> R.string.pippo_credits_work
                        },
                    )
                    val label = if (currentStage == 2) stringResource(R.string.pippo_credits_by) else null
                    key(currentStage) {
                        Box(
                            Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Column(
                                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 20.dp)
                                    .graphicsLayer {
                                        val out = creditRamp(timeline.value, 0.83f, 1f)
                                        alpha = 1f - out
                                        translationY = -28.dp.toPx() * out
                                    },
                            ) {
                                CreditTitle(heading, label, SceneColors[currentStage]) { timeline.value }
                                Spacer(Modifier.height(19.dp))
                                CreditDetail(detail, Modifier.creditRise(0.27f, 0.52f) { timeline.value })
                            }
                        }
                    }
                    CreditProgress(currentStage) { timeline.value }
                } else if (showLicense) {
                    AboutLicense(Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth())
                } else {
                    val uriHandler = LocalUriHandler.current
                    val error = stringResource(R.string.pippo_about_link_error)
                    val arrival = { if (motion > 0f) landing.value else 1f }
                    Column(
                        Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth()
                            .verticalScroll(finalScroll).padding(top = 26.dp, bottom = 20.dp),
                    ) {
                        CreditTitle(
                            stringResource(R.string.pippo_credits_creator_title),
                            stringResource(R.string.pippo_credits_by),
                            SceneColors.last(),
                            arrival,
                        )
                        Spacer(Modifier.height(19.dp))
                        CreditDetail(
                            stringResource(R.string.pippo_credits_work),
                            Modifier.creditRise(0.24f, 0.72f, arrival),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.pippo_credits_origin),
                            modifier = Modifier.creditRise(0.28f, 0.77f, arrival),
                            color = Color(0xFFC0B3CF),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(15.dp))
                        Text(
                            stringResource(R.string.pippo_about_version, BuildConfig.VERSION_NAME),
                            modifier = Modifier.creditRise(0.32f, 0.82f, arrival),
                            color = Color(0xFFE0C8FF),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Spacer(Modifier.height(22.dp))
                        aboutLinks.forEachIndexed { index, link ->
                            if (index > 0) Spacer(Modifier.height(8.dp))
                            AboutLinkBadge(link, Modifier.creditRise(0.38f + index * 0.06f, 0.84f + index * 0.06f, arrival))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(onClick = {
                                runCatching { uriHandler.openUri(CreditNoticeUrl) }.onFailure { TopToaster.error(error) }
                            }) { Text(stringResource(R.string.pippo_credits_full), color = Color.White) }
                            TextButton(onClick = { showLicense = true }) {
                                Text(stringResource(R.string.pippo_credits_license), color = Color.White)
                            }
                        }
                        if (motion > 0f) {
                            TextButton(onClick = {
                                stage = 0
                                replay++
                            }) { Text(stringResource(R.string.pippo_credits_replay), color = Color(0xFFE0C8FF)) }
                        }
                    }
                }
            }
        }
    }
}

private fun creditRamp(value: Float, start: Float, end: Float): Float =
    FastOutSlowInEasing.transform(((value - start) / (end - start)).coerceIn(0f, 1f))

private fun Modifier.creditRise(start: Float, end: Float, phase: () -> Float): Modifier = graphicsLayer {
    val reveal = creditRamp(phase(), start, end)
    alpha = reveal
    translationY = (1f - reveal) * 26.dp.toPx()
}

@Composable
private fun CreditTitle(title: String, label: String?, accent: Color, phase: () -> Float) {
    val density = LocalDensity.current
    val cleanTitle = title.replace('\n', ' ')
    Column {
        if (label != null) {
            Text(
                label,
                modifier = Modifier.creditRise(0f, 0.22f, phase).padding(bottom = 10.dp),
                color = accent,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        BoxWithConstraints(
            Modifier.fillMaxWidth().clearAndSetSemantics {
                heading()
                contentDescription = cleanTitle
            },
        ) {
            val typeSize = (maxWidth.value * 0.177f / density.fontScale.coerceAtLeast(1f)).coerceIn(27f, 88f)
            val headline = MaterialTheme.typography.displaySmall.copy(
                fontSize = typeSize.sp,
                lineHeight = (typeSize * 1.02f).sp,
                letterSpacing = (-0.057f).em,
            )
            val polish = remember(accent) { Brush.linearGradient(listOf(Color.White, Color(0xFFF7F0FF), accent)) }
            Column {
                title.lines().forEachIndexed { index, line ->
                    Box(Modifier.fillMaxWidth().clipToBounds()) {
                        Text(
                            text = line,
                            style = headline.copy(brush = polish),
                            modifier = Modifier.graphicsLayer {
                                val inPoint = index * 0.075f
                                val reveal = creditRamp(phase(), inPoint, inPoint + 0.34f)
                                alpha = reveal
                                translationY = size.height * 0.95f * (1f - reveal)
                                scaleX = 0.96f + 0.04f * reveal
                                transformOrigin = TransformOrigin(0f, 1f)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CreditDetail(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.widthIn(max = 440.dp),
        color = Color(0xFFE1D7EE),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun CreditProgress(stage: Int, phase: () -> Float) {
    Canvas(Modifier.widthIn(max = 560.dp).fillMaxWidth().height(3.dp)) {
        val gap = 6.dp.toPx()
        val width = ((size.width - gap * (EndCard - 1)) / EndCard).coerceAtLeast(0f)
        repeat(EndCard) { index ->
            val x = index * (width + gap)
            val segment = when {
                index < stage -> 1f
                index == stage -> phase()
                else -> 0f
            }
            val topLeft = Offset(x, 0f)
            val corner = CornerRadius(size.height / 2)
            drawRoundRect(Color(0xFF2C2335), topLeft, Size(width, size.height), corner)
            if (segment > 0f) drawRoundRect(SceneColors[index], topLeft, Size(width * segment, size.height), corner)
        }
    }
}

@Composable
private fun CreditGrooves(accent: Color, final: Boolean, phase: () -> Float) {
    Canvas(Modifier.fillMaxSize()) {
        val t = phase()
        val scale = minOf(size.width, size.height)
        if (scale <= 0f) return@Canvas
        val center = Offset(size.width * (if (final) 0.87f else 0.73f), size.height * (if (final) 0.29f else 0.49f))
        val strike = if (final) 0f else 1f - creditRamp(t, 0.03f, 0.38f)
        drawCircle(
            brush = Brush.radialGradient(
                0f to accent.copy(alpha = if (final) 0.12f else 0.21f + 0.13f * strike),
                0.62f to accent.copy(alpha = 0.07f),
                1f to Color.Transparent,
                center = center,
                radius = scale * 0.92f,
            ),
            radius = scale * 0.92f,
            center = center,
        )
        rotate(-32f, pivot = center) {
            repeat(10) { index ->
                val radius = scale * (0.26f + index * 0.066f - 0.035f * strike)
                val oval = Size(radius * 2f, radius * 1.15f)
                val topLeft = center - Offset(oval.width / 2, oval.height / 2)
                drawOval(accent.copy(alpha = if (index % 3 == 0) 0.21f else 0.095f), topLeft, oval, style = Stroke(1.dp.toPx()))
                if (index % 3 == 1) {
                    drawArc(
                        color = accent.copy(alpha = if (final) 0.27f else 0.56f),
                        startAngle = 45f + t * 292f + index * 21f,
                        sweepAngle = 34f + 20f * t,
                        useCenter = false,
                        topLeft = topLeft,
                        size = oval,
                        style = Stroke((1.5f + strike).dp.toPx(), cap = StrokeCap.Round),
                    )
                    if (!final) {
                        val angle = Math.toRadians((79f + t * 312f + index * 21f).toDouble())
                        val tip = center + Offset(
                            radius * kotlin.math.cos(angle).toFloat(),
                            oval.height / 2 * kotlin.math.sin(angle).toFloat(),
                        )
                        drawCircle(Color.White.copy(alpha = 0.46f + 0.34f * strike), (1.5f + 1.3f * strike).dp.toPx(), tip)
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutLinkBadge(link: AboutLink, modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    val openError = stringResource(R.string.pippo_about_link_error)
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(19.dp)
    Row(
        modifier.fillMaxWidth()
            .heightIn(min = 66.dp)
            .pressBounce(interaction, pressedScale = 0.974f)
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(Color(0xFF1C1C1C), Color(0xFF101010))))
            .border(1.dp, Color.White.copy(alpha = .09f), shape)
            .clickable(interactionSource = interaction, indication = RemoteFocus, role = Role.Button) {
                runCatching { uriHandler.openUri(link.url) }.onFailure { TopToaster.error(openError) }
            }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(CircleShape).background(link.accent.copy(alpha = .14f))
                .border(1.dp, link.accent.copy(alpha = .22f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(link.icon), contentDescription = null, tint = link.accent, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(link.label), style = MaterialTheme.typography.titleSmall, color = Color.White, fontWeight = FontWeight.Bold)
            Text(link.account, style = MaterialTheme.typography.bodySmall, color = link.accent)
        }
        Box(Modifier.size(30.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.pippo_open_link), contentDescription = null, tint = Color(0xFFD6D6D6), modifier = Modifier.size(16.dp))
        }
    }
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
        style = MaterialTheme.typography.bodySmall,
        color = Color.White,
    )
}
