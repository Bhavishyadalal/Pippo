package com.bhavishyadalal.pippo.playback

import android.content.Context
import android.util.Base64
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest

/** Durable intent for the two-step Media3 remove/add operation. */
@UnstableApi
internal class DownloadReplacementJournal(context: Context) {
    private val records = context.getSharedPreferences("download_replacements", Context.MODE_PRIVATE)

    @Synchronized
    fun record(request: DownloadRequest): Boolean =
        records.edit().putString(request.id, Base64.encodeToString(request.data, Base64.NO_WRAP)).commit()

    @Synchronized
    fun clear(request: DownloadRequest) {
        val value = Base64.encodeToString(request.data, Base64.NO_WRAP)
        if (records.getString(request.id, null) == value) records.edit().remove(request.id).apply()
    }

    fun contains(id: String): Boolean = records.contains(id)

    @Synchronized
    fun pending(): List<DownloadRequest> = records.all.mapNotNull { (id, value) ->
        val bytes = try {
            Base64.decode(value as? String ?: return@mapNotNull null, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return@mapNotNull null
        }
        if (bytes.downloadPolicy()?.attemptId == null) return@mapNotNull null
        DownloadRequest.Builder(id, id.toUri()).setCustomCacheKey(id).setData(bytes).build()
    }
}
