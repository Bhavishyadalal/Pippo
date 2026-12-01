package com.bhavishyadalal.pippo.utils

import com.mochyy.mochymusic.db.entities.PlaylistSongMap

internal data class RemotePlaylistOccurrence(val songId: String, val setVideoId: String?)

internal fun mergePlaylistOccurrences(
    playlistId: String,
    local: List<PlaylistSongMap>,
    remote: List<RemotePlaylistOccurrence>,
    locallyAdded: List<String>,
    previouslySeen: Set<String>?,
    pendingMappingIds: Set<Int> = emptySet(),
): List<PlaylistSongMap> {
    val pendingCounts = locallyAdded.groupingBy { it }.eachCount().toMutableMap()
    val pending = local.filter { row ->
        if (!row.setVideoId.isNullOrBlank()) return@filter false
        if (row.id in pendingMappingIds) return@filter true
        val count = pendingCounts.getOrDefault(row.songId, 0)
        if (count == 0) return@filter false
        pendingCounts[row.songId] = count - 1
        true
    }
    val pendingIds = pending.mapTo(HashSet()) { it.id }
    val bound = local.filter { !it.setVideoId.isNullOrBlank() }
        .groupBy { it.songId to it.setVideoId }.mapValues { (_, rows) -> ArrayDeque(rows) }
    val unbound = local.filter { it.setVideoId.isNullOrBlank() && it.id !in pendingIds }
        .groupBy { it.songId }.mapValues { (_, rows) -> ArrayDeque(rows) }
    val matched = HashSet<Int>()
    val remoteRows = remote.map { item ->
        val previous = bound[item.songId to item.setVideoId]?.removeFirstOrNull()
            ?: unbound[item.songId]?.removeFirstOrNull()
        previous?.let { matched.add(it.id) }
        (previous ?: PlaylistSongMap(songId = item.songId, playlistId = playlistId))
            .copy(setVideoId = item.setVideoId)
    }
    val remoteIds = remote.mapTo(HashSet()) { it.songId }
    val localOnly = local.filter { row ->
        row.id in pendingIds || (row.setVideoId.isNullOrBlank() &&
            row.id !in matched && row.songId !in remoteIds && previouslySeen?.contains(row.songId) != true)
    }
    return (localOnly + remoteRows).mapIndexed { index, row -> row.copy(position = index) }
}
