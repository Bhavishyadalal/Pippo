package com.bhavishyadalal.pippo.playback

import android.content.Context
import com.bhavishyadalal.pippo.constants.DownloadQuality
import com.bhavishyadalal.pippo.constants.DownloadQualityKey
import com.bhavishyadalal.pippo.extensions.toEnum
import com.bhavishyadalal.pippo.utils.PreferencesCache
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.retryPreferenceReads
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

internal object DownloadQualitySettings {
    private data class Pending(val quality: DownloadQuality, val committed: CompletableDeferred<Boolean>)
    private val pending = MutableStateFlow<Pending?>(null)
    private val displayed = MutableStateFlow<DownloadQuality?>(null)
    private var committed: DownloadQuality? = null
    private var observer: Job? = null
    private const val WriteTimeoutMs = 10_000L
    private const val SnapshotTimeoutMs = 15_000L

    @Synchronized
    fun observe(context: Context): StateFlow<DownloadQuality?> {
        if (observer?.isActive != true) {
            val app = context.applicationContext as com.bhavishyadalal.pippo.App
            PreferencesCache.loaded()?.let { accept(it[DownloadQualityKey].toEnum(DownloadQuality.HIGH)) }
            observer = app.applicationScope.launch(Dispatchers.IO) {
                while (isActive) {
                    try {
                        app.dataStore.data.retryPreferenceReads()
                            .map { it[DownloadQualityKey].toEnum(DownloadQuality.HIGH) }.distinctUntilChanged()
                            .collect { saved -> accept(saved) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("PippoSettings", "Download quality observer failed", error)
                    }
                    delay(1_000L)
                }
            }
        }
        return displayed
    }

    @Synchronized
    private fun accept(saved: DownloadQuality) {
        committed = saved
        val intent = pending.value
        if (intent?.quality == saved && intent.committed.isCompleted) pending.value = null
        displayed.value = pending.value?.quality ?: saved
    }

    @Synchronized
    fun select(context: Context, quality: DownloadQuality) {
        val app = context.applicationContext as com.bhavishyadalal.pippo.App
        observe(app)
        val intent = Pending(quality, CompletableDeferred())
        val deadline = android.os.SystemClock.elapsedRealtime() + WriteTimeoutMs
        pending.value = intent
        displayed.value = quality
        // The shared writer keeps this choice ordered with other settings, but a
        // stalled unrelated command cannot leave this selection pending forever.
        PreferencesCache.set(app.dataStore, DownloadQualityKey, quality.name,
            deadlineElapsedMs = deadline,
            onCommitted = { finish(app, intent, true) },
            onFailure = { finish(app, intent, false) })
        app.applicationScope.launch(Dispatchers.IO) {
            delay((deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (!intent.committed.isCompleted) finish(app, intent, false)
            else if (intent.committed.await()) confirmAcknowledged(intent)
        }
    }

    @Synchronized
    private fun confirmAcknowledged(intent: Pending) {
        // The writer has durably acknowledged the exact choice even if a slow
        // preference observer has not yet delivered it. Do not clear a newer choice.
        if (pending.value !== intent) return
        committed = intent.quality
        pending.value = null
        displayed.value = intent.quality
    }

    @Synchronized
    private fun finish(app: com.bhavishyadalal.pippo.App, intent: Pending, saved: Boolean) {
        // A late completion cannot resurrect a timed-out or superseded UI intent.
        // The observer still reflects the actual store if a write crossed its deadline.
        if (!intent.committed.complete(saved)) return
        if (saved) {
            if (committed == intent.quality) pending.compareAndSet(intent, null)
        } else if (pending.compareAndSet(intent, null)) {
            app.applicationScope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(app, com.bhavishyadalal.pippo.R.string.pippo_settings_save_failed,
                    android.widget.Toast.LENGTH_LONG).show()
            }
        }
        displayed.value = pending.value?.quality ?: committed
    }

    suspend fun snapshot(context: Context): androidx.datastore.preferences.core.Preferences? =
        withTimeoutOrNull(SnapshotTimeoutMs) {
            // Await the captured selection BEFORE enqueuing the read barrier. Otherwise
            // a concurrent select can publish its Pending before submitting its write,
            // and a barrier can read the old quality even though that write later succeeds.
            val intent = pending.value
            if (intent?.committed?.await() == false) return@withTimeoutOrNull null
            PreferencesCache.committedAfterWrites(context.dataStore)
        }

}
