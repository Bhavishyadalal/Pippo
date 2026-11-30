package com.mochyy.mochymusic.ui.screens.update

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.mochyy.mochymusic.BuildConfig
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ui.component.PopupSheetHandle
import com.mochyy.mochymusic.ui.component.PopupSheetState
import com.mochyy.mochymusic.ui.component.RemoteFocus
import com.mochyy.mochymusic.ui.component.pressBounce
import com.mochyy.mochymusic.ui.component.TopToaster
import com.mochyy.mochymusic.ui.utils.AppMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException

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

private const val CreditsStage = 3

@Composable
private fun AboutCredits(onDone: () -> Unit) {
    val motion = AppMotion.durationScale.scaleFactor
    var skip by rememberSaveable { mutableStateOf(false) }
    var stage by rememberSaveable { mutableIntStateOf(0) }
    var letters by remember { mutableIntStateOf(0) }
    var showLicense by rememberSaveable { mutableStateOf(false) }
    val lines = listOf(
        stringResource(R.string.pippo_credits_open),
        stringResource(R.string.pippo_credits_origin),
        stringResource(R.string.pippo_credits_name),
    )
    val stageProgress = remember { Animatable(0f) }
    val reveal = remember { Animatable(0f) }
    val currentStage = if (skip || motion <= 0f) CreditsStage else stage
    val storyScroll = rememberScrollState()
    val finalScroll = rememberScrollState()

    LaunchedEffect(skip, motion, lines) {
        if (skip || motion <= 0f || stage == CreditsStage) return@LaunchedEffect
        fun ms(value: Long) = (value * motion.coerceIn(0.55f, 2f)).toLong()
        for (index in stage until CreditsStage) {
            stageProgress.snapTo(0f)
            reveal.snapTo(0f)
            letters = 0
            stage = index
            stageProgress.animateTo(1f, tween(ms(250).toInt(), easing = FastOutSlowInEasing))
            if (index == 0) {
                val boundaries = java.text.BreakIterator.getCharacterInstance().apply { setText(lines[index]) }
                var end = boundaries.next()
                while (end != java.text.BreakIterator.DONE) {
                    letters = end
                    delay(ms(if (lines[index][end - 1] in "?!…") 210L else 32L))
                    end = boundaries.next()
                }
            } else {
                letters = lines[index].length
                reveal.animateTo(1f, tween(ms(600).toInt(), easing = FastOutSlowInEasing))
            }
            delay(ms(if (index == 2) 1_400L else 1_900L))
            stageProgress.animateTo(0f, tween(ms(220).toInt()))
        }
        stage = CreditsStage
    }

    Dialog(
        onDismissRequest = { if (showLicense) showLicense = false else onDone() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Column(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Pippo", color = Color.White, style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = {
                    if (currentStage != CreditsStage) skip = true
                    else if (showLicense) showLicense = false else onDone()
                }) {
                    val label = when {
                        currentStage != CreditsStage -> R.string.pippo_credits_skip
                        showLicense -> R.string.yt_login_back
                        else -> R.string.done
                    }
                    Text(stringResource(label), color = Color.White)
                }
            }
            if (currentStage < CreditsStage) {
                Box(
                    Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth(),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val line = lines[currentStage]
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(storyScroll)
                            .graphicsLayer {
                                alpha = stageProgress.value
                                translationY = (1f - stageProgress.value) * 18.dp.toPx()
                            },
                    ) {
                        val copy = if (currentStage == 0) line.take(letters.coerceAtMost(line.length)) + "▏" else line
                        val base = MaterialTheme.typography.displaySmall
                        val typography = if (currentStage == 2) base.copy(
                            brush = Brush.linearGradient(listOf(Color(0xFFACA7B6), Color.White, Color(0xFFB6A9D4))),
                        ) else base.copy(color = Color.White)
                        if (currentStage == 1) {
                            Box(Modifier.width(60.dp).height(2.dp).background(Color(0xFFD6C5F6)))
                            Spacer(Modifier.height(20.dp))
                        }
                        Text(
                            copy,
                            style = typography,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clearAndSetSemantics { contentDescription = line }
                                .drawWithContent {
                                    when (currentStage) {
                                        1 -> {
                                            // Three bands reveal the sentence at staggered intervals.
                                            repeat(3) { band ->
                                                val width = size.width * (reveal.value * 1.4f - band * 0.2f).coerceIn(0f, 1f)
                                                clipRect(
                                                    top = size.height * band / 3f,
                                                    right = width,
                                                    bottom = size.height * (band + 1) / 3f,
                                                ) { this@drawWithContent.drawContent() }
                                            }
                                        }
                                        2 -> clipRect(right = size.width * reveal.value) { this@drawWithContent.drawContent() }
                                        else -> drawContent()
                                    }
                                },
                        )
                        if (currentStage == 2) {
                            Spacer(Modifier.height(14.dp))
                            Text(stringResource(R.string.pippo_credits_work), color = Color(0xFFCAC5D1))
                        }
                    }
                }
                Box(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().height(2.dp)
                        .background(Color(0xFF26232C)),
                ) {
                    Box(
                        Modifier.fillMaxWidth((currentStage + 1f) / CreditsStage)
                            .height(2.dp).background(Color(0xFFD6C5F6)),
                    )
                }
            } else if (showLicense) {
                AboutLicense(Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth())
            } else {
                val uriHandler = LocalUriHandler.current
                val error = stringResource(R.string.pippo_about_link_error)
                Column(
                    Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth()
                        .verticalScroll(finalScroll).padding(top = 30.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        stringResource(R.string.pippo_credits_name),
                        style = MaterialTheme.typography.displaySmall,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(stringResource(R.string.pippo_credits_work), color = Color(0xFFDED8E6))
                    Text(stringResource(R.string.pippo_credits_origin), color = Color(0xFFAAA4B3))
                    Text(
                        stringResource(R.string.pippo_about_version, BuildConfig.VERSION_NAME),
                        color = Color(0xFFCDBBE8),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    aboutLinks.forEach { AboutLinkBadge(it) }
                    Column(Modifier.fillMaxWidth()) {
                        TextButton(onClick = {
                            runCatching {
                                uriHandler.openUri("https://github.com/Bhavishyadalal/Pippo/blob/main/NOTICE.md")
                            }.onFailure { TopToaster.error(error) }
                        }) { Text(stringResource(R.string.pippo_credits_full), color = Color.White) }
                        TextButton(onClick = { showLicense = true }) {
                            Text(stringResource(R.string.pippo_credits_license), color = Color.White)
                        }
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
