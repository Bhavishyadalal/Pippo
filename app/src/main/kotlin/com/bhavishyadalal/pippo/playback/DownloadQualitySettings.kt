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

internal object DownloadQualitySettings {
    private data class Pending(val quality: DownloadQuality, val committed: CompletableDeferred<Boolean>)
    private val pending = MutableStateFlow<Pending?>(null)
    private val displayed = MutableStateFlow<DownloadQuality?>(null)
    private var committed: DownloadQuality? = null
    private var started = false

    @Synchronized
    fun observe(context: Context): StateFlow<DownloadQuality?> {
        if (!started) {
            started = true
            val app = context.applicationContext as com.bhavishyadalal.pippo.App
            app.applicationScope.launch(Dispatchers.IO) {
                app.dataStore.data.retryPreferenceReads()
                    .map { it[DownloadQualityKey].toEnum(DownloadQuality.HIGH) }.distinctUntilChanged()
                    .collect { saved -> accept(saved) }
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
        val intent = Pending(quality, CompletableDeferred())
        pending.value = intent
        displayed.value = quality
        PreferencesCache.set(context.dataStore, DownloadQualityKey, quality.name, context,
            onCommitted = { finish(intent, true) }, onFailure = { finish(intent, false) })
    }

    @Synchronized
    private fun finish(intent: Pending, saved: Boolean) {
        intent.committed.complete(saved)
        if (!saved || committed == intent.quality) pending.compareAndSet(intent, null)
        displayed.value = pending.value?.quality ?: committed
    }

    suspend fun snapshot(context: Context): androidx.datastore.preferences.core.Preferences? {
        val intent = pending.value
        val saved = PreferencesCache.committedAfterWrites(context.dataStore)
        return saved.takeIf { intent?.committed?.await() != false }
    }
}
