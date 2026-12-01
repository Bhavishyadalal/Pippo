package com.bhavishyadalal.pippo.utils

import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaylistOccurrenceMergeTest {
    private fun row(id: Int, song: String, remoteId: String?, position: Int) =
        PlaylistSongMap(id = id, playlistId = "playlist", songId = song, position = position, setVideoId = remoteId)

    private fun merge(
        local: List<PlaylistSongMap>,
        vararg remote: Pair<String, String?>,
        pending: List<String> = emptyList(),
        seen: Set<String>? = null,
    ) = mergePlaylistOccurrences(
        "playlist", local, remote.map { (song, id) -> RemotePlaylistOccurrence(song, id) }, pending, seen,
    )

    @Test
    fun repeatsRetainTheirOwnMappingIdsThroughReorderAndRemoval() {
        val original = listOf(row(10, "A", "r1", 4), row(20, "B", "r2", 9), row(30, "A", "r3", 14))
        val reordered = merge(original, "A" to "r3", "B" to "r2", "A" to "r1")
        assertEquals(listOf(30, 20, 10), reordered.map { it.id })
        assertEquals(listOf(0, 1, 2), reordered.map { it.position })
        assertEquals(listOf(20, 10), merge(reordered, "B" to "r2", "A" to "r1").map { it.id })
    }

    @Test
    fun replacedRemoteIdDoesNotReuseDeletedOccurrence() {
        val result = merge(listOf(row(10, "A", "old", 0)), "A" to "new")
        assertEquals(listOf(row(0, "A", "new", 0)), result)
    }

    @Test
    fun pendingLocalCopiesSurviveAlongsideRemoteCopiesOnRepeatSync() {
        val local = listOf(row(10, "A", null, 0), row(20, "A", null, 1), row(30, "A", "r1", 2))
        val first = merge(local, "A" to "r1", "A" to "r2", pending = listOf("A", "A"))
        assertEquals(listOf(10, 20, 30, 0), first.map { it.id })
        val committed = first.map { if (it.id == 0) it.copy(id = 40) else it }
        assertEquals(committed, merge(committed, "A" to "r1", "A" to "r2", pending = listOf("A", "A")))
    }

    @Test
    fun missingRemoteIdsMatchExistingOccurrencesInStoredOrder() {
        val local = listOf(row(20, "A", null, 1), row(10, "A", null, 4))
        assertEquals(listOf(20, 10, 0), merge(local, "A" to null, "A" to null, "A" to null).map { it.id })
        assertEquals(emptyList<PlaylistSongMap>(), merge(local, seen = setOf("A")))
    }
    @Test
    fun mappingOwnedPendingAdditionsDoNotExpireOrConsumeAnotherCopy() {
        val local = (1..310).map { row(it, "A", null, it) } + row(311, "A", null, 311)
        val result = mergePlaylistOccurrences(
            "playlist", local, listOf(RemotePlaylistOccurrence("A", "remote")), emptyList(), null,
            pendingMappingIds = (1..310).toSet(),
        )
        assertEquals((1..311).toList(), result.map { it.id })
        assertEquals("remote", result.last().setVideoId)
    }
}
