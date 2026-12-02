// MusicImportService.kt

package com.bhavishyadalal.pippo.importer

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.ImportSession
import com.bhavishyadalal.pippo.extensions.isUserLoggedIn
import com.bhavishyadalal.pippo.importer.account.AccountImportException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MusicImportService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Timber.e(throwable, "Music import coroutine exception")
        }
    }
    private val importJob = SupervisorJob()
    private val importScope = CoroutineScope(Dispatchers.IO + importJob + exceptionHandler)
    @Volatile private var runningJob: Job? = null
    private val workerLock = kotlinx.coroutines.sync.Mutex()

    // Persist only the existence of an unfinished operation, never its credentials,
    // source URL or in-memory matching request. Already committed Room data stays intact.
    private val interruptionMarker = AtomicFile(File(context.noBackupFilesDir, "music_import_active_v1"))
    private fun interruptedImport(): Boolean = try {
        interruptionMarker.readFully()
        true
    } catch (_: FileNotFoundException) {
        false
    } catch (error: Exception) {
        Timber.w(error, "Could not read import recovery marker")
        true
    }

    private fun markImportActive() {
        val output = interruptionMarker.startWrite()
        try {
            output.write(byteArrayOf(1))
            interruptionMarker.finishWrite(output)
        } catch (error: Exception) {
            interruptionMarker.failWrite(output)
            throw error
        }
    }

    private val _progress = MutableStateFlow(
        if (interruptedImport()) ImportProgress(
            isDone = true,
            error = "The previous import may have been interrupted. Check your library and retry or re-sync if needed.",
        ) else ImportProgress(),
    )
    val progress: StateFlow<ImportProgress> = _progress.asStateFlow()

    /** the work itself; one import or re-sync runs at a time, so they share it */
    private val steps = ImportSteps(context, database, _progress)

    /** re-syncs waiting behind the one running, and whether a re-sync run is going (guarded by the queue) */
    private val resyncQueue = ArrayDeque<ResyncRequest>()
    private var resyncing = false

    val isRunning: Boolean get() = runningJob?.isCompleted == false || workerLock.isLocked

    // LAZY admission ensures completion (including cancellation before entry) owns the registered job.
    private fun launchOwned(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        val job = importScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            markImportActive()
            try {
                block()
                interruptionMarker.delete()
            } catch (cancelled: CancellationException) {
                // Both import paths finish their non-cancellable cleanup before cancellation
                // reaches here. A process death cannot execute this handler.
                interruptionMarker.delete()
                throw cancelled
            }
        }
        runningJob = job
        job.invokeOnCompletion { error ->
            synchronized(this) {
                if (runningJob !== job) return@synchronized
                synchronized(resyncQueue) { resyncQueue.clear(); resyncing = false }
                steps.ownsRemoteBatch = { false }
                if (error != null || _progress.value.isRunning) {
                    _progress.update { it.copy(isRunning = false, isDone = true,
                        cancelled = error is CancellationException, currentLabel = "",
                        error = if (error != null && error !is CancellationException) "Import cleanup failed" else it.error) }
                }
            }
        }
        job.start()
    }

    /** starts an import in the background; false if one is already running */
    @Synchronized
    fun startImport(parsed: ParsedImport, options: ImportOptions = ImportOptions()): Boolean {
        if (isRunning) return false
        val account = com.bhavishyadalal.pippo.App.currentAccountRevision()
        steps.ownsRemoteBatch = { com.bhavishyadalal.pippo.App.ownsAccountChange(account) }
        steps.source = parsed.provider ?: ImportSource.OTHER
        _progress.value = ImportProgress(isRunning = true, totalTracks = parsed.totalSongs, source = parsed.provider)
        launchOwned {
            try {
                steps.sessionId = database.insert(ImportSession(source = steps.source.key, startedAt = LocalDateTime.now()))
                steps.runImport(parsed, options)
                _progress.update { it.copy(isRunning = false, isDone = true, currentLabel = "") }
                val done = _progress.value
                ImportNotices.importFinished(context, done.matchedTracks, done.totalTracks)
            } catch (e: CancellationException) {
                _progress.update { it.copy(isRunning = false, isDone = true, cancelled = true, currentLabel = "") }
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Import failed")
                _progress.update {
                    it.copy(isRunning = false, isDone = true, currentLabel = "", error = e.message ?: "Import failed")
                }
            } finally {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { steps.sessionId?.let { database.deleteImportSessionIfEmpty(it) } }
                } finally { steps.sessionId = null }
            }
        }
        return true
    }

    /** re-reads imported playlists and adds songs new on the service to their end, ones the user removed here stay out, requests during a run join it, false while an import runs */
    @Synchronized
    fun startResync(requests: List<ResyncRequest>): Boolean {
        val first = requests.firstOrNull() ?: return true
        synchronized(resyncQueue) {
            if (resyncing) {
                if (runningJob?.isCancelled == true) return false
                resyncQueue.addAll(requests)
                _progress.update { it.copy(resync = it.resync?.copy(playlists = it.resync.playlists + requests.size)) }
                return true
            }
            if (isRunning) return false
            resyncQueue.addAll(requests)
            resyncing = true
        }
        val account = com.bhavishyadalal.pippo.App.currentAccountRevision()
        steps.ownsRemoteBatch = { com.bhavishyadalal.pippo.App.ownsAccountChange(account) }
        _progress.value = ImportProgress(isRunning = true, source = first.source, resync = ResyncSummary(first.playlistName, playlists = requests.size))
        launchOwned {
            try {
                while (true) {
                    val next = synchronized(resyncQueue) {
                        resyncQueue.removeFirstOrNull().also { if (it == null) resyncing = false }
                    } ?: break
                    resyncOne(next)
                }
                _progress.update { it.copy(isRunning = false, isDone = true, currentLabel = "") }
                ImportNotices.resyncFinished(context, _progress.value)
            } catch (e: CancellationException) {
                synchronized(resyncQueue) {
                    resyncQueue.clear()
                    resyncing = false
                }
                _progress.update { it.copy(isRunning = false, isDone = true, cancelled = true, currentLabel = "") }
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Resync failed")
                _progress.update { it.copy(isRunning = false, isDone = true, currentLabel = "", error = e.message ?: "Import failed") }
            } finally {
                synchronized(resyncQueue) { resyncQueue.clear(); resyncing = false }
            }
        }
        return true
    }

    /** one playlist of a re-sync run. a playlist that fails is noted and the run goes on */
    private suspend fun resyncOne(request: ResyncRequest) {
        steps.source = request.source
        _progress.update {
            it.copy(
                source = request.source,
                currentLabel = "Reading \"${request.playlistName}\" on ${request.source.label}",
                resync = it.resync?.copy(playlistName = request.playlistName),
            )
        }
        var ownSession: Long? = null
        try {
            val read = request.read()
            val playlist = database.playlist(request.playlistId).first()?.playlist
                ?: throw LinkImportException("That playlist isn't in your library any more.")
            // new songs go in under the import that brought the playlist so undoing it takes them too, a playlist copied from a youtube page never put its songs in the library
            val owner = database.getImportedPlaylist(playlist.id)?.sessionId
            if (owner != null) {
                steps.sessionId = owner.takeIf { database.importSessionExists(it) }
                    ?: database.insert(ImportSession(source = steps.source.key, startedAt = LocalDateTime.now())).also { ownSession = it }
            }
            val fresh = steps.record.newTracks(playlist.id, read.tracks)
            _progress.update { it.copy(totalTracks = it.totalTracks + fresh.size) }
            val added = steps.topUp(
                steps.newMatcher(), playlist, fresh, context.isUserLoggedIn(),
                intoLibrary = owner != null, sourceTracks = read.tracks, origin = read.origin,
            )
            _progress.update { progress ->
                progress.copy(resync = progress.resync?.let {
                    it.copy(
                        done = it.done + 1,
                        added = it.added + added.size,
                        playlistsChanged = it.playlistsChanged + if (added.isEmpty()) 0 else 1,
                        note = it.note ?: read.note,
                    )
                })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Re-sync of ${request.playlistName} failed")
            val reason = when (e) {
                is LinkImportException, is AccountImportException -> e.message
                else -> null
            } ?: "Check your connection and try again."
            _progress.update { progress ->
                progress.copy(
                    error = reason,
                    resync = progress.resync?.let { it.copy(done = it.done + 1, failed = it.failed + request.playlistName) },
                )
            }
        } finally {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { ownSession?.let { database.deleteImportSessionIfEmpty(it) } }
            } finally { steps.sessionId = null }
        }
    }

    /** stops after the current song; everything imported so far stays */
    @Synchronized
    fun cancel() {
        runningJob?.cancel()
    }

    /** forgets a finished import's summary so the next one starts clean */
    @Synchronized
    fun clearFinished() {
        if (!isRunning) {
            // Explicit dismissal acknowledges an interruption notice. No library rows are removed.
            interruptionMarker.delete()
            _progress.value = ImportProgress()
        }
    }

    /** early imports made a playlist named after the service and never filled the library, file their songs into the library once and keep the playlist since it may have been edited */
    suspend fun repairEarlierImports() {
        synchronized(this) {
            if (isRunning || !workerLock.tryLock()) return
        }
        try {
        val legacy = database.playlistsByNameAsc().first()
            .filter { it.playlist.isEditable && it.playlist.browseId == null && it.playlist.name in LegacyLibraryPlaylists }
        for (playlist in legacy) {
            val songIds = database.playlistSongs(playlist.id).first().map { it.song.id }
            if (songIds.isEmpty()) continue
            val tagged = database.importedSongIds().toSet()
            val missing = songIds.filter { id ->
                id !in tagged || database.getSongById(id)?.song?.inLibrary == null
            }
            if (missing.isEmpty()) continue
            steps.source = LegacyLibraryPlaylists.getValue(playlist.playlist.name)
            steps.fileIntoLibrary(missing)
        }
        } finally {
            steps.source = ImportSource.OTHER
            workerLock.unlock()
        }
    }

    private companion object {
        /** what earlier versions named the playlist they made of a service's whole library */
        val LegacyLibraryPlaylists = mapOf("Apple Music library" to ImportSource.APPLE_MUSIC)
    }
}
