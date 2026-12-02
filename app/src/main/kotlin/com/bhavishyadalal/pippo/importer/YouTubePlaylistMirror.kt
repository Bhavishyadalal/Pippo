// YouTubePlaylistMirror.kt

package com.bhavishyadalal.pippo.importer

import com.bhavishyadalal.pippo.App
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.utils.OfflineMode
import com.bhavishyadalal.pippo.utils.PlaylistMutationGate
import com.music.innertube.YouTube
import com.music.innertube.utils.completed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import timber.log.Timber

/** Creates a YouTube copy of a local playlist and links the two, so later edits reach both. */
object YouTubePlaylistMirror {

    /**
     * True only after the new link and every eligible remote occurrence were acknowledged.
     * A partially populated but linked playlist must be reconciled, not created again.
     */
    suspend fun mirror(
        database: MusicDatabase,
        playlistId: String,
        name: String,
        ownsBatch: () -> Boolean = { true },
    ): Boolean {
        val account = App.currentAccountRevision()
        fun owned() = ownsBatch() && App.ownsAccountChange(account) && !OfflineMode.isOn
        return withContext(Dispatchers.IO) {
            try {
                // Manual sync already owns its broader lock. Never block or reacquire it here.
                PlaylistMutationGate.run(playlistId, wait = false) {
                    if (!owned()) return@run false
                    val original = database.acknowledgedTransaction {
                        playlistEntity(playlistId)
                    } ?: return@run false
                    if (original.browseId != null || !original.isEditable || original.isLocal) return@run false
                    currentCoroutineContext().ensureActive()
                    if (!owned()) return@run false
                    val browseId = YouTube.createPlaylist(name).takeIf { !it.isNullOrBlank() } ?: return@run false
                    currentCoroutineContext().ensureActive()
                    if (!owned()) return@run false
                    val linked = database.acknowledgedTransaction {
                        val current = playlistEntity(playlistId) ?: return@acknowledgedTransaction false
                        if (!owned() || current.browseId != null || !current.isEditable || current.isLocal) {
                            return@acknowledgedTransaction false
                        }
                        update(current.copy(browseId = browseId))
                        true
                    }
                    if (!linked) return@run false

                    val rows = database.playlistSongs(playlistId).first()
                        .sortedWith(compareBy({ it.map.position }, { it.map.id }))
                    val allMaps = rows.map { it.map }
                    val eligible = rows.filterNot { it.song.song.isLocal }.map { it.map }
                    val unchanged = database.acknowledgedTransaction {
                        owned() && playlistEntity(playlistId)?.browseId == browseId &&
                            playlistSongMaps(playlistId, Int.MIN_VALUE) == allMaps
                    }
                    if (!unchanged || !owned()) return@run false
                    if (eligible.isEmpty()) return@run true
                    currentCoroutineContext().ensureActive()
                    YouTube.addVideosToPlaylist(browseId, eligible.map { it.songId }, owns = ::owned).getOrThrow()
                    delay(1500)
                    if (!owned()) return@run false
                    val remote = YouTube.playlist(browseId).completed(requireComplete = true).getOrThrow().songs
                    // Only use an exact ordered occurrence match. Duplicate song IDs are
                    // allowed; duplicate or missing per-entry IDs are not.
                    if (remote.map { it.id } != eligible.map { it.songId }) return@run false
                    val ids = remote.map { it.setVideoId ?: return@run false }
                    if (ids.any { it.isBlank() } || ids.distinct().size != ids.size) return@run false
                    database.acknowledgedTransaction {
                        if (!owned() || playlistEntity(playlistId)?.browseId != browseId ||
                            playlistSongMaps(playlistId, Int.MIN_VALUE) != allMaps
                        ) return@acknowledgedTransaction false
                        if (eligible.zip(ids).any { (row, id) -> row.setVideoId != null && row.setVideoId != id }) {
                            return@acknowledgedTransaction false
                        }
                        eligible.zip(ids).forEach { (row, id) ->
                            if (row.setVideoId == null) update(row.copy(setVideoId = id))
                        }
                        true
                    }
                } ?: false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.w(error, "Playlist mirror did not complete")
                false
            }
        }
    }
}
