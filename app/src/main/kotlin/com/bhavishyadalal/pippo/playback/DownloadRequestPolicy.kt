package com.bhavishyadalal.pippo.playback

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadRequest
import com.bhavishyadalal.pippo.constants.DownloadFolderKey
import com.bhavishyadalal.pippo.constants.DownloadProviderKey
import com.bhavishyadalal.pippo.constants.DownloadQuality
import com.bhavishyadalal.pippo.constants.DownloadQualityKey
import com.bhavishyadalal.pippo.extensions.toEnum
import com.bhavishyadalal.pippo.utils.PreferencesCache
import com.bhavishyadalal.pippo.utils.dataStore
import org.json.JSONObject

internal data class DownloadRequestPolicy(
    val title: String,
    val quality: DownloadQuality,
    val providerId: String?,
    val folder: String?,
    val attemptId: String?,
)

private const val Prefix = "\u0000pippo-download-v1\u0000"

@UnstableApi
internal fun newSongDownload(context: Context, songId: String, title: String): DownloadRequest {
    val prefs = PreferencesCache.current(context.dataStore)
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

internal fun ByteArray.downloadTitle(): String = downloadPolicy()?.title ?: decodeToString()
