// YouTubePlaylistQueue.kt

package com.bhavishyadalal.pippo.playback.queues

import androidx.media3.common.MediaItem
import com.music.innertube.OfflineModeException
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.music.innertube.models.filterVideoSongs
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.mochyy.mochymusic.models.MediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import android.os.SystemClock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class YouTubePlaylistQueue(
    private val playlistId: String,
    private val playlistTitle: String? = null,
    private val initialSongs: List<SongItem> = emptyList(),
    private val initialContinuation: String? = null,
    private val startIndex: Int = 0,
    override val preloadItem: MediaMetadata? = null,
    private val initialConsumedContinuations: Set<String> = emptySet(),
    private val hideVideos: Boolean = false,
) : Queue {
    override val collectionId: String get() = "online_playlist:$playlistId"
    private var continuation: String? = initialContinuation
    private var retryPageAfter = 0L
    private val consumedContinuations = mutableSetOf<String>()

    override suspend fun getInitialStatus(): Queue.Status {
        return withContext(IO) {
            if (initialSongs.isNotEmpty() || initialContinuation != null || initialConsumedContinuations.isNotEmpty()) {
                consumedContinuations.clear()
                consumedContinuations.addAll(initialConsumedContinuations)
                retryPageAfter = 0
                continuation = initialContinuation
                Queue.Status(
                    title = playlistTitle,
                    items = if (initialSongs.isEmpty()) nextPage() else initialSongs.map { it.toMediaItem() },
                    mediaItemIndex = startIndex,
                )
            } else {
                val playlistPage = YouTube.playlist(playlistId).getOrThrow()
                val items = playlistPage.songs.filterVideoSongs(hideVideos).map { it.toMediaItem() }
                currentCoroutineContext().ensureActive()
                consumedContinuations.clear()
                retryPageAfter = 0
                continuation = playlistPage.songsContinuation
                Queue.Status(
                    title = playlistPage.playlist.title,
                    items = items.ifEmpty { nextPage() },
                    mediaItemIndex = startIndex,
                )
            }
        }
    }

    override fun hasNextPage(): Boolean = continuation != null

    override suspend fun nextPage(): List<MediaItem> {
        return withContext(IO) {
            if (SystemClock.elapsedRealtime() < retryPageAfter) return@withContext emptyList()
            var remaining = 6
            while (remaining-- > 0) {
                val currentContinuation = continuation ?: return@withContext emptyList()
                val items = loadPage(currentContinuation)
                if (items.isNotEmpty()) return@withContext items
            }
            emptyList()
        }
    }

    private suspend fun loadPage(currentContinuation: String): List<MediaItem> {
        var lastException: Throwable? = null

        for (attempt in 0..MAX_RETRIES) {
            try {
                val continuationPage = YouTube.playlistContinuation(currentContinuation).getOrThrow()
                val items = continuationPage.songs.filterVideoSongs(hideVideos).map { it.toMediaItem() }
                currentCoroutineContext().ensureActive()
                consumedContinuations.add(currentContinuation)
                continuation = continuationPage.continuation?.takeUnless { it in consumedContinuations }
                retryPageAfter = 0
                return items
            } catch (e: CancellationException) {
                throw e
            } catch (e: OfflineModeException) {
                // Leave the continuation and its failure budget intact when the user goes offline.
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                lastException = e
                if (attempt < MAX_RETRIES) delay(RETRY_DELAY_MS * (attempt + 1))
            }
        }
        retryPageAfter = SystemClock.elapsedRealtime() + PAGE_BACKOFF_MS
        throw lastException ?: Exception("Failed to get next page")
    }

    companion object {
        private const val MAX_RETRIES = 2
        private const val PAGE_BACKOFF_MS = 5_000L
        private const val RETRY_DELAY_MS = 750L
    }
}
