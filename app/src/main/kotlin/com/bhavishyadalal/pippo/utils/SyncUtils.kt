// SyncUtils.kt

package com.bhavishyadalal.pippo.utils

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.music.innertube.YouTube
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import com.music.innertube.utils.completed
import com.music.innertube.utils.parseCookieString
import com.bhavishyadalal.pippo.constants.InnerTubeCookieKey
import com.bhavishyadalal.pippo.constants.LastFullSyncKey
import com.bhavishyadalal.pippo.constants.SYNC_COOLDOWN
import com.bhavishyadalal.pippo.constants.SelectedYtmPlaylistsKey
import com.bhavishyadalal.pippo.constants.YtExcludeImportsKey
import com.bhavishyadalal.pippo.constants.YtSyncHoldKey
import com.bhavishyadalal.pippo.constants.YtSyncLikedSongsKey
import com.bhavishyadalal.pippo.constants.YtSyncSourcesTaggedKey
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.importer.PlaylistAddedHere
import com.bhavishyadalal.pippo.scrobble.Scrobbler
import com.mochyy.mochymusic.db.entities.ArtistEntity
import com.mochyy.mochymusic.db.entities.ImportedPlaylist
import com.mochyy.mochymusic.db.entities.ImportedSong
import com.mochyy.mochymusic.db.entities.PlaylistEntity
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import com.mochyy.mochymusic.db.entities.SongEntity
import com.bhavishyadalal.pippo.extensions.collectLatest
import com.bhavishyadalal.pippo.extensions.isInternetConnected
import com.bhavishyadalal.pippo.extensions.isSyncEnabled
import com.bhavishyadalal.pippo.importer.ImportSource
import com.bhavishyadalal.pippo.importer.PendingYouTubeLikes
import com.bhavishyadalal.pippo.importer.SyncUndo
import com.mochyy.mochymusic.models.toMediaMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject
import javax.inject.Singleton

sealed class SyncOperation {
    data object FullSync : SyncOperation()
    data object LikedSongs : SyncOperation()
    data object LibrarySongs : SyncOperation()
    data object UploadedSongs : SyncOperation()
    data object LikedAlbums : SyncOperation()
    data object UploadedAlbums : SyncOperation()
    data object ArtistsSubscriptions : SyncOperation()
    data object SavedPlaylists : SyncOperation()
    data object AutoSyncPlaylists : SyncOperation()
    data class SinglePlaylist(val browseId: String, val playlistId: String) : SyncOperation()
    data class LikeSong(val song: SongEntity) : SyncOperation()
    data object CleanupDuplicates : SyncOperation()
    data object ClearAllSynced : SyncOperation()
}

sealed class SyncStatus {
    data object Idle : SyncStatus()
    data object Syncing : SyncStatus()
    data class Error(val message: String) : SyncStatus()
    data object Completed : SyncStatus()
}

data class SyncState(
    val overallStatus: SyncStatus = SyncStatus.Idle,
    val likedSongs: SyncStatus = SyncStatus.Idle,
    val librarySongs: SyncStatus = SyncStatus.Idle,
    val uploadedSongs: SyncStatus = SyncStatus.Idle,
    val likedAlbums: SyncStatus = SyncStatus.Idle,
    val uploadedAlbums: SyncStatus = SyncStatus.Idle,
    val artists: SyncStatus = SyncStatus.Idle,
    val playlists: SyncStatus = SyncStatus.Idle,
    val currentOperation: String = ""
)

@Singleton
class SyncUtils @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val scrobbler: Scrobbler,
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Timber.e(throwable, "Sync coroutine exception")
        }
    }

    private val syncJob = SupervisorJob()
    private val syncScope = CoroutineScope(Dispatchers.IO + syncJob + exceptionHandler)

    private data class QueuedSync(val operation: SyncOperation, val generation: Long, val account: Long, val scheduled: Boolean = false)
    private val operationLock = Mutex()
    private val autoSyncPending = java.util.concurrent.atomic.AtomicReference<QueuedSync?>(null)
    private val syncGeneration = java.util.concurrent.atomic.AtomicLong()
    private val syncChannel = Channel<QueuedSync>(Channel.BUFFERED, onUndeliveredElement = { queued ->
        if (queued.scheduled) autoSyncPending.compareAndSet(queued, null)
    })

    private suspend fun enqueue(operation: SyncOperation) {
        syncChannel.send(QueuedSync(operation, syncGeneration.get(), com.bhavishyadalal.pippo.App.currentAccountRevision()))
    }

    private fun ownsSync(generation: Long, account: Long): Boolean =
        generation == syncGeneration.get() && com.bhavishyadalal.pippo.App.ownsAccountChange(account)

    private suspend fun serialized(block: suspend (() -> Boolean) -> Unit) {
        val generation = syncGeneration.get()
        val account = com.bhavishyadalal.pippo.App.currentAccountRevision()
        val owns = { ownsSync(generation, account) }
        operationLock.withLock {
            if (owns()) block(owns)
        }
    }

    /** Quiesce queued pulls through the entire explicit sign-out and optional cleanup. */
    internal suspend fun <T> withAccountCleanup(block: suspend (suspend () -> Unit) -> T): T {
        syncGeneration.incrementAndGet()
        return operationLock.withLock {
            try {
                block { executeClearAllSyncedContent() }
            } finally {
                // Also invalidate work admitted while account cleanup was waiting or running.
                syncGeneration.incrementAndGet()
            }
        }
    }

    private var processingJob: Job? = null

    private val _syncState = MutableStateFlow(SyncState())
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    companion object {
        private const val MAX_RETRIES = 3
        private const val INITIAL_RETRY_DELAY_MS = 1000L
        private const val DB_OPERATION_DELAY_MS = 50L
    }

    init {
        startProcessingQueue()
    }

    private fun startProcessingQueue() {
        processingJob = syncScope.launch {
            for (queued in syncChannel) {
                try {
                    operationLock.withLock {
                        if (queued.generation == syncGeneration.get() && com.bhavishyadalal.pippo.App.ownsAccountChange(queued.account)) {
                            if (queued.scheduled) {
                                executeScheduledFullSync(queued)
                            } else {
                                processOperation(queued)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Timber.e(e, "Error processing sync operation: ${queued.operation.javaClass.simpleName}")
                } finally {
                    if (queued.scheduled) autoSyncPending.compareAndSet(queued, null)
                }
            }
        }
    }

    private suspend fun processOperation(queued: QueuedSync) {
        val owns = { ownsSync(queued.generation, queued.account) }
        when (val operation = queued.operation) {
            is SyncOperation.FullSync -> executeFullSync(false, queued.generation, queued.account)
            is SyncOperation.LikedSongs -> executeSyncLikedSongs(owns)
            is SyncOperation.LibrarySongs -> executeSyncLibrarySongs(owns)
            is SyncOperation.UploadedSongs -> executeSyncUploadedSongs(owns)
            is SyncOperation.LikedAlbums -> executeSyncLikedAlbums(owns)
            is SyncOperation.UploadedAlbums -> executeSyncUploadedAlbums(owns)
            is SyncOperation.ArtistsSubscriptions -> executeSyncArtistsSubscriptions(owns)
            is SyncOperation.SavedPlaylists -> executeSyncSavedPlaylists(owns)
            is SyncOperation.AutoSyncPlaylists -> executeSyncAutoSyncPlaylists(owns)
            is SyncOperation.SinglePlaylist -> executeSyncPlaylistUnlocked(operation.browseId, operation.playlistId, owns)
            is SyncOperation.LikeSong -> executeLikeSong(operation.song)
            is SyncOperation.CleanupDuplicates -> executeCleanupDuplicatePlaylists()
            is SyncOperation.ClearAllSynced -> executeClearAllSyncedContent()
        }
    }

    private suspend fun isLoggedIn(): Boolean {
        return try {
            val cookie = context.dataStore.data
                .map { it[InnerTubeCookieKey] }
                .first()
            cookie?.let { "SAPISID" in parseCookieString(it) } ?: false
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.e(e, "Error checking login status")
            false
        }
    }

    private suspend fun <T> withRetry(
        maxRetries: Int = MAX_RETRIES,
        initialDelay: Long = INITIAL_RETRY_DELAY_MS,
        owns: () -> Boolean = { true },
        block: suspend () -> T
    ): Result<T> {
        var currentDelay = initialDelay
        repeat(maxRetries) { attempt ->
            if (!owns()) return Result.failure(IllegalStateException("Sync owner changed"))
            try {
                return Result.success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Timber.w(e, "Attempt ${attempt + 1}/$maxRetries failed")
                if (attempt == maxRetries - 1) {
                    return Result.failure(e)
                }
                delay(currentDelay)
                currentDelay *= 2
            }
        }
        return Result.failure(Exception("Max retries exceeded"))
    }

    private fun updateState(update: SyncState.() -> SyncState) {
        _syncState.update { it.update() }
    }

    fun performFullSync() {
        syncScope.launch {
            enqueue(SyncOperation.FullSync)
        }
    }

    suspend fun performFullSyncSuspend(manual: Boolean = false) {
        val generation = syncGeneration.get()
        val account = com.bhavishyadalal.pippo.App.currentAccountRevision()
        operationLock.withLock {
            executeFullSync(manual, generation, account)
        }
    }

    internal suspend fun <T : Any> withManualOperation(
        account: Long,
        block: suspend (suspend () -> Boolean, () -> Boolean) -> T,
    ): T? {
        val generation = syncGeneration.get()
        val owns = { ownsSync(generation, account) }
        return operationLock.withLock {
            if (!owns()) return@withLock null
            val result = block(
                { if (owns()) executeFullSync(true, generation, account) else false },
                owns,
            )
            result.takeIf { owns() }
        }
    }

    fun tryAutoSync() {
        val queued = QueuedSync(SyncOperation.FullSync, syncGeneration.get(),
            com.bhavishyadalal.pippo.App.currentAccountRevision(), scheduled = true)
        if (!autoSyncPending.compareAndSet(null, queued)) return
        syncScope.launch {
            try {
                syncChannel.send(queued)
            } catch (failure: Exception) {
                autoSyncPending.compareAndSet(queued, null)
                throw failure
            }
        }
    }

    // Called only by the existing queue processor under operationLock. Cancellation
    // of that processor therefore cancels scheduled full syncs as well.
    private suspend fun executeScheduledFullSync(queued: QueuedSync) {
        if (!isLoggedIn() || !context.isSyncEnabled() || !context.isInternetConnected() ||
            context.dataStore.get(YtSyncHoldKey, false)) return
        val lastSync = context.dataStore.data.first()[LastFullSyncKey] ?: 0L
        val now = LocalDateTime.now().toEpochSecond(ZoneOffset.UTC)
        if (lastSync > 0 && now >= lastSync && now - lastSync < SYNC_COOLDOWN) return
        if (queued.generation != syncGeneration.get() ||
            !com.bhavishyadalal.pippo.App.ownsAccountChange(queued.account)) return

        if (executeFullSync(false, queued.generation, queued.account) &&
            queued.generation == syncGeneration.get() &&
            com.bhavishyadalal.pippo.App.ownsAccountChange(queued.account)
        ) {
            context.dataStore.edit { settings ->
                if (queued.generation == syncGeneration.get() &&
                    com.bhavishyadalal.pippo.App.ownsAccountChange(queued.account)) {
                    settings[LastFullSyncKey] = LocalDateTime.now().toEpochSecond(ZoneOffset.UTC)
                }
            }
        }
    }

    fun runAllSyncs() {
        performFullSync()
    }

    // Capture the desired operation rather than toggling stale online metadata.
    private val bulkMembershipMutex = operationLock

    internal fun setBulkMembership(
        songs: List<com.mochyy.mochymusic.models.MediaMetadata>,
        liked: Boolean,
        enabled: Boolean,
    ) {
        syncScope.launch {
            bulkMembershipMutex.lock()
            try {
                val account = context.dataStore.data.first()[InnerTubeCookieKey]
                val unique = songs.distinctBy { it.id }
                val changed = mutableListOf<SongEntity>()
                database.withTransaction {
                    val records = unique.map { it.id }.chunked(400)
                        .flatMap { database.getSongsByIds(it) }.associateBy { it.id }
                    val now = LocalDateTime.now()
                    for (metadata in unique) {
                        val before = records[metadata.id]?.song
                        val already = if (liked) before?.liked == true else before?.inLibrary != null
                        if (already == enabled) continue
                        if (before == null) insert(metadata)
                        val current = database.getSongById(metadata.id)?.song ?: continue
                        if (liked) {
                            val updated = current.copy(
                                liked = enabled,
                                likedDate = if (enabled) now else null,
                                inLibrary = if (enabled) current.inLibrary ?: now else current.inLibrary,
                                addedByLike = current.addedByLike || (enabled && current.inLibrary == null),
                            )
                            update(updated)
                            changed += updated
                        } else {
                            inLibrary(current.id, if (enabled) now else null)
                            changed += current
                        }
                    }
                }
                // Remote side effects are outside the database transaction.
                for (song in changed) {
                    val latest = database.getSongById(song.id)?.song ?: continue
                    if ((if (liked) latest.liked else latest.inLibrary != null) != enabled) continue
                    if (context.dataStore.data.first()[InnerTubeCookieKey] != account) break
                    if (liked) {
                        executeLikeSong(latest)
                    } else if (!latest.isLocal && account != null && isLoggedIn() &&
                        !OfflineMode.isOn && latest.id !in excludedFromYouTube()) {
                        try {
                            YouTube.toggleSongLibrary(latest.id, enabled)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Timber.w(error, "Bulk library sync failed")
                        }
                    }
                }
            } finally {
                bulkMembershipMutex.unlock()
            }
        }
    }

    fun likeSong(s: SongEntity) {
        syncScope.launch {
            enqueue(SyncOperation.LikeSong(s))
        }
    }

    fun syncLikedSongs() {
        syncScope.launch {
            enqueue(SyncOperation.LikedSongs)
        }
    }

    fun syncLibrarySongs() {
        syncScope.launch {
            enqueue(SyncOperation.LibrarySongs)
        }
    }

    fun syncUploadedSongs() {
        syncScope.launch {
            enqueue(SyncOperation.UploadedSongs)
        }
    }

    fun syncLikedAlbums() {
        syncScope.launch {
            enqueue(SyncOperation.LikedAlbums)
        }
    }

    fun syncUploadedAlbums() {
        syncScope.launch {
            enqueue(SyncOperation.UploadedAlbums)
        }
    }

    fun syncArtistsSubscriptions() {
        syncScope.launch {
            enqueue(SyncOperation.ArtistsSubscriptions)
        }
    }

    fun syncSavedPlaylists() {
        syncScope.launch {
            enqueue(SyncOperation.SavedPlaylists)
        }
    }

    fun syncAutoSyncPlaylists() {
        syncScope.launch {
            enqueue(SyncOperation.AutoSyncPlaylists)
        }
    }

    fun syncPlaylist(browseId: String, playlistId: String) {
        syncScope.launch {
            enqueue(SyncOperation.SinglePlaylist(browseId, playlistId))
        }
    }

    fun syncAllAlbums() {
        syncScope.launch {
            enqueue(SyncOperation.LikedAlbums)
            enqueue(SyncOperation.UploadedAlbums)
        }
    }

    fun syncAllArtists() {
        syncScope.launch {
            enqueue(SyncOperation.ArtistsSubscriptions)
        }
    }

    fun cleanupDuplicatePlaylists() {
        syncScope.launch {
            enqueue(SyncOperation.CleanupDuplicates)
        }
    }

    fun clearAllSyncedContent() {
        syncScope.launch {
            enqueue(SyncOperation.ClearAllSynced)
        }
    }

    suspend fun syncLikedSongsSuspend() = serialized { owns -> executeSyncLikedSongs(owns) }
    suspend fun syncLibrarySongsSuspend() = serialized { owns -> executeSyncLibrarySongs(owns) }
    suspend fun syncUploadedSongsSuspend() = serialized { owns -> executeSyncUploadedSongs(owns) }
    suspend fun syncLikedAlbumsSuspend() = serialized { owns -> executeSyncLikedAlbums(owns) }
    suspend fun syncUploadedAlbumsSuspend() = serialized { owns -> executeSyncUploadedAlbums(owns) }
    suspend fun syncArtistsSubscriptionsSuspend() = serialized { owns -> executeSyncArtistsSubscriptions(owns) }
    suspend fun syncSavedPlaylistsSuspend() = serialized { owns -> executeSyncSavedPlaylists(owns) }
    suspend fun syncAutoSyncPlaylistsSuspend() = serialized { owns -> executeSyncAutoSyncPlaylists(owns) }
    suspend fun cleanupDuplicatePlaylistsSuspend() = serialized { executeCleanupDuplicatePlaylists() }
    suspend fun clearAllSyncedContentSuspend() = serialized { executeClearAllSyncedContent() }

    suspend fun syncAllAlbumsSuspend() = serialized { owns ->
        executeSyncLikedAlbums(owns)
        executeSyncUploadedAlbums(owns)
    }

    suspend fun syncAllArtistsSuspend() = serialized { owns -> executeSyncArtistsSubscriptions(owns) }

    private suspend fun executeFullSync(
        manual: Boolean,
        generation: Long,
        account: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        // Use the owner captured at admission, not one read after a suspend point.
        val stillOwned = { ownsSync(generation, account) }
        if (!stillOwned()) return@withContext false
        if (!isLoggedIn()) {
            Timber.w("Skipping full sync - user not logged in")
            return@withContext false
        }
        if (!manual && context.dataStore.get(YtSyncHoldKey, false)) {
            Timber.d("Skipping auto sync - an undo is holding YouTube pulls")
            return@withContext false
        }

        if (!stillOwned()) return@withContext false
        updateState { SyncState(overallStatus = SyncStatus.Syncing, currentOperation = "Starting full sync") }

        try {
            if (!stillOwned()) return@withContext false
            SyncUndo.begin(context, database, stillOwned)
            val syncLiked = context.dataStore.get(YtSyncLikedSongsKey, true)
            if (!stillOwned()) return@withContext false
            if (syncLiked) {
                executeSyncLikedSongs(stillOwned)
                delay(DB_OPERATION_DELAY_MS)
            }

            if (!stillOwned()) return@withContext false
            executeSyncLibrarySongs(stillOwned)
            delay(DB_OPERATION_DELAY_MS)

            if (!stillOwned()) return@withContext false
            executeSyncUploadedSongs(stillOwned)
            delay(DB_OPERATION_DELAY_MS)

            if (!stillOwned()) return@withContext false
            executeSyncLikedAlbums(stillOwned)
            delay(DB_OPERATION_DELAY_MS)

            if (!stillOwned()) return@withContext false
            executeSyncUploadedAlbums(stillOwned)
            delay(DB_OPERATION_DELAY_MS)

            if (!stillOwned()) return@withContext false
            executeSyncArtistsSubscriptions(stillOwned)
            delay(DB_OPERATION_DELAY_MS)

            if (!stillOwned()) return@withContext false
            executeSyncSavedPlaylists(stillOwned)
            delay(DB_OPERATION_DELAY_MS)

            if (!stillOwned()) return@withContext false
            val autoPlaylistsComplete = executeSyncAutoSyncPlaylists(stillOwned)
            val state = _syncState.value
            val expected = listOf(state.librarySongs, state.uploadedSongs, state.likedAlbums,
                state.uploadedAlbums, state.artists, state.playlists) +
                if (syncLiked) listOf(state.likedSongs) else emptyList()
            if (!stillOwned()) return@withContext false
            if (!autoPlaylistsComplete || expected.any { it != SyncStatus.Completed }) {
                updateState { copy(overallStatus = SyncStatus.Error("Sync incomplete"), currentOperation = "") }
                return@withContext false
            }
            context.dataStore.edit { if (stillOwned()) it[YtSyncSourcesTaggedKey] = true }
            if (!stillOwned()) return@withContext false
            updateState { copy(overallStatus = SyncStatus.Completed, currentOperation = "") }
            Timber.d("Full sync completed successfully")
            true
        } catch (e: CancellationException) {
            if (stillOwned()) updateState { SyncState() }
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Error during full sync")
            if (stillOwned()) updateState { copy(overallStatus = SyncStatus.Error(e.message ?: "Unknown error"), currentOperation = "") }
            false
        } finally {
            // Every caller owns operationLock. No newer sync has acquired it yet.
            // Do not leave stale per-section progress on screen after ownership changes.
            if (!stillOwned()) updateState { SyncState() }
        }
    }

    /** Songs imported from another service, when the user keeps those off YouTube. */
    private fun excludedFromYouTube(): Set<String> {
        if (!context.dataStore.get(YtExcludeImportsKey, false)) return emptySet()
        return database.importedSongIdsExcept(ImportSource.YOUTUBE_MUSIC.key).toSet()
    }

    /** See [YtSyncSourcesTaggedKey]: until one full sync has run, everything YouTube has is marked. */
    private fun sourcesTagged(): Boolean = context.dataStore.get(YtSyncSourcesTaggedKey, false)

    /** Marks a song as one YouTube brought in, so the Library lists it under YouTube Music. */
    private fun MusicDatabase.tagFromYouTube(songId: String, now: LocalDateTime) =
        insert(ImportedSong(songId = songId, source = ImportSource.YOUTUBE_MUSIC.key, importedAt = now))

    private suspend fun executeLikeSong(s: SongEntity) = withContext(Dispatchers.IO) {
        // before the YouTube check: a love on Last.fm or Libre.fm doesn't need a YouTube account
        val artist = database.song(s.id).firstOrNull()?.artists?.firstOrNull()?.name
        if (artist != null) scrobbler.love(artist, s.title, s.liked)

        if (s.isLocal || OfflineMode.isOn) return@withContext
        if (!isLoggedIn()) {
            Timber.w("Skipping likeSong - user not logged in")
            return@withContext
        }
        if (s.id in excludedFromYouTube()) return@withContext

        withRetry {
            YouTube.likeVideo(s.id, s.liked)
        }.onFailure { e ->
            Timber.e(e, "Failed to like song on YouTube: ${s.id}")
        }

    }

    private suspend fun executeSyncLikedSongs(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncLikedSongs - user not logged in")
            return@withContext
        }

        if (!owns()) return@withContext
        updateState { copy(likedSongs = SyncStatus.Syncing, currentOperation = "Syncing liked songs") }

        try {
            withRetry(owns = owns) {
                YouTube.playlist("LM").completed(requireComplete = true)
            }.onSuccess { result ->
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        val remoteSongs = page.songs
                        val remoteIds = remoteSongs.map { it.id }.toSet()
                        val localSongs = database.likedSongsByNameAsc().first()
    
                        // likes from an import aren't "unliked on YouTube" — they're new; push them up
                        // instead of unliking them here. Ones unliked locally since are just dropped.
                        val pendingLikes = PendingYouTubeLikes.read(context)
                        val pushedLikes = mutableSetOf<String>()
                        val keptLikes = mutableSetOf<String>()
                        if (pendingLikes.isNotEmpty()) {
                            val localIds = localSongs.map { it.id }.toSet()
                            val excluded = excludedFromYouTube()
                            if (!owns()) return@withContext
                            PendingYouTubeLikes.remove(context, pendingLikes.filter { it !in localIds || it in remoteIds })
                            localSongs.filter { it.id in pendingLikes && it.id !in remoteIds }.forEach { song ->
                                if (!owns()) return@withContext
                                if (song.id in excluded) {
                                    keptLikes += song.id
                                } else {
                                    val result = YouTube.likeVideo(song.id, true)
                                    result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                                    if (result.isSuccess) pushedLikes += song.id
                                    else { keptLikes += song.id; complete = false }
                                }
                                delay(150)
                            }
                            if (!owns()) return@withContext
                            PendingYouTubeLikes.remove(context, pushedLikes)
                            SyncUndo.recordPushedLikes(context, pushedLikes)
                        }
    
                        localSongs.filterNot { it.id in remoteIds || it.id in pushedLikes || it.id in keptLikes }.forEach { song ->
                            if (!owns()) return@withContext
                            try {
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    update(song.song.localToggleLike())
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to update song: ${song.id}")
                            }
                        }
    
                        val now = LocalDateTime.now()
                        val tagAll = !sourcesTagged()
                        remoteSongs.forEachIndexed { index, song ->
                            if (!owns()) return@withContext
                            try {
                                val dbSong = database.song(song.id).firstOrNull()
                                val timestamp = now.minusSeconds(index.toLong())
                                val isVideoSong = song.isVideoSong
    
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    // A like YouTube brought in goes under YouTube Music, not under the
                                    // songs liked here. One liked here already was pushed up from here.
                                    if (tagAll || dbSong == null || !dbSong.song.liked) tagFromYouTube(song.id, now)
                                    if (dbSong == null) {
                                        insert(song.toMediaMetadata()) {
                                            it.copy(liked = true, likedDate = timestamp, isVideo = isVideoSong)
                                        }
                                    } else if (!dbSong.song.liked || dbSong.song.likedDate != timestamp || dbSong.song.isVideo != isVideoSong) {
                                        update(dbSong.song.copy(liked = true, likedDate = timestamp, isVideo = isVideoSong))
                                    }
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to process song: ${song.id}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(likedSongs = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("Synced ${remoteSongs.size} liked songs")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "Error processing liked songs")
                        updateState { copy(likedSongs = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "Failed to fetch liked songs from YouTube")
                    updateState { copy(likedSongs = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "Failed to sync liked songs after retries")
                updateState { copy(likedSongs = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncLibrarySongs(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncLibrarySongs - user not logged in")
            return@withContext
        }

        if (!owns()) return@withContext
        updateState { copy(librarySongs = SyncStatus.Syncing, currentOperation = "Syncing library songs") }

        try {
            withRetry(owns = owns) {
                YouTube.library("FEmusic_liked_videos").completed(requireComplete = true)
            }.onSuccess { result ->
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        val remoteSongs = page.items.filterIsInstance<SongItem>().reversed()
                        val remoteIds = remoteSongs.map { it.id }.toSet()
                        val localSongs = database.songsByNameAsc().first()
                        // Music brought in by an import is in the library on purpose and is not in the
                        // YouTube one: without this the sync would take each of those songs back out.
                        // What sync itself brought in is left out of that, so it can still leave again;
                        // a YouTube import run through an import session stays protected.
                        val importedIds = (
                            database.importedSongIdsExcept(ImportSource.YOUTUBE_MUSIC.key) +
                                database.importSessionSongIds()
                            ).toSet()
    
                        // Files imported from the phone are never in the YouTube library either.
                        localSongs.filterNot { it.song.isLocal || it.id in remoteIds || it.id in importedIds }.forEach { song ->
                            if (!owns()) return@withContext
                            try {
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    update(song.song.toggleLibrary())
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to update song: ${song.id}")
                            }
                        }
    
                        val now = LocalDateTime.now()
                        val tagAll = !sourcesTagged()
                        remoteSongs.forEach { song ->
                            if (!owns()) return@withContext
                            try {
                                val dbSong = database.song(song.id).firstOrNull()
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    if (tagAll || dbSong == null || dbSong.song.inLibrary == null) tagFromYouTube(song.id, now)
                                    if (dbSong == null) {
                                        insert(song.toMediaMetadata()) { it.toggleLibrary() }
                                    } else if (dbSong.song.inLibrary == null) {
                                        // youtube puts every liked song in its library, those keep their album out like a like here does
                                        update(dbSong.song.toggleLibrary(byLike = dbSong.song.liked))
                                    }
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to process song: ${song.id}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(librarySongs = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("Synced ${remoteSongs.size} library songs")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "Error processing library songs")
                        updateState { copy(librarySongs = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "Failed to fetch library songs from YouTube")
                    updateState { copy(librarySongs = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "Failed to sync library songs after retries")
                updateState { copy(librarySongs = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncUploadedSongs(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        Timber.d("[UPLOAD_DEBUG] executeSyncUploadedSongs() started")
        if (!owns() || !isLoggedIn()) {
            Timber.w("[UPLOAD_DEBUG] Skipping syncUploadedSongs - user not logged in")
            return@withContext
        }
        Timber.d("[UPLOAD_DEBUG] User is logged in, proceeding with sync")

        if (!owns()) return@withContext
        updateState { copy(uploadedSongs = SyncStatus.Syncing, currentOperation = "Syncing uploaded songs") }

        try {
            withRetry(owns = owns) {
                Timber.d("[UPLOAD_DEBUG] Calling YouTube.library(FEmusic_library_privately_owned_tracks, tabIndex=1)")
    
                YouTube.library("FEmusic_library_privately_owned_tracks", tabIndex = 1).completed(requireComplete = true)
            }.onSuccess { result ->
                Timber.d("[UPLOAD_DEBUG] withRetry succeeded, result isSuccess=${result.isSuccess}")
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        Timber.d("[UPLOAD_DEBUG] Page received, total items: ${page.items.size}")
                        page.items.forEachIndexed { index, item ->
                            Timber.d("[UPLOAD_DEBUG] Page item $index: type=${item::class.simpleName}, id=${(item as? SongItem)?.id ?: "N/A"}")
                        }
                        val remoteSongs = page.items.filterIsInstance<SongItem>().reversed()
                        Timber.d("[UPLOAD_DEBUG] Filtered to ${remoteSongs.size} SongItems")
                        remoteSongs.forEachIndexed { index, song ->
                            Timber.d("[UPLOAD_DEBUG] Remote song $index: id=${song.id}, title=${song.title}, artists=${song.artists.map { it.name }}")
                        }
                        val remoteIds = remoteSongs.map { it.id }.toSet()
                        val localSongs = database.uploadedSongsByNameAsc().first()
                        Timber.d("[UPLOAD_DEBUG] Local uploaded songs count: ${localSongs.size}")
    
                        val songsToRemove = localSongs.filterNot { it.id in remoteIds }
                        Timber.d("[UPLOAD_DEBUG] Songs to remove from uploaded: ${songsToRemove.size}")
                        songsToRemove.forEach { song ->
                            if (!owns()) return@withContext
                            try {
                                Timber.d("[UPLOAD_DEBUG] Removing uploaded flag from: ${song.id}")
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    update(song.song.toggleUploaded())
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "[UPLOAD_DEBUG] Failed to update song: ${song.id}")
                            }
                        }
    
                        remoteSongs.forEach { song ->
                            if (!owns()) return@withContext
                            try {
                                val dbSong = database.song(song.id).firstOrNull()
                                Timber.d("[UPLOAD_DEBUG] Processing remote song ${song.id}: exists in db=${dbSong != null}, isUploaded=${dbSong?.song?.isUploaded}")
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    if (dbSong == null) {
                                        Timber.d("[UPLOAD_DEBUG] Inserting new song: ${song.id}")
                                        insert(song.toMediaMetadata()) { it.toggleUploaded() }
                                    } else if (!dbSong.song.isUploaded) {
                                        Timber.d("[UPLOAD_DEBUG] Updating existing song to uploaded: ${song.id}")
                                        update(dbSong.song.toggleUploaded())
                                    } else {
                                        Timber.d("[UPLOAD_DEBUG] Song already marked as uploaded: ${song.id}")
                                    }
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "[UPLOAD_DEBUG] Failed to process song: ${song.id}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(uploadedSongs = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("[UPLOAD_DEBUG] Synced ${remoteSongs.size} uploaded songs successfully")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "[UPLOAD_DEBUG] Error processing uploaded songs")
                        updateState { copy(uploadedSongs = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "[UPLOAD_DEBUG] Failed to fetch uploaded songs from YouTube")
                    updateState { copy(uploadedSongs = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "[UPLOAD_DEBUG] Failed to sync uploaded songs after retries")
                updateState { copy(uploadedSongs = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncLikedAlbums(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncLikedAlbums - user not logged in")
            return@withContext
        }

        if (!owns()) return@withContext
        updateState { copy(likedAlbums = SyncStatus.Syncing, currentOperation = "Syncing liked albums") }

        try {
            withRetry(owns = owns) {
                YouTube.library("FEmusic_liked_albums").completed(requireComplete = true)
            }.onSuccess { result ->
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        val remoteAlbums = page.items.filterIsInstance<AlbumItem>().reversed()
                        val remoteIds = remoteAlbums.map { it.id }.toSet()
                        val localAlbums = database.albumsLikedByNameAsc().first()
    
                        localAlbums.filterNot { it.id in remoteIds }.forEach { album ->
                            if (!owns()) return@withContext
                            try {
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    update(album.album.localToggleLike())
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to update album: ${album.id}")
                            }
                        }
    
                        remoteAlbums.forEach { album ->
                            if (!owns()) return@withContext
                            try {
                                val dbAlbum = database.album(album.id).firstOrNull()
                                if (!owns()) return@withContext
                                YouTube.album(album.browseId).onSuccess { albumPage ->
                                    if (!owns()) return@withContext
                                    if (dbAlbum == null) {
                                        database.withTransaction {
                                            check(owns()) { "Sync owner changed" }
                                            insert(albumPage)
                                        }
                                        database.album(album.id).firstOrNull()?.let { newDbAlbum ->
                                            database.withTransaction {
                                                check(owns()) { "Sync owner changed" }
                                                update(newDbAlbum.album.localToggleLike())
                                            }
                                        }
                                    } else if (dbAlbum.album.bookmarkedAt == null) {
                                        database.withTransaction {
                                            check(owns()) { "Sync owner changed" }
                                            update(dbAlbum.album.localToggleLike())
                                        }
                                    }
                                }.getOrThrow()
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to process album: ${album.id}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(likedAlbums = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("Synced ${remoteAlbums.size} liked albums")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "Error processing liked albums")
                        updateState { copy(likedAlbums = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "Failed to fetch liked albums from YouTube")
                    updateState { copy(likedAlbums = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "Failed to sync liked albums after retries")
                updateState { copy(likedAlbums = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncUploadedAlbums(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncUploadedAlbums - user not logged in")
            return@withContext
        }

        if (!owns()) return@withContext
        updateState { copy(uploadedAlbums = SyncStatus.Syncing, currentOperation = "Syncing uploaded albums") }

        try {
            withRetry(owns = owns) {
                YouTube.library("FEmusic_library_privately_owned_releases").completed(requireComplete = true)
            }.onSuccess { result ->
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        val remoteAlbums = page.items.filterIsInstance<AlbumItem>().reversed()
                        val remoteIds = remoteAlbums.map { it.id }.toSet()
                        val localAlbums = database.albumsUploadedByNameAsc().first()
    
                        localAlbums.filterNot { it.id in remoteIds }.forEach { album ->
                            if (!owns()) return@withContext
                            try {
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    update(album.album.toggleUploaded())
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to update album: ${album.id}")
                            }
                        }
    
                        remoteAlbums.forEach { album ->
                            if (!owns()) return@withContext
                            try {
                                val dbAlbum = database.album(album.id).firstOrNull()
                                if (!owns()) return@withContext
                                YouTube.album(album.browseId).onSuccess { albumPage ->
                                    if (!owns()) return@withContext
                                    if (dbAlbum == null) {
                                        database.withTransaction {
                                            check(owns()) { "Sync owner changed" }
                                            insert(albumPage)
                                        }
                                        database.album(album.id).firstOrNull()?.let { newDbAlbum ->
                                            database.withTransaction {
                                                check(owns()) { "Sync owner changed" }
                                                update(newDbAlbum.album.toggleUploaded())
                                            }
                                        }
                                    } else if (!dbAlbum.album.isUploaded) {
                                        database.withTransaction {
                                            check(owns()) { "Sync owner changed" }
                                            update(dbAlbum.album.toggleUploaded())
                                        }
                                    }
                                }.getOrThrow()
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to process album: ${album.id}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(uploadedAlbums = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("Synced ${remoteAlbums.size} uploaded albums")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "Error processing uploaded albums")
                        updateState { copy(uploadedAlbums = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "Failed to fetch uploaded albums from YouTube")
                    updateState { copy(uploadedAlbums = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "Failed to sync uploaded albums after retries")
                updateState { copy(uploadedAlbums = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncArtistsSubscriptions(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncArtistsSubscriptions - user not logged in")
            return@withContext
        }

        if (!owns()) return@withContext
        updateState { copy(artists = SyncStatus.Syncing, currentOperation = "Syncing artist subscriptions") }

        try {
            withRetry(owns = owns) {
                YouTube.library("FEmusic_library_corpus_artists").completed(requireComplete = true)
            }.onSuccess { result ->
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        val remoteArtists = page.items.filterIsInstance<ArtistItem>()
                        val remoteIds = remoteArtists.map { it.id }.toSet()
                        val localArtists = database.artistsBookmarkedByNameAsc().first()
    
                        localArtists.filterNot { it.id in remoteIds }.forEach { artist ->
                            if (!owns()) return@withContext
                            try {
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    update(artist.artist.localToggleLike())
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to update artist: ${artist.id}")
                            }
                        }
    
                        remoteArtists.forEach { artist ->
                            if (!owns()) return@withContext
                            try {
                                val dbArtist = database.artist(artist.id).firstOrNull()
                                val channelId = artist.channelId ?: if (artist.id.startsWith("UC")) {
                                    try {
                                        if (!owns()) return@withContext
                                        YouTube.getChannelId(artist.id).takeIf { it.isNotEmpty() }
                                    } catch (e: Exception) {
                                        if (e is CancellationException) throw e
                                        null
                                    }
                                } else null
    
                                database.withTransaction {
                                    check(owns()) { "Sync owner changed" }
                                    if (dbArtist == null) {
                                        insert(
                                            ArtistEntity(
                                                id = artist.id,
                                                name = artist.title,
                                                thumbnailUrl = artist.thumbnail,
                                                channelId = channelId,
                                                bookmarkedAt = LocalDateTime.now()
                                            )
                                        )
                                    } else {
                                        val existing = dbArtist.artist
                                        val needsChannelIdUpdate = existing.channelId == null && channelId != null
                                        if (existing.bookmarkedAt == null || needsChannelIdUpdate ||
                                            existing.name != artist.title || existing.thumbnailUrl != artist.thumbnail) {
                                            update(
                                                existing.copy(
                                                    name = artist.title,
                                                    thumbnailUrl = artist.thumbnail,
                                                    channelId = channelId ?: existing.channelId,
                                                    bookmarkedAt = existing.bookmarkedAt ?: LocalDateTime.now(),
                                                    lastUpdateTime = LocalDateTime.now()
                                                )
                                            )
                                        }
                                    }
                                }
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to process artist: ${artist.id}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(artists = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("Synced ${remoteArtists.size} artist subscriptions")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "Error processing artist subscriptions")
                        updateState { copy(artists = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "Failed to fetch artist subscriptions from YouTube")
                    updateState { copy(artists = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "Failed to sync artist subscriptions after retries")
                updateState { copy(artists = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncSavedPlaylists(owns: () -> Boolean) = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncSavedPlaylists - user not logged in")
            return@withContext
        }

        if (!owns()) return@withContext
        updateState { copy(playlists = SyncStatus.Syncing, currentOperation = "Syncing saved playlists") }

        try {
            withRetry(owns = owns) {
                YouTube.library("FEmusic_liked_playlists").completed(requireComplete = true)
            }.onSuccess { result ->
                result.onSuccess { page ->
                    try {
                        if (!owns()) return@withContext
                        var complete = true
                        val allRemotePlaylists = page.items.filterIsInstance<PlaylistItem>()
                            .filterNot { it.id == "LM" || it.id == "SE" }
                            .reversed()
                        val remoteIds = allRemotePlaylists.map { it.id }.toSet()
    
                        val localPlaylists = database.playlistsByNameAsc().first()
    
                        // Onboarding's "What to sync" picks which saved playlists come in; ones already
                        // linked (made here, or picked before) keep syncing. Nothing picked = all of them.
                        val picked = context.dataStore.get(SelectedYtmPlaylistsKey, "")
                            .split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                        val linkedIds = localPlaylists.mapNotNull { it.playlist.browseId }.toSet()
                        val remotePlaylists = if (picked.isEmpty()) allRemotePlaylists
                        else allRemotePlaylists.filter { it.id in picked || it.id in linkedIds }
                        if (!owns()) return@withContext
                        localPlaylists.filterNot { it.playlist.browseId in remoteIds }
                            .filter { it.playlist.browseId != null && it.playlist.bookmarkedAt != null }
                            .forEach { playlist ->
                                if (!owns()) return@withContext
                                try {
                                    database.withTransaction {
                                        check(owns()) { "Sync owner changed" }
                                        update(playlist.playlist.localToggleLike())
                                    }
                                    delay(DB_OPERATION_DELAY_MS)
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    complete = false
                                    Timber.e(e, "Failed to update playlist: ${playlist.id}")
                                }
                            }
    
                        val tagAll = !sourcesTagged()
                        for (playlist in remotePlaylists) {
                            if (!owns()) return@withContext
                            try {
                                val existing = localPlaylists.find { it.playlist.browseId == playlist.id }?.playlist
                                val created = existing == null
                                val playlistEntity = existing ?: PlaylistEntity(
                                        name = playlist.title,
                                        browseId = playlist.id,
                                        thumbnailUrl = playlist.thumbnail,
                                        isEditable = playlist.isEditable,
                                        bookmarkedAt = LocalDateTime.now(),
                                        remoteSongCount = playlist.songCountText?.let {
                                            Regex("""\d+""").find(it)?.value?.toIntOrNull()
                                        },
                                        playEndpointParams = playlist.playEndpoint?.params,
                                        shuffleEndpointParams = playlist.shuffleEndpoint?.params,
                                        radioEndpointParams = playlist.radioEndpoint?.params
                                    )
                                if (created) {
                                    database.withTransaction {
                                        check(owns()) { "Sync owner changed" }
                                        insert(playlistEntity)
                                    }
                                    Timber.d("syncSavedPlaylists: Created new playlist ${playlist.title} (${playlist.id})")
                                } else {
                                    database.withTransaction {
                                        check(owns()) { "Sync owner changed" }
                                        update(playlistEntity, playlist)
                                    }
                                    Timber.d("syncSavedPlaylists: Updated existing playlist ${playlist.title} (${playlist.id})")
                                }
    
                                if (owns() && (created || tagAll)) {
                                    database.withTransaction {
                                        check(owns()) { "Sync owner changed" }
                                        insert(
                                            ImportedPlaylist(
                                                playlistId = playlistEntity.id,
                                                source = ImportSource.YOUTUBE_MUSIC.key,
                                                sessionId = null,
                                                importedAt = LocalDateTime.now(),
                                            ),
                                        )
                                    }
                                }
    
                                if (executeSyncPlaylistUnlocked(playlist.id, playlistEntity.id, owns) != PlaylistSyncResult.Applied) complete = false
                                delay(DB_OPERATION_DELAY_MS)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                complete = false
                                Timber.e(e, "Failed to sync playlist ${playlist.title}")
                            }
                        }
    
                        if (!owns()) return@withContext
                        updateState { copy(playlists = if (complete) SyncStatus.Completed else SyncStatus.Error("Sync incomplete; retry required")) }
                        if (complete) Timber.d("Synced ${remotePlaylists.size} saved playlists")
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Timber.e(e, "Error processing saved playlists")
                        updateState { copy(playlists = SyncStatus.Error(e.message ?: "Unknown error")) }
                    }
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    if (!owns()) return@withContext
                    Timber.e(e, "syncSavedPlaylists: Failed to fetch playlists from YouTube")
                    updateState { copy(playlists = SyncStatus.Error(e.message ?: "Unknown error")) }
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (!owns()) return@withContext
                Timber.e(e, "Failed to sync saved playlists after retries")
                updateState { copy(playlists = SyncStatus.Error(e.message ?: "Unknown error")) }
            }
    
        } finally {
            if (!owns()) updateState { SyncState() }
        }
    }

    private suspend fun executeSyncAutoSyncPlaylists(owns: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!owns() || !isLoggedIn()) {
            Timber.w("Skipping syncAutoSyncPlaylists - user not logged in")
            return@withContext false
        }

        try {
            var complete = true
            val autoSyncPlaylists = database.playlistsByNameAsc().first()
                .filter { it.playlist.isAutoSync && it.playlist.browseId != null }

            Timber.d("syncAutoSyncPlaylists: Found ${autoSyncPlaylists.size} playlists to sync")

            autoSyncPlaylists.forEach { playlist ->
                if (!owns()) return@withContext false
                try {
                    if (executeSyncPlaylistUnlocked(playlist.playlist.browseId!!, playlist.playlist.id, owns) != PlaylistSyncResult.Applied) {
                        complete = false
                    }
                    delay(DB_OPERATION_DELAY_MS)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    complete = false
                    Timber.e(e, "Failed to sync playlist")
                }
            }
            complete && owns()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.e(e, "Error syncing auto-sync playlists")
            false
        }
    }

    internal enum class PlaylistSyncResult { Applied, Deferred, Superseded, Failed }

    internal suspend fun executeSyncPlaylist(browseId: String, playlistId: String): PlaylistSyncResult {
        val generation = syncGeneration.get()
        val account = com.bhavishyadalal.pippo.App.currentAccountRevision()
        val owns = { ownsSync(generation, account) }
        return operationLock.withLock { executeSyncPlaylistUnlocked(browseId, playlistId, owns) }
    }

    private suspend fun executeSyncPlaylistUnlocked(
        browseId: String,
        playlistId: String,
        owns: () -> Boolean,
    ): PlaylistSyncResult = withContext(Dispatchers.IO) {
        if (!owns()) return@withContext PlaylistSyncResult.Superseded
        PlaylistMutationGate.run(playlistId, wait = false) {
            reconcilePlaylist(browseId, playlistId, owns)
        } ?: PlaylistSyncResult.Deferred
    }

    private suspend fun reconcilePlaylist(browseId: String, playlistId: String, owns: () -> Boolean): PlaylistSyncResult =
        try {
            reconcilePlaylistSnapshot(browseId, playlistId, owns)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.e(error, "Playlist synchronization did not complete")
            PlaylistSyncResult.Failed
        }

    private suspend fun reconcilePlaylistSnapshot(
        browseId: String,
        playlistId: String,
        owns: () -> Boolean,
    ): PlaylistSyncResult {
        var before: List<PlaylistSongMap>? = null
        database.withTransaction {
            if (owns() && playlistEntity(playlistId)?.browseId == browseId) {
                before = playlistSongMaps(playlistId, Int.MIN_VALUE)
            }
        }
        val original = before ?: return PlaylistSyncResult.Superseded
        val page = withRetry {
            if (!owns()) return@withRetry null
            YouTube.playlist(browseId).completed(requireComplete = true).getOrThrow()
        }.getOrThrow() ?: return PlaylistSyncResult.Superseded
        val songs = page.songs.map(SongItem::toMediaMetadata)
        val remote = songs.map { RemotePlaylistOccurrence(it.id, it.setVideoId) }
        var committed = false
        database.withTransaction {
            if (!owns() || playlistEntity(playlistId)?.browseId != browseId) return@withTransaction
            val local = playlistSongMaps(playlistId, Int.MIN_VALUE)
            // Defer reconciliation if a user edit arrived during this remote snapshot.
            if (local != original) return@withTransaction
            val seen = PlaylistAddedHere.remoteSeen(context, playlistId)
            val rows = mergePlaylistOccurrences(
                playlistId, local, remote, PlaylistAddedHere.added(context, playlistId), seen,
                PlaylistAddedHere.mappingIds(context, playlistId),
            )
            val keptIds = rows.mapNotNull { it.id.takeIf { id -> id != 0 } }.toHashSet()
            local.filterNot { it.id in keptIds }.map { it.id.toLong() }.chunked(900)
                .forEach { removePlaylistOccurrences(playlistId, it) }
            if (rows.any { it.id == 0 }) songs.distinctBy { it.id }.forEach { song ->
                if (getSongByIdBlocking(song.id) == null) insert(song)
            }
            val previousRows = local.associateBy { it.id }
            rows.forEach { row ->
                if (row.id == 0) insert(row) else if (previousRows[row.id] != row) update(row)
            }
            committed = true
        }
        if (committed && owns()) PlaylistAddedHere.rememberRemote(context, playlistId, remote.map { it.songId })
        return if (committed) PlaylistSyncResult.Applied else PlaylistSyncResult.Superseded
    }

    private suspend fun executeCleanupDuplicatePlaylists() = withContext(Dispatchers.IO) {
        try {
            val allPlaylists = database.playlistsByNameAsc().first()
            val browseIdGroups = allPlaylists
                .filter { it.playlist.browseId != null }
                .groupBy { it.playlist.browseId }

            for ((browseId, playlists) in browseIdGroups) {
                if (playlists.size > 1) {
                    Timber.w("Found ${playlists.size} duplicate playlists for browseId: $browseId")
                    val toKeep = playlists.maxByOrNull { it.songCount } ?: playlists.first()

                    playlists.filter { it.id != toKeep.id }.forEach { duplicate ->
                        try {
                            Timber.d("Removing duplicate playlist: ${duplicate.playlist.name} (${duplicate.id})")
                            database.clearPlaylist(duplicate.id)
                            database.delete(duplicate.playlist)
                            delay(DB_OPERATION_DELAY_MS)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            Timber.e(e, "Failed to remove duplicate playlist: ${duplicate.id}")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.e(e, "Error cleaning up duplicate playlists")
        }
    }

    private suspend fun executeClearAllSyncedContent() = withContext(Dispatchers.IO) {
        Timber.d("clearAllSyncedContent: Starting cleanup")

        updateState { copy(overallStatus = SyncStatus.Syncing, currentOperation = "Clearing synced content") }

        try {
            database.withTransaction {

                val likedSongs = database.likedSongsByNameAsc().first()
                likedSongs.forEach {
                    database.update(it.song.copy(liked = false, likedDate = null))
                }

                val librarySongs = database.songsByNameAsc().first()
                librarySongs.forEach {
                    if (it.song.inLibrary != null) {
                        database.update(it.song.copy(inLibrary = null))
                    }
                }

                val likedAlbums = database.albumsLikedByNameAsc().first()
                likedAlbums.forEach {
                    database.update(it.album.copy(bookmarkedAt = null))
                }

                val subscribedArtists = database.artistsBookmarkedByNameAsc().first()
                subscribedArtists.forEach {
                    database.update(it.artist.copy(bookmarkedAt = null))
                }

                val savedPlaylists = database.playlistsByNameAsc().first()
                savedPlaylists.forEach {
                    if (it.playlist.browseId != null) {
                        database.clearPlaylist(it.playlist.id)
                        database.delete(it.playlist)
                    }
                }

                val uploadedSongs = database.uploadedSongsByNameAsc().first()
                uploadedSongs.forEach {
                    database.update(it.song.copy(isUploaded = false))
                }

                val uploadedAlbums = database.albumsUploadedByCreateDateAsc().first()
                uploadedAlbums.forEach {
                    database.update(it.album.copy(isUploaded = false))
                }
            }

            context.dataStore.edit { settings ->
                settings[LastFullSyncKey] = LocalDateTime.now().toEpochSecond(ZoneOffset.UTC)
            }

            updateState { copy(overallStatus = SyncStatus.Completed, currentOperation = "") }
            Timber.d("clearAllSyncedContent: Cleanup completed successfully")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.e(e, "clearAllSyncedContent: Error during cleanup")
            updateState { copy(overallStatus = SyncStatus.Error(e.message ?: "Unknown error"), currentOperation = "") }
            throw e
        }
    }

    @Synchronized
    fun cancelAllSyncs() {
        syncGeneration.incrementAndGet()
        processingJob?.cancel()
        startProcessingQueue()
        updateState { SyncState() }
    }
}
