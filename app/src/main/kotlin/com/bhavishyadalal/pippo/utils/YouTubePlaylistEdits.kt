package com.bhavishyadalal.pippo.utils

import com.music.innertube.YouTube
import com.music.innertube.models.response.AddItemYouTubePlaylistResponse
import io.ktor.client.call.body

internal suspend fun addRemotePlaylistOccurrence(playlistId: String, songId: String): String {
    // A timed-out append can have reached the server. Replaying it may duplicate the occurrence.
    val response = YouTube.addToPlaylist(playlistId, songId, maxAttempts = 1).getOrThrow()
    check(response.status.value in 200..299)
    val result = response.body<AddItemYouTubePlaylistResponse>()
    check(result.status == "STATUS_SUCCEEDED")
    return result.playlistEditResults.map { it.playlistEditVideoAddedResultData }
        .single { it.videoId == songId }.setVideoId.also { check(it.isNotBlank()) }
}
