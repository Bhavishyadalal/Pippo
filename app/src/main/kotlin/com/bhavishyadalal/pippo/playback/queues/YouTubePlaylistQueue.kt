// YouTubePlaylistQueue.kt

package com.bhavishyadalal.pippo.playback.queues

import androidx.media3.common.MediaItem
import com.music.innertube.OfflineModeException
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.mochyy.mochymusic.models.MediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
) : Queue {
    private var continuation: String? = initialContinuation
    private var failedPageLoads = 0
    private val consumedContinuations = mutableSetOf<String>()

    override suspend fun getInitialStatus(): Queue.Status {
        return withContext(IO) {
            if (initialSongs.isNotEmpty()) {
                consumedContinuations.clear()
                consumedContinuations.addAll(initialConsumedContinuations)
                failedPageLoads = 0
                continuation = initialContinuation
                Queue.Status(
                    title = playlistTitle,
                    items = initialSongs.map { it.toMediaItem() },
                    mediaItemIndex = startIndex,
                )
            } else {
                val playlistPage = YouTube.playlist(playlistId).getOrThrow()
                val items = playlistPage.songs.map { it.toMediaItem() }
                currentCoroutineContext().ensureActive()
                consumedContinuations.clear()
                failedPageLoads = 0
                continuation = playlistPage.songsContinuation
                Queue.Status(
                    title = playlistPage.playlist.title,
                    items = items,
                    mediaItemIndex = startIndex,
                )
            }
        }
    }

    override fun hasNextPage(): Boolean = continuation != null

    override suspend fun nextPage(): List<MediaItem> {
        return withContext(IO) {
            val currentContinuation = continuation ?: return@withContext emptyList()
            var lastException: Throwable? = null

            for (attempt in 0..MAX_RETRIES) {
                try {
                    val continuationPage = YouTube.playlistContinuation(currentContinuation).getOrThrow()
                    val items = continuationPage.songs.map { it.toMediaItem() }
                    currentCoroutineContext().ensureActive()
                    consumedContinuations.add(currentContinuation)
                    continuation = continuationPage.continuation?.takeUnless { it in consumedContinuations }
                    failedPageLoads = 0
                    return@withContext items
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
            if (++failedPageLoads >= MAX_FAILED_PAGE_LOADS) {
                continuation = null
            }
            throw lastException ?: Exception("Failed to get next page")
        }
    }

    companion object {
        private const val MAX_RETRIES = 2
        private const val MAX_FAILED_PAGE_LOADS = 3
        private const val RETRY_DELAY_MS = 750L
    }
}
