package com.mochyy.mochymusic.core.updater.downloadmanager

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mochyy.mochymusic.core.updater.UpdateState
import com.mochyy.mochymusic.core.updater.downloadApk
import com.mochyy.mochymusic.core.updater.formatBytes
import com.mochyy.mochymusic.core.updater.refreshAppUpdate
import kotlinx.coroutines.CancellationException

/** Compatibility with previously queued update work. No arbitrary URL or archive extraction. */
class UpdateDownloadWorker(context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val url = inputData.getString("apk_url") ?: return Result.failure()
        val state = refreshAppUpdate(context, force = true) as? UpdateState.Available ?: return Result.failure()
        val release = state.release
        if (release.apkUrl != url || isStopped) return Result.failure()
        try {
            runCatching {
                DownloadNotificationManager.initialize(context)
                DownloadNotificationManager.showDownloadStarting(release.version, formatBytes(release.apkSizeBytes))
            }
            val file = downloadApk(context, release) { fraction ->
                val percent = (fraction * 100).toInt()
                runCatching { DownloadNotificationManager.updateDownloadProgress(percent, release.version) }
                setProgressAsync(workDataOf("progress" to fraction))
            }.getOrThrow()
            if (isStopped) return Result.failure()
            runCatching { DownloadNotificationManager.showDownloadComplete(release.version, file.absolutePath) }
            return Result.success(workDataOf("file_path" to file.absolutePath))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            runCatching { DownloadNotificationManager.showDownloadFailed(release.version, error.message ?: "Update failed") }
            return Result.failure()
        }
    }
}
