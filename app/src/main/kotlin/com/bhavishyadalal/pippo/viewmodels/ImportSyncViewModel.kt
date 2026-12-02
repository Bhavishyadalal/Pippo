// ImportSyncViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bhavishyadalal.pippo.App
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.importer.ImportOptions
import com.bhavishyadalal.pippo.importer.ImportProgress
import com.bhavishyadalal.pippo.importer.LinkImportException
import com.bhavishyadalal.pippo.importer.LinkImporter
import com.bhavishyadalal.pippo.importer.MusicImportService
import com.bhavishyadalal.pippo.importer.PippoCsvExporter
import com.bhavishyadalal.pippo.importer.ParsedImport
import com.bhavishyadalal.pippo.importer.YouTubeSyncManager
import com.bhavishyadalal.pippo.importer.YtSyncState
import com.bhavishyadalal.pippo.importer.parseImportCsv
import com.bhavishyadalal.pippo.utils.SyncUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import timber.log.Timber
import javax.inject.Inject

sealed interface PendingImport {
    data object Idle : PendingImport
    data class Loading(val label: String) : PendingImport
    data class Ready(val parsed: ParsedImport, val sourceLabel: String) : PendingImport
    data class Failed(val message: String) : PendingImport
}

@HiltViewModel
class ImportSyncViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val importService: MusicImportService,
    private val youTubeSync: YouTubeSyncManager,
    private val syncUtils: SyncUtils,
) : ViewModel() {

    val importProgress: StateFlow<ImportProgress> = importService.progress
    val youTubeState: StateFlow<YtSyncState> = youTubeSync.state

    private val _pending = MutableStateFlow<PendingImport>(PendingImport.Idle)
    val pending: StateFlow<PendingImport> = _pending.asStateFlow()

    private val _exportMessage = MutableStateFlow<String?>(null)
    val exportMessage: StateFlow<String?> = _exportMessage.asStateFlow()

    private var loadJob: Job? = null

    fun loadLink(link: String) {
        val source = LinkImporter.detect(link)?.label ?: "link"
        launchPreview("Reading the $source playlist…") {
            try {
                PendingImport.Ready(LinkImporter.fetch(link), source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkImportException) {
                PendingImport.Failed(e.message ?: "Couldn't read that link.")
            } catch (e: Exception) {
                Timber.e(e, "Link import failed")
                PendingImport.Failed("Couldn't read that link.")
            }
        }
    }

    /** [sourceLabel] is only for the review dialog ("Pippo backup", "TuneMyMusic"). */
    fun loadFile(uri: Uri, sourceLabel: String) {
        launchPreview("Reading the file…") {
            try {
                val size = queryColumn(uri, OpenableColumns.SIZE)?.toLongOrNull()
                if (size != null && size > MAX_CSV_BYTES) {
                    PendingImport.Failed("That file is too big to be a playlist export.")
                } else {
                    val text = readBoundedCsv(uri)
                        ?: return@launchPreview PendingImport.Failed("That file is too big to be a playlist export.")
                    val fileName = queryColumn(uri, OpenableColumns.DISPLAY_NAME)
                        ?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Imported playlist"
                    val parsed = parseImportCsv(text, fallbackPlaylistName = fileName)
                    if (parsed.totalSongs == 0 && parsed.totalPlaylists == 0) {
                        PendingImport.Failed("No songs in that file. It needs a header row with at least a \"Track name\" column.")
                    } else {
                        PendingImport.Ready(parsed, sourceLabel)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "File import failed")
                PendingImport.Failed("Couldn't read that file. Make sure it's a .csv export.")
            }
        }
    }

    /** Publish only from the current, non-cancelled request on the ViewModel's Main scope. */
    private fun launchPreview(label: String, read: suspend () -> PendingImport) {
        loadJob?.cancel()
        _pending.value = PendingImport.Loading(label)
        loadJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { read() }
            currentCoroutineContext().ensureActive()
            _pending.value = result
        }
    }

    /** Providers may omit or misreport SIZE; enforce the byte budget while reading as well. */
    private suspend fun readBoundedCsv(uri: Uri): String? {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Couldn't open that file")
        return input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_CSV_BYTES) return@use null
                output.write(buffer, 0, count)
            }
            output.toString(Charsets.UTF_8.name())
        }
    }

    /** Something already read elsewhere (an account import) goes straight to the review dialog. */
    fun offer(parsed: ParsedImport, sourceLabel: String) {
        loadJob?.cancel()
        _pending.value = PendingImport.Ready(parsed, sourceLabel)
    }

    fun dismissPending() {
        loadJob?.cancel()
        _pending.value = PendingImport.Idle
    }

    /** False when another import is still running. */
    fun startImport(parsed: ParsedImport, mirrorToYouTube: Boolean): Boolean {
        val started = importService.startImport(parsed, ImportOptions(mirrorToYouTube = mirrorToYouTube))
        if (started) {
            loadJob?.cancel()
            _pending.value = PendingImport.Idle
        }
        return started
    }

    fun cancelImport() = importService.cancel()

    fun clearFinishedImport() = importService.clearFinished()

    fun export(uri: Uri) {
        _exportMessage.value = "Exporting…"
        viewModelScope.launch(Dispatchers.IO) {
            _exportMessage.value = try {
                val (csv, summary) = PippoCsvExporter.build(database)
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    // the BOM makes Excel read names in any script correctly; our reader skips it
                    out.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                    out.write(csv.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Couldn't write the file")
                "Exported ${summary.likedSongs} liked songs and ${summary.playlists} playlists (${summary.playlistSongs} songs)."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Export failed")
                "Export failed: ${e.message ?: "unknown error"}"
            }
        }
    }

    fun clearExportMessage() {
        _exportMessage.value = null
    }

    fun syncNow() = youTubeSync.syncNow()
    fun pullHistoryNow() = youTubeSync.pullHistoryNow()
    fun uploadLocalPlaylists() = youTubeSync.uploadLocalPlaylists()
    fun undoLastSync(withYouTube: Boolean) = youTubeSync.undoLastSync(withYouTube)
    fun clearYouTubeMessage() = youTubeSync.clearMessage()

    /** Signs out but keeps everything already synced in the library. */
    fun signOut() {
        val revision = App.beginAccountChange()
        viewModelScope.launch(Dispatchers.IO) {
            try { syncUtils.withAccountCleanup { App.forgetAccount(context, revision = revision) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { com.bhavishyadalal.pippo.utils.reportException(error) }
        }
    }

    private fun queryColumn(uri: Uri, column: String): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    private companion object {
        const val MAX_CSV_BYTES = 40L * 1024 * 1024
    }
}
