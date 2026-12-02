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
    fun record(request: DownloadRequest): Boolean {
        if (contains(request.id)) return false
        val value = Base64.encodeToString(request.data, Base64.NO_WRAP)
        if (decode(request.id, value) == null) return false
        if (records.edit().putString(request.id, value).commit()) return true
        // SharedPreferences can update its in-memory value even when disk writes fail.
        // No destructive command has been issued, so retire this uncommitted intent.
        records.edit().remove(request.id).apply()
        return false
    }

    @Synchronized
    fun clear(request: DownloadRequest) {
        val value = Base64.encodeToString(request.data, Base64.NO_WRAP)
        if (records.all[request.id] != value) return
        if (!records.edit().remove(request.id).commit()) {
            records.edit().putString(request.id, value).apply()
            android.util.Log.w("DownloadJournal", "Replacement retirement was not durable")
        }
    }

    /** A user cancellation is durable before the removal callback may requeue. */
    @Synchronized
    fun cancel(id: String): Boolean {
        val previous = records.all[id] as? String ?: return true
        if (records.edit().remove(id).commit()) return true
        // Cancellation was not durable. Keep a recoverable in-memory record.
        records.edit().putString(id, previous).apply()
        return false
    }

    @Synchronized
    fun contains(id: String): Boolean {
        if (!records.contains(id)) return false
        val value = records.all[id] ?: return false
        if (decode(id, value) != null) return true
        // Invalid metadata never reserves a song; no media bytes are touched.
        records.edit().remove(id).apply()
        return false
    }

    @Synchronized
    fun pending(): List<DownloadRequest> {
        val invalid = mutableListOf<String>()
        val requests = records.all.mapNotNull { (id, value) ->
            decode(id, value).also { if (it == null) invalid += id }
        }
        if (invalid.isNotEmpty()) {
            val editor = records.edit()
            invalid.forEach { editor.remove(it) }
            editor.apply()
        }
        return requests
    }

    private fun decode(id: String, value: Any?): DownloadRequest? {
        if (id.isBlank()) return null
        val encoded = value as? String ?: return null
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            if (bytes.downloadPolicy()?.attemptId.isNullOrBlank()) return null
            DownloadRequest.Builder(id, id.toUri()).setCustomCacheKey(id).setData(bytes).build()
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
