// CustomisationEffects.kt

package com.bhavishyadalal.pippo.ui.screens.gesture

import com.bhavishyadalal.pippo.ui.player.customize.dimPlayerArtworkBackground
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import com.bhavishyadalal.pippo.ui.screens.audiolab.trackOnScreen
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.constants.AnimationSpeedKey
import com.bhavishyadalal.pippo.constants.SilverSongTitleSpeedKey
import androidx.compose.ui.res.stringResource
import com.bhavishyadalal.pippo.constants.BlurQuality
import com.bhavishyadalal.pippo.constants.BlurQualityKey
import com.bhavishyadalal.pippo.constants.BlurStrengthPxKey
import com.bhavishyadalal.pippo.constants.DisableBlurKey
import com.bhavishyadalal.pippo.constants.ElementBlurKey
import com.bhavishyadalal.pippo.constants.EnableElementBlurAnimatorKey
import com.bhavishyadalal.pippo.constants.EnableProgressiveBlurKey
import com.bhavishyadalal.pippo.constants.LyricsMotionStyle
import com.bhavishyadalal.pippo.constants.LyricsMotionStyleKey
import com.bhavishyadalal.pippo.constants.PlayerNavBarDefault
import com.bhavishyadalal.pippo.constants.PlayerNavBarKey
import com.bhavishyadalal.pippo.constants.PlayerStatusBarDefault
import com.bhavishyadalal.pippo.constants.PlayerStatusBarKey
import com.bhavishyadalal.pippo.ui.component.AppSwitch
import com.bhavishyadalal.pippo.ui.screens.audiolab.LabColors
import com.bhavishyadalal.pippo.ui.theme.InterFontFamily
import com.bhavishyadalal.pippo.ui.utils.AnimationSpeeds
import com.bhavishyadalal.pippo.ui.utils.animationSpeedLabel
import com.bhavishyadalal.pippo.utils.rememberEnumPreference
import com.bhavishyadalal.pippo.utils.rememberPreference
import com.bhavishyadalal.pippo.ui.utils.silverSweep
import kotlin.math.roundToInt

private const val MinBlurStrength = 10f
private const val MaxBlurStrength = 50f

// the glass's strength until someone moves the slider, and where the reset puts it back
private const val DefaultBlurStrength = 25f

// the blur card leaves this much room for its preview, narrower than a style card's so the switches fit beside it
private val BlurPreviewWidth = 104.dp

private val PillShape = RoundedCornerShape(14.dp)
private val PillTextStyle get() = TextStyle(
    fontFamily = InterFontFamily,
    fontWeight = FontWeight.SemiBold,
    fontSize = 11.sp,
    letterSpacing = (-0.02).em,
)

// glass blur: on or off, progressive or flat bars, low or high quality, and how strong, with the app's own glass as the preview
@Composable
internal fun BlurSection(modifier: Modifier = Modifier) {
    val (disableBlur, onDisableBlur) = rememberPreference(DisableBlurKey, defaultValue = true)
    val (progressive, onProgressive) = rememberPreference(EnableProgressiveBlurKey, defaultValue = true)
    val (quality, onQuality) = rememberEnumPreference(BlurQualityKey, com.bhavishyadalal.pippo.ui.component.DefaultBlurQuality)
    val (strength, onStrength) = rememberPreference(BlurStrengthPxKey, defaultValue = DefaultBlurStrength)
    val haptic = LocalHapticFeedback.current
    var lastTick by remember { mutableIntStateOf((strength / 5f).roundToInt()) }
    val blurOn = !disableBlur
    val defaultQuality = com.bhavishyadalal.pippo.ui.component.DefaultBlurQuality
    val changed = blurOn || !progressive || quality != defaultQuality || kotlin.math.abs(strength - DefaultBlurStrength) >= 0.5f

    Column(modifier.fillMaxWidth()) {
        EffectCard(
            title = stringResource(R.string.appearance_blur),
            checked = blurOn,
            onCheckedChange = { onDisableBlur(!it) },
            canReset = changed,
            onReset = {
                onDisableBlur(true)
                onProgressive(true)
                onQuality(defaultQuality)
                onStrength(DefaultBlurStrength)
                lastTick = (DefaultBlurStrength / 5f).roundToInt()
            },
            preview = { BlurPreview() },
            previewWidth = BlurPreviewWidth,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.graphicsLayer { alpha = if (blurOn) 1f else 0.45f },
            ) {
                PillSwitchRow(
                    title = stringResource(R.string.appearance_progressive_blur),
                    checked = progressive,
                    onCheckedChange = onProgressive,
                    enabled = blurOn,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(PillShape)
                        .background(LabColors.Row)
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(stringResource(R.string.appearance_blur_quality), style = PillTextStyle, color = Color.White)
                    Spacer(Modifier.height(7.dp))
                    MiniSegmented(
                        options = listOf(stringResource(R.string.appearance_low), stringResource(R.string.appearance_high)),
                        selectedIndex = if (quality == BlurQuality.LOW) 0 else 1,
                        onSelect = { onQuality(if (it == 0) BlurQuality.LOW else BlurQuality.HIGH) },
                        enabled = blurOn,
                    )
                }
            }
        }
        Spacer(Modifier.height(11.dp))
        CustomiseSliderCard(
            title = stringResource(R.string.appearance_blur_strength),
            valueText = stringResource(R.string.customise_px, strength.roundToInt()),
            startLabel = stringResource(R.string.customise_px, MinBlurStrength.roundToInt()),
            endLabel = stringResource(R.string.customise_px, MaxBlurStrength.roundToInt()),
            fraction = (strength - MinBlurStrength) / (MaxBlurStrength - MinBlurStrength),
            onFractionChange = { f ->
                val next = MinBlurStrength + f * (MaxBlurStrength - MinBlurStrength)
                val tick = (next / 5f).roundToInt()
                if (tick != lastTick) {
                    lastTick = tick
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
                onStrength(next)
            },
            enabled = blurOn,
        )
    }
}

@Composable
internal fun TrueBlackSection() {
    val (enabled, setEnabled) = rememberPreference(com.bhavishyadalal.pippo.constants.PureBlackKey, defaultValue = true)
    EffectCard(
        title = stringResource(R.string.true_black_amoled),
        checked = enabled,
        onCheckedChange = setEnabled,
        preview = {
            val background = if (enabled) Color.Black else com.bhavishyadalal.pippo.ui.theme.PippoColors.Background
            Column(
                Modifier.fillMaxSize().background(background).padding(15.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                repeat(3) { index ->
                    Box(
                        Modifier.fillMaxWidth(if (index == 0) .62f else 1f)
                            .height(if (index == 0) 5.dp else 17.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (index == 0) Color(0xFFE5CBD2) else Color(0xFF25232A)),
                    )
                }
            }
        },
    ) {
        Text(
            stringResource(R.string.true_black_amoled_description),
            style = CaptionStyle,
            color = Color.White.copy(alpha = .65f),
        )
    }
}

@Composable
internal fun ArtworkBackgroundSection() {
    val (saved, setStrength) = rememberPreference(
        com.bhavishyadalal.pippo.constants.PlayerArtworkBackgroundStrengthKey,
        com.bhavishyadalal.pippo.ui.player.customize.DefaultPlayerArtworkBackgroundStrength,
    )
    var strength by remember(saved) { mutableFloatStateOf(saved.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f) }
    CustomiseSliderCard(
        title = stringResource(R.string.player_artwork_background_strength),
        startLabel = stringResource(R.string.player_artwork_background_black),
        endLabel = stringResource(R.string.player_artwork_background_full),
        valueText = stringResource(R.string.player_artwork_background_percent, (strength * 100).roundToInt()),
        fraction = strength,
        onFractionChange = { strength = (it * 20).roundToInt() / 20f },
        onValueChangeFinished = { setStrength(strength) },
        preview = {
            Box(Modifier.fillMaxWidth().height(94.dp).clip(RoundedCornerShape(16.dp))) {
                Box(
                    Modifier.matchParentSize()
                        .dimPlayerArtworkBackground(strength)
                        .background(
                            Brush.linearGradient(listOf(Color(0xFFF9F7F4), Color(0xFFDBD7D8), Color(0xFFF5F3EF))),
                        ),
                )
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        Modifier.size(58.dp).clip(RoundedCornerShape(11.dp)).background(Color(0xFFF8F6F2)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(25.dp).clip(CircleShape).background(Color(0xFF242329)))
                    }
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.fillMaxWidth(.58f).height(6.dp).clip(CircleShape).background(Color.White))
                        Box(Modifier.fillMaxWidth(.36f).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = .74f)))
                        Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = .55f)))
                    }
                }
            }
        },
    )
}

// blur on things themselves, apart from the glass: lyric lines, the cover zooming away, title morphs, menus, page wipes
@Composable
internal fun ElementBlurSection(modifier: Modifier = Modifier) {
    val (elementBlur, onElementBlur) = rememberPreference(ElementBlurKey, defaultValue = false)
    EffectCard(
        title = stringResource(R.string.customise_element_blur),
        checked = elementBlur,
        onCheckedChange = onElementBlur,
        preview = { ElementBlurPreview() },
        modifier = modifier,
    ) {
        Text(
            text = stringResource(R.string.customise_element_blur_desc),
            style = CaptionStyle,
            color = Color.White.copy(alpha = 0.5f),
        )
    }
}

// every animation in the app: off stops them all, the speed sits on top of android's own animation scale
@Composable
internal fun AnimationSection(modifier: Modifier = Modifier) {
    val (enabled, onEnabled) = rememberPreference(EnableElementBlurAnimatorKey, defaultValue = true)
    val (speed, onSpeed) = rememberPreference(AnimationSpeedKey, defaultValue = 1.5f)
    val haptic = LocalHapticFeedback.current
    val stops = AnimationSpeeds
    val index = stops.indexOfFirst { it >= speed - 0.01f }.takeIf { it >= 0 } ?: stops.lastIndex

    Column(modifier.fillMaxWidth()) {
        EffectCard(
            title = stringResource(R.string.appearance_animation),
            checked = enabled,
            onCheckedChange = onEnabled,
            value = if (enabled) animationSpeedLabel(speed) else stringResource(R.string.customise_off),
            preview = { AnimationPreview() },
        ) {
            Text(
                text = stringResource(if (speed == 1f) R.string.customise_animation_follows else R.string.customise_animation_on_top),
                style = CaptionStyle,
                color = Color.White.copy(alpha = 0.5f),
            )
        }
        Spacer(Modifier.height(11.dp))
        CustomiseSliderCard(
            title = stringResource(R.string.customise_animation_speed),
            valueText = animationSpeedLabel(speed),
            startLabel = stringResource(R.string.customise_slower),
            endLabel = stringResource(R.string.customise_faster),
            fraction = index / stops.lastIndex.toFloat(),
            onFractionChange = { f ->
                val next = stops[(f * stops.lastIndex).roundToInt()]
                if (next != speed) {
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    onSpeed(next)
                }
            },
            enabled = enabled,
        )
    }
}

// the four lyric styles to swipe through, each singing on its card as it really would, with the readings and the translation they're drawn with under them
@Composable
internal fun LyricsStyleSection(modifier: Modifier = Modifier) {
    val (style, onStyle) = rememberEnumPreference(LyricsMotionStyleKey, defaultValue = LyricsMotionStyle.MOTION)
    val names = LyricsMotionStyle.entries.associateWith { stringResource(lyricStyleNameRes(it)) }
    Column(modifier.fillMaxWidth()) {
        StylePagerSection(
            category = stringResource(R.string.customise_lyrics_animation),
            styles = LyricsMotionStyle.entries,
            selected = style,
            nameOf = { names.getValue(it) },
            onSelect = onStyle,
        ) { LyricsStylePreview(it) }
        Spacer(Modifier.height(11.dp))
        LyricsReadingToggles(Modifier.padding(horizontal = CustomisePageMargin))
    }
}

// romanisation, the romanisation as the line itself and translation, what every style draws under and over its words, plus the lyrics floating over other apps
@Composable
private fun LyricsReadingToggles(modifier: Modifier = Modifier) {
    val languages = com.bhavishyadalal.pippo.ui.player.RomanizeLanguageKeys.map { rememberPreference(it, defaultValue = true) }
    val romanize = languages.any { it.value }
    val (asMain, onAsMain) = rememberPreference(com.bhavishyadalal.pippo.constants.LyricsRomanizeAsMainKey, defaultValue = false)
    val (translate, onTranslate) = rememberPreference(com.bhavishyadalal.pippo.constants.TranslateLyricsKey, defaultValue = false)
    val (floating, onFloating) = com.bhavishyadalal.pippo.floating.rememberFloatingLyricsSwitch()
    com.bhavishyadalal.pippo.ui.screens.audiolab.LabCard(padding = 20.dp, modifier = modifier) {
        com.bhavishyadalal.pippo.ui.screens.audiolab.LabToggleRow(
            title = stringResource(R.string.customise_lyrics_romanisation),
            subtitle = stringResource(R.string.customise_lyrics_romanisation_desc),
            checked = romanize,
            onCheckedChange = { on -> languages.forEach { it.value = on } },
        )
        com.bhavishyadalal.pippo.ui.screens.audiolab.LabToggleRow(
            title = stringResource(R.string.settings_romanize_as_main),
            subtitle = stringResource(R.string.settings_romanize_as_main_desc),
            checked = asMain,
            onCheckedChange = onAsMain,
            enabled = romanize,
        )
        com.bhavishyadalal.pippo.ui.screens.audiolab.LabToggleRow(
            title = stringResource(R.string.customise_lyrics_translation),
            subtitle = stringResource(R.string.customise_lyrics_translation_desc),
            checked = translate,
            onCheckedChange = { on ->
                onTranslate(on)
                // takes effect on the song playing now, not only from the next one
                if (on) com.bhavishyadalal.pippo.lyrics.LyricsTranslationHelper.triggerManualTranslation() else com.bhavishyadalal.pippo.lyrics.LyricsTranslationHelper.triggerClearTranslations()
            },
        )
        com.bhavishyadalal.pippo.ui.screens.audiolab.LabToggleRow(
            title = stringResource(R.string.settings_floating_lyrics),
            subtitle = stringResource(R.string.settings_floating_lyrics_desc),
            checked = floating,
            onCheckedChange = onFloating,
        )
    }
}

// a lyric style's name in the app's language
private fun lyricStyleNameRes(style: LyricsMotionStyle): Int = when (style) {
    LyricsMotionStyle.MOTION -> R.string.appearance_style_1
    LyricsMotionStyle.LEGACY -> R.string.appearance_style_2
    LyricsMotionStyle.BORING -> R.string.customise_style_boring
    LyricsMotionStyle.PLAIN -> R.string.customise_style_plain
}

// the phone's status bar over the open player
@Composable
internal fun TopBarSection(modifier: Modifier = Modifier) {
    val (shown, onShown) = rememberPreference(PlayerStatusBarKey, defaultValue = PlayerStatusBarDefault)
    Column(modifier.fillMaxWidth()) {
        EffectCard(
            title = stringResource(R.string.customise_top_bar),
            checked = shown,
            onCheckedChange = onShown,
            preview = { StatusBarPreview(shown) },
        ) {
            Text(
                text = stringResource(R.string.customise_top_bar_desc),
                style = CaptionStyle,
                color = Color.White.copy(alpha = 0.5f),
            )
        }
    }
}

// the phone's navigation bar under the open player
@Composable
internal fun BottomBarSection(modifier: Modifier = Modifier) {
    val (shown, onShown) = rememberPreference(PlayerNavBarKey, defaultValue = PlayerNavBarDefault)
    EffectCard(
        title = stringResource(R.string.customise_bottom_bar),
        checked = shown,
        onCheckedChange = onShown,
        floatingPreview = true,
        preview = { NavBarPreview(shown) },
        modifier = modifier,
    ) {
        Text(
            text = stringResource(R.string.customise_bottom_bar_desc),
            style = CaptionStyle,
            color = Color.White.copy(alpha = 0.5f),
        )
    }
}

// a card with a switch in its corner, what it controls on the left and a live preview peeking up on the right
@Composable
private fun EffectCard(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    previewWidth: androidx.compose.ui.unit.Dp = PreviewWidth,
    floatingPreview: Boolean = false,
    canReset: Boolean = false,
    onReset: (() -> Unit)? = null,
    preview: @Composable BoxScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(StyleCardHeight)
            .clip(CardShape)
            .background(LabColors.Card),
    ) {
        PreviewFrame(
            modifier = Modifier.align(Alignment.BottomEnd),
            width = previewWidth,
            top = 58.dp,
            floating = floatingPreview,
            content = preview,
        )
        CardTitle(title = title, canReset = canReset, onReset = onReset)
        AppSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 16.dp, end = 18.dp),
        )
        Column(
            modifier = Modifier.padding(
                start = CardTextInset,
                top = 52.dp,
                end = previewWidth + 30.dp,
            ),
            content = content,
        )
        if (value != null) {
            BasicText(
                text = value,
                style = CardValueStyle,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = CardTextInset, bottom = 24.dp),
            )
        }
    }
}

// a dark pill with a small label and a shrunken switch, for a setting inside a card
@Composable
private fun PillSwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(PillShape)
            .background(LabColors.Row)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Text(title, style = PillTextStyle, color = Color.White, modifier = Modifier.weight(1f))
        Box(Modifier.size(width = 38.dp, height = 24.dp), contentAlignment = Alignment.Center) {
            AppSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                modifier = Modifier.requiredSize(52.dp, 32.dp).scale(0.72f),
            )
        }
    }
}

// a small two-way picker with a white pill sliding to the chosen side
@Composable
private fun MiniSegmented(options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, enabled: Boolean) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(LabColors.Card)
            .padding(2.dp),
    ) {
        val segment = maxWidth / options.size
        val offset by animateDpAsState(segment * selectedIndex, spring(dampingRatio = 0.82f, stiffness = 520f), label = "miniSegment")
        Box(
            Modifier
                .offset(x = offset)
                .width(segment)
                .fillMaxHeight()
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { index, label ->
                val color by animateColorAsState(
                    if (index == selectedIndex) Color.Black else Color.White,
                    tween(160),
                    label = "miniSegmentText",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(remember { MutableInteractionSource() }, null, enabled = enabled) { onSelect(index) },
                ) {
                    Text(label, style = PillTextStyle, color = color)
                }
            }
        }
    }
}

@Composable
internal fun SilverSongTitleSection() {
    val (enabled, onEnabled) = rememberPreference(
        com.bhavishyadalal.pippo.constants.SilverSongTitleKey,
        defaultValue = false,
    )
    val (storedSpeed, onSpeed) = rememberPreference(SilverSongTitleSpeedKey, defaultValue = 1f)
    val speed = storedSpeed.takeIf { it.isFinite() }?.coerceIn(0.5f, 3f) ?: 1f
    val haptic = LocalHapticFeedback.current
    Column {
        EffectCard(
            title = stringResource(R.string.customise_silver_song_title),
            checked = enabled,
            onCheckedChange = onEnabled,
            preview = {
                val onScreen = androidx.compose.runtime.remember { mutableStateOf(false) }
                val held = com.bhavishyadalal.pippo.ui.screens.audiolab.rememberPicturesHeld(onScreen)
                val flowing = if (enabled && !held.value && com.bhavishyadalal.pippo.ui.utils.AppMotion.durationScale.scaleFactor > 0f) Modifier.silverSweep("One Kiss", repeat = true, speed = speed) else Modifier
                Text(
                    text = "One Kiss",
                    modifier = Modifier.align(Alignment.Center)
                        .trackOnScreen(onScreen)
                        .then(flowing),
                    color = Color(0xFFBCC6D4),
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            },
        ) {
            Text(
                text = stringResource(R.string.customise_silver_song_title_desc),
                style = CaptionStyle,
                color = Color.White.copy(alpha = 0.65f),
            )
        }
        Spacer(Modifier.height(11.dp))
        CustomiseSliderCard(
            title = stringResource(R.string.customise_silver_flow_speed),
            startLabel = "0.5×",
            endLabel = "3×",
            fraction = (speed - 0.5f) / 2.5f,
            onFractionChange = { fraction ->
                val next = (2 + (fraction * 10).roundToInt()) / 4f
                if (next != speed) {
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    onSpeed(next)
                }
            },
            valueText = animationSpeedLabel(speed),
            enabled = enabled,
        )
    }
}
