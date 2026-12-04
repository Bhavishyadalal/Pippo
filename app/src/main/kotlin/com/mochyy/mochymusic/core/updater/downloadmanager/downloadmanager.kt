package com.mochyy.mochymusic.core.updater.downloadmanager

import android.content.Context
import com.mochyy.mochymusic.core.updater.UpdateState
import com.mochyy.mochymusic.core.updater.downloadApk as downloadVerifiedApk
import com.mochyy.mochymusic.core.updater.refreshAppUpdate
import kotlinx.coroutines.*
import java.io.File

/** Compatibility adapter for older callers; all bytes pass through the verified updater. */
class CustomDownloadManager {
    private var downloadJob: Job? = null

    fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (Float) -> Unit,
        onDownloadComplete: (File) -> Unit,
        onError: (String) -> Unit,
    ) {
        downloadJob?.cancel()
        downloadJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            val state = refreshAppUpdate(context.applicationContext, force = true) as? UpdateState.Available
            val release = state?.release
            if (release == null || release.apkUrl != apkUrl) {
                onError("No matching verified release")
                return@launch
            }
            downloadVerifiedApk(context.applicationContext, release, onProgress).fold(
                onSuccess = onDownloadComplete,
                onFailure = { onError(it.message ?: "Update failed") },
            )
        }
    }

    fun pauseDownload() = cancelDownload()

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }
}
