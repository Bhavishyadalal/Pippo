// Queue.kt

package com.bhavishyadalal.pippo.playback.queues

import androidx.media3.common.MediaItem
import com.bhavishyadalal.pippo.extensions.metadata
import com.mochyy.mochymusic.models.MediaMetadata

interface Queue {
    val preloadItem: MediaMetadata?

    // the song this queue starts on, when that's known before it's read, so a pick can fetch it while the old song still plays
    val firstSongId: String? get() = preloadItem?.id
    val continuesAsRadio: Boolean get() = false
    /** Stable collection identity, never a display title. Null for anonymous/radio queues. */
    val collectionId: String? get() = null

    suspend fun getInitialStatus(): Status

    fun hasNextPage(): Boolean

    suspend fun nextPage(): List<MediaItem>

    data class Status(
        val title: String?,
        val items: List<MediaItem>,
        val mediaItemIndex: Int,
        val position: Long = 0L,
        val restoredShuffleOrder: List<Int>? = null,
    ) {
        fun filterExplicit(enabled: Boolean = true): Status =
            if (enabled) excluding { it.metadata?.explicit == true } else this

        fun filterVideoSongs(disableVideos: Boolean = false): Status =
            if (disableVideos) excluding { it.metadata?.isVideoSong == true } else this

        fun withoutRepeatedRecommendations(blockedIds: Set<String>): Status {
            val seen = HashSet(blockedIds)
            items.getOrNull(mediaItemIndex)?.let { seen.add(it.mediaId) }
            return excluding(keepSelected = true) { !seen.add(it.mediaId) }
        }

        private fun excluding(keepSelected: Boolean = false, remove: (MediaItem) -> Boolean): Status {
            val retained = items.withIndex().filter { (index, item) ->
                (keepSelected && index == mediaItemIndex) || !remove(item)
            }
            if (retained.size == items.size) return this
            if (retained.isEmpty()) return copy(items = emptyList(), mediaItemIndex = 0, position = 0L)

            // Keep the original occurrence, including duplicates. If the chosen song was
            // filtered out, start at the next remaining song with a fresh position.
            val next = retained.indexOfFirst { it.index >= mediaItemIndex }
            val index = if (next < 0) retained.lastIndex else next
            val remappedOrder = restoredShuffleOrder?.let { order ->
                val indices = retained.mapIndexed { i, item -> item.index to i }.toMap()
                order.mapNotNull { indices[it] }
            }
            return copy(
                restoredShuffleOrder = remappedOrder,
                items = retained.map { it.value },
                mediaItemIndex = index,
                position = if (retained[index].index == mediaItemIndex) position else 0L,
            )
        }
    }
}

fun List<MediaItem>.filterExplicit(enabled: Boolean = true) =
    if (enabled) {
        filterNot {
            it.metadata?.explicit == true
        }
    } else {
        this
    }

fun List<MediaItem>.filterVideoSongs(disableVideos: Boolean = false) =
    if (disableVideos) {
        filterNot { it.metadata?.isVideoSong == true }
    } else {
        this
    }
