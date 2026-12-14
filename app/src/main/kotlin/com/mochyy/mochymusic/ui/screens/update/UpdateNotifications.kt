// At most three reminders per APK, using the launch-time check without a background job.

package com.mochyy.mochymusic.ui.screens.update

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.core.updater.GithubRelease
import com.mochyy.mochymusic.ui.component.LocalZoomOutOverlayState

/** intent action the notification opens MainActivity with, it then shows the version sheet */
const val ActionOpenUpdate = "com.mochyy.mochymusic.action.OPEN_UPDATE"

private const val PrefsName = "update_notifications"
private const val KeyRelease = "release"
private const val KeyFirstSeenAt = "first_seen_at"
private const val KeyPosted = "posted"

private const val DayMs = 24L * 60 * 60 * 1000

/** when each reminder is due, counted from the first time this release was seen */
private val ReminderOffsets = longArrayOf(0L, 14 * DayMs, 90 * DayMs)

/** the same channel App.kt registers at startup */
private const val ChannelId = "updates"
private const val NotificationId = 1001

fun clearUpdateNotification(context: Context) {
    NotificationManagerCompat.from(context).cancel(NotificationId)
}

/** Called only for an applicable update after a launch-time check. */
fun maybeNotifyUpdate(context: Context, release: GithubRelease, now: Long = System.currentTimeMillis()) {
    val prefs = context.getSharedPreferences(PrefsName, Context.MODE_PRIVATE)
    val releaseKey = release.updateKey

    // a newer release than the one being tracked starts its own three reminders
    val sameRelease = prefs.getString(KeyRelease, null) == releaseKey
    val firstSeenAt = if (sameRelease) prefs.getLong(KeyFirstSeenAt, now) else now
    val posted = if (sameRelease) prefs.getInt(KeyPosted, 0) else 0

    val due = ReminderOffsets.count { now >= firstSeenAt + it }
    if (due <= posted) return

    // only count it as sent if it actually was (no permission = try again next launch)
    if (!postNotification(context, release, sameRelease)) return

    prefs.edit()
        .putString(KeyRelease, releaseKey)
        .putLong(KeyFirstSeenAt, firstSeenAt)
        // jump to however many are due, so missed reminders don't fire one per launch
        .putInt(KeyPosted, due)
        .apply()
}

private fun postNotification(context: Context, release: GithubRelease, reminder: Boolean): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
        return false
    }
    val manager = NotificationManagerCompat.from(context)
    if (!manager.areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = manager.getNotificationChannel(ChannelId) ?: return false
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
    }

    val intent = Intent(context, MainActivity::class.java)
        .setAction(ActionOpenUpdate)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val pending = PendingIntent.getActivity(
        context,
        NotificationId,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    val summary = if (release.isReplacement) context.getString(R.string.pippo_update_replacement_hint)
        else changelogSummaryLine(release.body).ifBlank { "Tap to see what's new." }
    val title = if (release.isReplacement) context.getString(R.string.pippo_update_replacement, release.version)
        else "Pippo ${release.version} is out"
    val notification = NotificationCompat.Builder(context, ChannelId)
        .setSmallIcon(R.drawable.mochy_notification)
        .setContentTitle(title)
        .setContentText(summary)
        .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
        .setContentIntent(pending)
        .setAutoCancel(true)
        .setOnlyAlertOnce(reminder)
        .build()

    return runCatching { manager.notify(NotificationId, notification) }.isSuccess
}

/** opens the version sheet each time requests goes up (MainActivity bumps it when launched from the notification), place inside PopupSheetHost's content */
@Composable
fun UpdateNotificationOpener(requests: Int, onOpenDevSpace: (Int) -> Unit = {}) {
    val popup = LocalZoomOutOverlayState.current
    val context = LocalContext.current
    LaunchedEffect(requests) {
        if (requests == 0) return@LaunchedEffect
        val state = com.mochyy.mochymusic.core.updater.refreshAppUpdate(context)
        popup.showUpdateSheet(state, onOpenDevSpace = { index ->
            popup.dismissAll()
            onOpenDevSpace(index)
        })
    }
}
