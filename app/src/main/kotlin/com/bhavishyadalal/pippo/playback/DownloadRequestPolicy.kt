package com.bhavishyadalal.pippo.playback

import android.content.Context
import androidx.core.net.toUri
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Download
import com.bhavishyadalal.pippo.constants.DownloadFolderKey
import com.bhavishyadalal.pippo.constants.DownloadProviderKey
import com.bhavishyadalal.pippo.constants.DownloadQuality
import com.bhavishyadalal.pippo.constants.DownloadQualityKey
import com.bhavishyadalal.pippo.extensions.toEnum
import org.json.JSONObject
import kotlinx.coroutines.launch

internal data class DownloadRequestPolicy(
    val title: String,
    val quality: DownloadQuality,
    val providerId: String?,
    val folder: String?,
    val attemptId: String?,
)

private const val Prefix = "\u0000pippo-download-v1\u0000"

@UnstableApi
internal suspend fun newSongDownload(context: Context, songId: String, title: String): DownloadRequest? =
    readDownloadSettings(context)?.let { buildDownloadRequest(songId, title, it) }

private suspend fun readDownloadSettings(context: Context): Preferences? =
    try {
        DownloadQualitySettings.snapshot(context)
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

@UnstableApi
internal fun buildDownloadRequest(songId: String, title: String, prefs: Preferences): DownloadRequest {
    val data = JSONObject()
        .put("attempt", java.util.UUID.randomUUID().toString())
        .put("title", title)
        .put("quality", prefs[DownloadQualityKey].toEnum(DownloadQuality.HIGH).name)
        .put("provider", prefs[DownloadProviderKey].orEmpty())
        .put("folder", prefs[DownloadFolderKey].orEmpty())
    return DownloadRequest.Builder(songId, songId.toUri())
        .setCustomCacheKey(songId)
        .setData((Prefix + data.toString()).encodeToByteArray())
        .build()
}

internal fun ByteArray.downloadPolicy(): DownloadRequestPolicy? {
    val text = decodeToString()
    if (!text.startsWith(Prefix)) return null
    return runCatching {
        val data = JSONObject(text.removePrefix(Prefix))
        DownloadRequestPolicy(
            data.getString("title"),
            DownloadQuality.valueOf(data.getString("quality")),
            data.getString("provider").takeIf(String::isNotBlank),
            data.getString("folder").takeIf(String::isNotBlank),
            data.optString("attempt").takeIf(String::isNotBlank),
        )
    }.getOrNull()
}

@UnstableApi
internal fun DownloadRequest.renewAttempt(): DownloadRequest? {
    if (data.downloadPolicy() == null) return null
    val updated = JSONObject(data.decodeToString().removePrefix(Prefix))
        .put("attempt", java.util.UUID.randomUUID().toString())
    return DownloadRequest.Builder(id, uri).setCustomCacheKey(customCacheKey)
        .setData((Prefix + updated.toString()).encodeToByteArray()).build()
}

internal fun ByteArray.downloadTitle(): String = downloadPolicy()?.title ?: decodeToString()

@UnstableApi
internal fun enqueueSongDownload(context: Context, songId: String, title: String, onQueued: () -> Unit = {}) =
    enqueueSongDownloads(context, listOf(songId to title), onQueued)

@UnstableApi
internal fun enqueueSongDownloads(context: Context, songs: List<Pair<String, String>>, onQueued: () -> Unit = {}) =
    enqueueDownloads(context, songs, emptyList(), onQueued)

@UnstableApi
internal fun enqueueMetadataDownloads(
    context: Context,
    songs: List<com.mochyy.mochymusic.models.MediaMetadata>,
    onQueued: () -> Unit = {},
) = enqueueDownloads(context, songs.map { it.id to it.title }, songs, onQueued)

@UnstableApi
private fun enqueueDownloads(
    context: Context,
    songs: List<Pair<String, String>>,
    metadata: List<com.mochyy.mochymusic.models.MediaMetadata>,
    onQueued: () -> Unit,
) {
    if (songs.isEmpty()) return
    val app = context.applicationContext as com.bhavishyadalal.pippo.App
    app.applicationScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
        val saved = readDownloadSettings(app)
        if (saved == null) {
            android.widget.Toast.makeText(app, com.bhavishyadalal.pippo.R.string.pippo_settings_save_failed,
                android.widget.Toast.LENGTH_LONG).show()
            return@launch
        }
        fun show(message: Int) = android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_SHORT).show()
        if (com.bhavishyadalal.pippo.utils.OfflineMode.isOn) {
            show(com.bhavishyadalal.pippo.R.string.pippo_download_offline)
            return@launch
        }
        val manager = app.downloadRequests.get()
        val requests = songs.distinctBy { it.first }.map { (id, title) -> buildDownloadRequest(id, title, saved) }
        try {
            if (metadata.isNotEmpty()) manager.database.withTransaction {
                for (song in metadata.distinctBy { it.id }) {
                    if (manager.database.getSongById(song.id) == null) insert(song)
                }
            }
            val results = manager.enqueueRequests(requests).values
            if (DownloadUtil.Admission.Accepted in results) onQueued()
            when {
                DownloadUtil.Admission.Inaccessible in results -> show(com.bhavishyadalal.pippo.R.string.pippo_download_folder_unavailable)
                DownloadUtil.Admission.Offline in results -> show(com.bhavishyadalal.pippo.R.string.pippo_download_offline)
                DownloadUtil.Admission.Deferred in results -> show(com.bhavishyadalal.pippo.R.string.pippo_download_service_deferred)
                DownloadUtil.Admission.Rejected in results -> show(com.bhavishyadalal.pippo.R.string.pippo_download_not_queued)
                DownloadUtil.Admission.Accepted !in results -> show(com.bhavishyadalal.pippo.R.string.pippo_download_already_handled)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w("PippoDownloads", "Download admission failed", error)
            show(com.bhavishyadalal.pippo.R.string.pippo_download_not_queued)
        }
    }
}
