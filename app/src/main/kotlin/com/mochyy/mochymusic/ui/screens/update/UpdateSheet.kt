package com.mochyy.mochymusic.ui.screens.update

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.mochyy.mochymusic.BuildConfig
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.core.updater.GithubRelease
import com.mochyy.mochymusic.core.updater.UpdateChannel
import com.mochyy.mochymusic.core.updater.UpdateState
import com.mochyy.mochymusic.core.updater.appUpdateState
import com.mochyy.mochymusic.core.updater.refreshAppUpdate
import com.mochyy.mochymusic.core.updater.canInstallPackages
import com.mochyy.mochymusic.ui.brand.PippoAppBadge
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mochyy.mochymusic.core.updater.canLeaveNightly
import com.mochyy.mochymusic.core.updater.installedIsNightly
import com.mochyy.mochymusic.core.updater.saveUpdateChannel
import com.mochyy.mochymusic.core.updater.updateChannel
import com.mochyy.mochymusic.core.updater.apkFileFor
import com.mochyy.mochymusic.core.updater.downloadApk
import com.mochyy.mochymusic.core.updater.formatBytes
import com.mochyy.mochymusic.core.updater.getLatestRelease
import com.mochyy.mochymusic.core.updater.getPreviousRelease
import com.mochyy.mochymusic.core.updater.installApk
import com.mochyy.mochymusic.core.updater.UpdateTransfer
import com.mochyy.mochymusic.core.updater.isDownloaded
import com.mochyy.mochymusic.core.updater.isNewerThanInstalled
import com.mochyy.mochymusic.core.updater.parseFullVersion
import com.mochyy.mochymusic.ui.component.ReleaseChannelBadge
import com.mochyy.mochymusic.ui.component.PopupSheetState
import com.mochyy.mochymusic.ui.component.pressBounce
import com.mochyy.mochymusic.ui.player.menu.MenuRowSurface
import com.mochyy.mochymusic.ui.player.menu.MenuSurface
import com.mochyy.mochymusic.ui.screens.donate.showSupportSheet
import kotlinx.coroutines.launch
import com.mochyy.mochymusic.ui.component.RemoteFocus

@Composable
fun rememberUpdateState(): androidx.compose.runtime.State<UpdateState> {
    return appUpdateState.collectAsStateWithLifecycle()
}

/** shows the app version sheet as a PopupSheet, see docs/popup-sheet.skill.md */
fun PopupSheetState.showUpdateSheet(updateState: UpdateState, onOpenDevSpace: (Int) -> Unit = {}) {
    val popup = this
    show { UpdateSheetContent(initialState = updateState, popup = popup, onOpenDevSpace = onOpenDevSpace) }
}

private fun PopupSheetState.showUpdateDetailSheet(release: GithubRelease) {
    val popup = this
    popup.show {
        UpdateDetailContent(
            release = release,
            // pushed on top of the version sheet, so back just pops down to it again
            onBack = popup::dismiss,
            // locks this same sheet during a download, re-showing it locked would push a second copy with fresh state
            onLocked = popup::setLocked,
            onCredits = { popup.showAboutSheet() },
        )
    }
}

@Composable
internal fun SheetPrimaryButton(text: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .pressBounce(interaction, pressedScale = 0.97f)
            .fillMaxWidth()
            .height(50.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.26f))
            .clickable(interactionSource = interaction, indication = RemoteFocus, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
    }
}

private val StableGreen = Color(0xFF9CF58A)
private const val StableLabel = "STABLE"

/** "8.1.0 build#1165" -> "8.1.0", "8.0.2 (1100)" -> "8.0.2" */
internal fun shortVersion(version: String): String = version.substringBefore(' ')

/** the app version sheet: the app, the version you're on and its channel, what's newer, and what you can do about it */
@Composable
private fun ColumnScope.UpdateSheetContent(
    initialState: UpdateState,
    popup: PopupSheetState,
    onOpenDevSpace: (Int) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var channel by remember { mutableStateOf(updateChannel(context)) }
    val sharedState by rememberUpdateState()
    val activeTransfer by UpdateTransfer.state.collectAsStateWithLifecycle()
    var checking by remember { mutableStateOf(false) }
    val state = if (checking) UpdateState.Checking else sharedState
    // the newest plain release, which decides the badge and whether a nightly may switch back
    var latestRelease by remember { mutableStateOf<GithubRelease?>(null) }
    var previous by remember { mutableStateOf<GithubRelease?>(null) }

    var refreshRevision by remember { mutableStateOf(0L) }
    var manualRefresh by remember { mutableStateOf(false) }
    // Every refresh is owned by its channel and revision. A manual check
    // replaces the earlier effect rather than launching a competing writer.
    LaunchedEffect(channel, refreshRevision) {
        val requestedChannel = channel
        val revision = refreshRevision
        checking = true
        try {
            refreshAppUpdate(context, force = manualRefresh)
            if (channel == requestedChannel && refreshRevision == revision) {
                getLatestRelease(UpdateChannel.Release).onSuccess { latestRelease = it }
            }
        } finally {
            if (channel == requestedChannel && refreshRevision == revision) checking = false
        }
    }
    val checkAgain: () -> Unit = {
        if (state !is UpdateState.Checking) {
            checking = true
            manualRefresh = true
            refreshRevision++
        }
    }
    fun switchTo(target: UpdateChannel) {
        saveUpdateChannel(context, target)
        checking = true
        previous = null
        manualRefresh = false
        refreshRevision++
        channel = target
    }

    val installed = shortVersion(BuildConfig.VERSION_NAME)
    Box(Modifier.fillMaxWidth()) {
        // centred just inside the sheet's top-right corner so its edge cuts the ring off, no size of its own so it never pushes content around
        VersionRing(
            text = "Pippo $installed",
            modifier = Modifier
                .align(Alignment.TopEnd)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = Constraints.Infinity, maxHeight = Constraints.Infinity))
                    layout(0, 0) {
                        placeable.place(x = (-195).dp.roundToPx(), y = (-134).dp.roundToPx())
                    }
                },
        )

        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(MenuRowSurface),
                contentAlignment = Alignment.Center,
            ) {
                PippoAppBadge(Modifier.size(64.dp))
            }

            Spacer(Modifier.height(14.dp))
            Text("Pippo", fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    installed,
                    fontSize = 44.sp,
                    lineHeight = 46.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-2).sp,
                )
                ChannelBadge(latestRelease)
            }

            Spacer(Modifier.height(16.dp))
            UpdateStatusCard(
                state = state,
                onUpdate = { popup.showUpdateDetailSheet(it) },
                onRetry = checkAgain,
            )

            val offered = (sharedState as? UpdateState.Available)?.release
            activeTransfer.release?.takeIf {
                (activeTransfer.running || (activeTransfer.ready && sharedState is UpdateState.Failed)) &&
                    (offered == null || !activeTransfer.owns(offered))
            }?.let { active ->
                Spacer(Modifier.height(10.dp))
                ActionRow(
                    icon = R.drawable.update,
                    label = stringResource(R.string.pippo_update_active_transfer),
                    onClick = { popup.showUpdateDetailSheet(active) },
                )
            }
            Spacer(Modifier.height(22.dp))
            Text(stringResource(R.string.update_actions), fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionRow(
                    icon = R.drawable.refresh,
                    label = if (state is UpdateState.Checking) stringResource(
                                R.string.update_checking,
                            ) else stringResource(R.string.update_check_for_update),
                    spinning = state is UpdateState.Checking,
                    onClick = checkAgain,
                )
                AnimatedVisibility(
                    visible = previous != null,
                    enter = expandVertically(spring(dampingRatio = 0.85f, stiffness = 420f)) + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    previous?.let { older ->
                        ActionRow(
                            icon = R.drawable.history,
                            label = stringResource(R.string.update_downgrade_to, shortVersion(older.version)),
                            onClick = { popup.showUpdateDetailSheet(older) },
                        )
                    }
                }
                if (channel == UpdateChannel.Release) {
                    ActionRow(
                        icon = R.drawable.bedtime,
                        label = stringResource(R.string.pippo_update_beta_channel),
                        onClick = { popup.showPathChangeSheet(toNightly = true) { switchTo(UpdateChannel.Nightly) } },
                    )
                } else {
                    val canLeave = canLeaveNightly(latestRelease)
                    ActionRow(
                        icon = R.drawable.update,
                        label = stringResource(R.string.pippo_update_stable_channel),
                        hint = if (canLeave) null else stringResource(R.string.channel_release_waits),
                        enabled = canLeave,
                        onClick = {
                            // nothing nightly installed yet, so there's nothing to warn about
                            if (installedIsNightly) {
                                popup.showPathChangeSheet(toNightly = false) { switchTo(UpdateChannel.Release) }
                            } else {
                                switchTo(UpdateChannel.Release)
                            }
                        },
                    )
                }
                ActionRow(
                    icon = R.drawable.info,
                    label = stringResource(R.string.pippo_update_credits),
                    onClick = { popup.showAboutSheet(onOpenDevSpace = onOpenDevSpace) },
                )
                ActionRow(
                    icon = R.drawable.info,
                    label = stringResource(R.string.pippo_update_releases),
                    onClick = { context.openUrl("https://github.com/Bhavishyadalal/Pippo/releases") },
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

/** Show a release channel when the installed build is a nightly or a known stable release. */
@Composable
private fun ChannelBadge(latestRelease: GithubRelease?) {
    val aheadOfReleases = latestRelease != null &&
        parseFullVersion(latestRelease.version).copy(buildNumber = 0) < parseFullVersion(BuildConfig.VERSION_NAME).copy(buildNumber = 0)
    val label = when {
        installedIsNightly -> "BETA"
        BuildConfig.VERSION_NAME.contains("-beta", ignoreCase = true) -> "BETA"
        aheadOfReleases -> return
        else -> StableLabel
    }
    Spacer(Modifier.width(14.dp))
    AnimatedContent(
        targetState = label,
        transitionSpec = {
            (scaleIn(spring(dampingRatio = 0.5f, stiffness = 500f), initialScale = 0.6f) + fadeIn())
                .togetherWith(scaleOut(targetScale = 0.6f) + fadeOut())
        },
        label = "channelBadge",
    ) { text ->
        if (text == StableLabel) ReleaseChannelBadge(label = text, color = StableGreen) else ReleaseChannelBadge(label = text)
    }
}

/** the card under the version: what github said, and the one thing to do about it */
@Composable
private fun UpdateStatusCard(
    state: UpdateState,
    onUpdate: (GithubRelease) -> Unit,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MenuRowSurface)
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it::class },
            transitionSpec = {
                (fadeIn(tween(220, delayMillis = 80)) + slideInVertically(spring(dampingRatio = 0.8f, stiffness = 400f)) { it / 4 })
                    .togetherWith(fadeOut(tween(120)))
                    .using(SizeTransform(clip = false))
            },
            label = "updateStatus",
        ) { shown ->
            when (shown) {
                is UpdateState.Available -> StatusRow(
                    title = when {
                        shown.release.apkUrl == null -> stringResource(R.string.pippo_update_incompatible)
                        shown.release.isReplacement -> stringResource(R.string.pippo_update_replacement_status)
                        else -> stringResource(R.string.update_status_new_update)
                    },
                    big = shortVersion(shown.release.version),
                    action = stringResource(R.string.update_action_update_now),
                    onAction = { onUpdate(shown.release) },
                )
                UpdateState.Checking -> StatusRow(title = stringResource(R.string.update_status_looking), big = "…", pulsing = true)
                UpdateState.UpToDate -> StatusRow(title = stringResource(R.string.update_status_latest), big = stringResource(R.string.update_status_all_good))
                is UpdateState.Failed -> StatusRow(
                    title = stringResource(R.string.update_status_failed),
                    big = stringResource(R.string.update_status_offline),
                    action = stringResource(R.string.update_action_try_again),
                    onAction = onRetry,
                )
            }
        }
    }
}

@Composable
private fun StatusRow(
    title: String,
    big: String,
    action: String? = null,
    onAction: () -> Unit = {},
    pulsing: Boolean = false,
) {
    val pulse = if (pulsing) {
        rememberInfiniteTransition(label = "statusPulse").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "statusPulseAlpha",
        )
    } else {
        null
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
            Text(
                big,
                fontSize = 40.sp,
                lineHeight = 42.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1.8).sp,
                maxLines = 1,
                modifier = Modifier.graphicsLayer { alpha = pulse?.value ?: 1f },
            )
        }
        if (action != null) {
            val interaction = remember { MutableInteractionSource() }
            Text(
                action,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 0.6.sp,
                modifier = Modifier
                    .pressBounce(interaction)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.2f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    .clickable(interactionSource = interaction, indication = RemoteFocus, onClick = onAction)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            )
        }
    }
}

/** a row under actions: a light disc with the icon, then the label, dimmed ones can't be tapped */
@Composable
private fun ActionRow(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    hint: String? = null,
    enabled: Boolean = true,
    spinning: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val contentAlpha = if (enabled) 1f else 0.4f
    val spin = remember { Animatable(0f) }
    LaunchedEffect(spinning) {
        if (spinning) {
            while (true) {
                spin.animateTo(spin.value + 360f, tween(900, easing = LinearEasing))
            }
        } else {
            // finish the turn it's on instead of snapping back
            val rest = (spin.value / 360f).let { kotlin.math.ceil(it) * 360f }
            spin.animateTo(rest, spring(dampingRatio = 0.7f, stiffness = 300f))
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .pressBounce(interaction, pressedScale = 0.97f)
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MenuRowSurface.copy(alpha = if (enabled) 1f else 0.6f))
            .clickable(enabled = enabled, interactionSource = interaction, indication = RemoteFocus, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .graphicsLayer { alpha = contentAlpha }
                .size(28.dp)
                .clip(CircleShape)
                .background(Color(0xFFDADADA)),
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = Color(0xFF1C1C1E),
                modifier = Modifier
                    .size(17.dp)
                    .graphicsLayer { rotationZ = spin.value },
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            label,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp,
            color = Color.White.copy(alpha = contentAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (hint != null) {
            Text(hint, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.4f))
        }
    }
}

const val UpdateHeadline = "Theres an update~!"

@Composable
private fun ColumnScope.UpdateDetailContent(
    release: GithubRelease,
    onBack: () -> Unit,
    onLocked: (Boolean) -> Unit,
    onCredits: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val transfer by UpdateTransfer.state.collectAsStateWithLifecycle()
    val owned = transfer.owns(release)
    val downloading = transfer.running && owned
    val ready = !downloading && isDownloaded(context, release)
    val error = transfer.error.takeIf { owned }
    val progress = if (owned) transfer.progress else 0f

    // a tv remote starts on Install, the back row at the top would close this the moment OK is pressed
    val installFocus = remember { FocusRequester() }
    val remote = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    LaunchedEffect(Unit) {
        if (remote && release.apkUrl != null) runCatching { installFocus.requestFocus() }
    }


    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = !downloading,
                interactionSource = remember { MutableInteractionSource() },
                indication = RemoteFocus,
                onClick = onBack,
            )
            .padding(vertical = 4.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.arrow_back),
            contentDescription = stringResource(R.string.update_back_desc),
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            painter = painterResource(R.drawable.ic_mochy_mark),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = if (release.isReplacement) stringResource(R.string.pippo_update_replacement, release.version) else release.title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }

    Spacer(modifier = Modifier.height(16.dp))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MenuRowSurface)
            .padding(16.dp)
            .animateContentSize()
    ) {
        if (release.isReplacement) {
            Text(stringResource(R.string.pippo_update_replacement_hint), fontSize = 14.sp)
            Spacer(modifier = Modifier.height(12.dp))
        }
        Text(text = stringResource(R.string.update_changelog), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(4.dp))
        ChangelogMarkdown(
            markdown = release.body,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            strongColor = MaterialTheme.colorScheme.onSurface,
        )
    }

    Spacer(modifier = Modifier.height(18.dp))

    Text(
        text = stringResource(R.string.update_to_be_installed),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(modifier = Modifier.height(8.dp))

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MenuRowSurface)
            .padding(14.dp)
    ) {
        AppIconImage(modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)))
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = release.apkName ?: "Pippo.apk",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${BuildConfig.APPLICATION_ID} · ${formatBytes(release.apkSizeBytes)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    error?.let {
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
    }

    Spacer(modifier = Modifier.height(18.dp))

    val animatedProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(durationMillis = 120),
        label = "downloadProgress",
    )
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(50))
            .background(MenuRowSurface)
            .focusRequester(installFocus)
            .clickable(
                // stays pressable while downloading, so a tv remote resting on it isn't thrown off the sheet
                enabled = release.apkUrl != null,
                interactionSource = remember { MutableInteractionSource() },
                indication = RemoteFocus,
                onClick = {
                    if (transfer.running) return@clickable
                    UpdateTransfer.start(context, release, install = ready)
                },
            )
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .fillMaxWidth(fraction = animatedProgress)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
        )
        Text(
            text = when {
                downloading -> stringResource(R.string.update_downloading_progress, (animatedProgress * 100).toInt())
                transfer.running -> stringResource(R.string.pippo_update_other_active)
                release.apkUrl == null -> stringResource(R.string.update_no_apk)
                ready -> stringResource(R.string.pippo_update_install)
                 else -> stringResource(R.string.pippo_update_download)
            },
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }

    Spacer(modifier = Modifier.height(10.dp))

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(50))
            .background(MenuRowSurface)
            .clickable(
                enabled = !downloading,
                interactionSource = remember { MutableInteractionSource() },
                indication = RemoteFocus,
                onClick = { context.openUrl(release.htmlUrl) },
            )
    ) {
        Text(text = stringResource(R.string.update_open_web), fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
    Spacer(modifier = Modifier.height(10.dp))
    if (downloading) SheetPrimaryButton(stringResource(R.string.pippo_update_cancel), UpdateTransfer::cancel)
    if (!downloading) SheetPrimaryButton(stringResource(R.string.pippo_update_credits), onCredits)
    }
}

internal fun android.content.Context.openUrl(url: String) {
    runCatching {
        startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

@Composable
internal fun AppIconImage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val icon = remember(context) {
        runCatching {
            context.packageManager
                .getApplicationIcon(context.packageName)
                .toBitmap(width = 192, height = 192)
                .asImageBitmap()
        }.getOrNull()
    }

    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = modifier)
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier.background(MenuSurface),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_launcher_mark),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(0.6f),
            )
        }
    }
}
