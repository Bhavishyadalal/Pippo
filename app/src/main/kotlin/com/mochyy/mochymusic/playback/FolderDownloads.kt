package com.mochyy.mochymusic.playback

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import com.mochyy.mochymusic.utils.DocumentTree
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID

internal class DownloadRenditionChanged : IOException("The resolved file changed while resuming a download")

internal fun isDownloadContentType(contentType: String?): Boolean {
    val mime = contentType.orEmpty().substringBefore(';').trim().lowercase()
    return !mime.startsWith("text/") && !mime.endsWith("+json") &&
        mime !in setOf("application/json", "application/xml", "application/vnd.apple.mpegurl",
            "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl", "application/dash+xml")
}

private fun IOException.rejectedDownload(): Boolean =
    generateSequence<Throwable>(this) { it.cause }.take(12).any {
        it is HttpDataSource.InvalidContentTypeException || (it is HttpDataSource.InvalidResponseCodeException &&
            it.responseCode in setOf(401, 403, 404, 410, 416))
    }

/** Tracks documents owned by Pippo. Only their addresses and sizes are held in app storage. */
internal class FolderDownloads(private val context: Context) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("folder_download_documents", Context.MODE_PRIVATE)

    data class Saved(val uri: Uri, val length: Long, val extension: String, val tree: Uri)

    // A storage failure needs user action. Media3 only automatically retries IOExceptions.
    class StorageFailure(cause: Exception) : Exception(cause.message, cause)

    private class TransferFailure(cause: IOException) : Exception(cause.message, cause)

    private data class Document(
        val tree: Uri,
        val uri: Uri?,
        val name: String,
        val extension: String,
        val length: Long = 0,
        val attempt: String? = null,
    )

    private fun document(id: String): Document? {
        val raw = try {
            prefs.getString(id, null)
        } catch (error: ClassCastException) {
            Log.w(Tag, "Invalid download record", error)
            null
        } ?: return null
        return try {
            val record = JSONObject(raw)
            Document(
                record.getString("tree").toUri(),
                record.optString("uri").takeIf(String::isNotEmpty)?.toUri(),
                record.getString("name"),
                record.getString("extension"),
                record.getLong("length"),
                record.optString("attempt").takeIf(String::isNotEmpty),
            )
        } catch (error: JSONException) {
            Log.w(Tag, "Invalid download record", error)
            null
        }
    }

    private fun save(id: String, doc: Document) {
        val record = JSONObject()
            .put("tree", doc.tree.toString()).put("uri", doc.uri?.toString().orEmpty()).put("name", doc.name)
            .put("extension", doc.extension).put("length", doc.length).put("attempt", doc.attempt.orEmpty())
        if (!prefs.edit().putString(id, record.toString()).commit()) throw IOException("Couldn't record the download file")
    }

    fun saved(id: String, verifyUnknownLength: Boolean = false): Saved? {
        val doc = document(id)?.takeIf { it.length > 0 } ?: return null
        val uri = doc.uri ?: return null
        val readable = runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                val length = descriptor.length
                if (length >= 0) length == doc.length
                else !verifyUnknownLength || descriptor.createInputStream().use { it.read() != -1 }
            } ?: false
        }.getOrDefault(false)
        return Saved(uri, doc.length, doc.extension, doc.tree).takeIf { readable }
    }

    fun hasDocument(id: String): Boolean = prefs.contains(id)

    fun isDirectTransfer(id: String): Boolean =
        hasDocument(id) || !prefs.getString("destination:$id", null).isNullOrEmpty()

    fun canRepair(id: String): Boolean {
        val doc = document(id) ?: return true
        return hasFolderAccess(doc.tree)
    }

    private fun hasFolderAccess(tree: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }

    fun clearDestination(id: String) {
        prefs.edit().remove("destination:$id").apply()
    }

    private fun destinationFor(id: String, choose: () -> Uri?): Uri? {
        val key = "destination:$id"
        prefs.getString(key, null)?.let { return it.takeIf(String::isNotEmpty)?.toUri() }
        val tree = choose()
        if (!prefs.edit().putString(key, tree?.toString().orEmpty()).commit()) {
            throw IOException("Couldn't record the download destination")
        }
        return tree
    }

    // A provider error or an incomplete directory listing is not proof of deletion.
    // Only retire an old record when both its URI and its exact owned names are absent.
    private fun definitelyMissing(doc: Document): Boolean {
        if (!hasFolderAccess(doc.tree)) return false
        val uri = doc.uri ?: return false
        val absent = resolver.query(
            uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null,
        )?.use { cursor ->
            !cursor.moveToFirst() && !cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)
        } ?: false
        if (!absent) return false
        val tree = DocumentTree(resolver, doc.tree)
        return tree.findDocument(doc.name) == null && tree.findDocument("${doc.name}.partial") == null
    }

    private val songLocks = Array(32) { java.util.concurrent.locks.ReentrantLock() }
    private fun lockFor(id: String) = songLocks[(id.hashCode() and Int.MAX_VALUE) % songLocks.size]

    private fun delete(id: String, attempt: String?, replaceIncomplete: Boolean = false) {
        val doc = document(id)
        if (doc == null) {
            if (prefs.contains(id) && !prefs.edit().remove(id).commit()) {
                throw IOException("Couldn't clear the invalid download record")
            }
            return
        }
        if (doc.attempt != null && doc.attempt != attempt && !(replaceIncomplete && doc.length == 0L)) return
        if (!hasFolderAccess(doc.tree)) throw IOException("Pippo no longer has access to the chosen download folder")
        // Querying explicitly distinguishes a deleted document from a folder we can no longer access.
        val tree = DocumentTree(resolver, doc.tree)
        val uri = doc.uri
        val exists = uri != null && runCatching {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.moveToFirst() } == true
        }.getOrDefault(false)
        val owned = when {
            exists -> uri
            doc.length > 0 -> tree.findDocument(doc.name)?.takeIf { it == doc.uri }
            else -> tree.findDocument(doc.name) ?: tree.findDocument("${doc.name}.partial")
        }
        if (owned != null && !DocumentsContract.deleteDocument(resolver, owned)) {
            throw IOException("Couldn't remove the download from its folder")
        }
        if (!prefs.edit().remove(id).commit()) throw IOException("Couldn't update the download record")
    }

    fun downloader(
        request: DownloadRequest,
        createCached: () -> Downloader,
        sourceFactory: DataSource.Factory,
        destination: () -> Uri?,
        clearStream: (retrySameProvider: Boolean, rejected: Boolean) -> Unit,
    ): Downloader = object : Downloader {
        private val attempt = request.data.downloadPolicy()?.attemptId
        @Volatile private var cancelled = false
        @Volatile private var cached = createCached()
        private var furthestByte = 0L
        private var attempts = 0

        override fun download(progressListener: Downloader.ProgressListener?) {
            val lock = lockFor(request.id)
            lock.lockInterruptibly()
            try {
                downloadOwned(progressListener)
            } finally {
                lock.unlock()
            }
        }

        private fun downloadOwned(progressListener: Downloader.ProgressListener?) {
            checkActive()
            // A completed document can survive a process stop before Media3 committed its state.
            var previous = document(request.id)
            val older = previous
            if (older != null && older.attempt != null && older.attempt != attempt && older.length > 0) {
                storage {
                    if (!definitelyMissing(older)) throw IOException("Another download attempt owns this file")
                    // No audio deletion here. The per-song lock protects the stale metadata,
                    // and a new destination can now follow the current request's policy.
                    if (!prefs.edit().remove(request.id).remove("destination:${request.id}").commit()) {
                        throw IOException("Couldn't retire missing download metadata")
                    }
                }
                previous = null
            }
            val tree = previous?.tree ?: storage { destinationFor(request.id, destination) }
            if (tree == null) {
                if (hasDocument(request.id)) {
                    throw StorageFailure(IOException("Choose a download folder to repair this file"))
                }
                try {
                    cached.download(progressListener)
                } catch (error: IOException) {
                    checkActive()
                    val rejected = error.rejectedDownload()
                    if (rejected || error is DownloadRenditionChanged) {
                        // Media3's CacheWriter retains its next position. Replace it
                        // together with the rejected spans before retrying from zero.
                        attempts++
                        clearStream(attempts == 1, rejected)
                        if (attempts >= MaxAttempts) throw TransferFailure(error)
                        cached = createCached()
                        checkActive()
                    }
                    throw error
                }
                return
            }
            try {
                storage {
                    if (!hasFolderAccess(tree)) throw IOException("Pippo no longer has access to the chosen download folder")
                }
                saved(request.id)?.let {
                    progressListener?.onProgress(it.length, it.length, 100f)
                    return
                }
                storage { delete(request.id, attempt, replaceIncomplete = true) }
                attempts++
                val progress = Downloader.ProgressListener { length, bytes, percent ->
                    // Media3 resets retries when bytes advance. A retry starts at zero, so report
                    // only new progress until it passes the point the previous attempt reached.
                    if (bytes > furthestByte || percent == 100f) {
                        furthestByte = bytes
                        progressListener?.onProgress(length, bytes, percent)
                    }
                }
                write(request, tree, sourceFactory, progress, ::checkActive)
            } catch (error: Exception) {
                if (document(request.id)?.length == 0L) {
                    runCatching { delete(request.id, attempt) }
                        .onFailure { Log.w(Tag, "Couldn't clean up an incomplete file", it) }
                }
                checkActive()
                if (error is IOException) {
                    val rejected = error.rejectedDownload()
                    clearStream(attempts == 1 && rejected, rejected)
                    // Each direct retry starts from zero. Cap attempts even if Media3 sees progress.
                    if (attempts >= MaxAttempts) throw TransferFailure(error)
                }
                throw error
            }
        }

        private fun checkActive() {
            if (cancelled || Thread.currentThread().isInterrupted) throw InterruptedException()
        }

        override fun cancel() {
            cancelled = true
            cached.cancel()
        }

        override fun remove() {
            val lock = lockFor(request.id)
            lock.lock()
            try {
                val existing = document(request.id)
                if (existing?.attempt != null && existing.attempt != attempt) return
                delete(request.id, attempt)
                clearDestination(request.id)
                cached.remove()
            } finally {
                lock.unlock()
            }
        }
    }

    private inline fun <T> storage(action: () -> T): T = try {
        action()
    } catch (interrupted: InterruptedException) {
        throw interrupted
    } catch (error: Exception) {
        throw StorageFailure(error)
    }

    private fun write(
        request: DownloadRequest,
        tree: Uri,
        sourceFactory: DataSource.Factory,
        listener: Downloader.ProgressListener?,
        checkActive: () -> Unit,
    ) {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val source = sourceFactory.createDataSource()
        try {
            val spec = DataSpec.Builder().setUri(request.uri).setKey(request.customCacheKey ?: request.id).build()
            val length = source.open(spec)
            checkActive()
            val input = BufferedInputStream(object : InputStream() {
                private val singleByte = ByteArray(1)
                override fun read(): Int = if (read(singleByte, 0, 1) < 0) -1 else singleByte[0].toInt() and 0xff
                override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    checkActive()
                    return source.read(buffer, offset, count)
                }
            }, 64 * 1024)
            val header = ByteArray(64)
            input.mark(header.size)
            var read = 0
            while (read < header.size) {
                val count = input.read(header, read, header.size - read)
                if (count < 0) break
                read += count
            }
            input.reset()
            if (read == 0) throw IOException("The provider sent an empty audio file")
            val extension = downloadAudioExtension(header, read)
                ?: throw IOException("The provider returned an unrecognized audio container")
            val title = DocumentTree.safeName(request.data.downloadTitle(), "Song")
            val name = "$title [${UUID.randomUUID().toString().take(12)}].$extension"
            val planned = Document(tree, null, name, extension, attempt = request.data.downloadPolicy()?.attemptId)
            val staged = storage {
                // Record the name before creation so an interrupted write can always be cleaned up.
                save(request.id, planned)
                val uri = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", "$name.partial")
                    ?: throw IOException("Couldn't create the download in the chosen folder")
                save(request.id, planned.copy(uri = uri))
                uri
            }
            var written = 0L
            val output = storage {
                resolver.openOutputStream(staged, "wt") ?: throw IOException("Couldn't open the download file")
            }
            val stream = output.buffered(64 * 1024)
            var transferFailure: Throwable? = null
            try {
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    written += count
                    if (length >= 0 && written > length) throw IOException("The provider sent more bytes than expected")
                    storage { stream.write(buffer, 0, count) }
                    val progress = if (length > 0) {
                        (written * 100.0 / length).toFloat().coerceAtMost(99f)
                    } else C.PERCENTAGE_UNSET.toFloat()
                    listener?.onProgress(length, written, progress)
                }
            } catch (error: Throwable) {
                transferFailure = error
                throw error
            } finally {
                if (transferFailure == null) storage { stream.close() }
                else runCatching { stream.close() }
            }
            if (written == 0L) throw IOException("The provider sent an empty audio file")
            if (length >= 0 && written != length) throw IOException("The download ended before the entire file arrived")
            checkActive()
            storage {
                val uri = DocumentsContract.renameDocument(resolver, staged, name)
                    ?: throw IOException("This folder couldn't publish the completed download")
                save(request.id, planned.copy(uri = uri, length = written))
            }
            listener?.onProgress(written, written, 100f)
        } finally {
            runCatching { source.close() }
        }
    }

    private companion object {
        const val Tag = "FolderDownloads"
        const val MaxAttempts = 4
    }
}

internal fun downloadAudioExtension(head: ByteArray, read: Int): String? {
    val size = read.coerceIn(0, head.size)
    if (size < 4) return null
    fun at(offset: Int, text: String) =
        offset >= 0 && offset <= size - text.length &&
            text.indices.all { head[offset + it] == text[it].code.toByte() }
    return when {
        at(0, "fLaC") -> "flac"
        at(0, "OggS") -> if (size >= 36 && (28..size - 8).any { at(it, "OpusHead") }) "opus" else "ogg"
        at(0, "ADIF") || (head[0] == 0xFF.toByte() && (head[1].toInt() and 0xF6) == 0xF0) -> "aac"
        at(0, "ID3") || (head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0) -> "mp3"
        (at(0, "RIFF") || at(0, "RF64")) && at(8, "WAVE") -> "wav"
        at(0, "FORM") && (at(8, "AIFF") || at(8, "AIFC")) -> "aiff"
        at(0, "caff") -> "caf"
        at(0, "MAC ") -> "ape"
        at(0, "wvpk") -> "wv"
        at(4, "ftyp") || at(4, "moov") || at(4, "mdat") || at(4, "wide") -> "m4a"
        head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte() -> "webm"
        else -> null
    }
}

internal data class SavedDownload(val token: String, val cacheKey: String, val length: Long) {
    fun request(spec: DataSpec): DataSpec {
        val remaining = length - spec.position
        if (remaining < 0) throw IOException("Read past the saved audio file")
        val builder = spec.buildUpon().setKey(cacheKey).setCustomData(this)
        if (remaining > 0 && (spec.length == C.LENGTH_UNSET.toLong() || spec.length > remaining)) {
            builder.setLength(remaining)
        }
        return builder.build()
    }
}

/** Keeps content-provider reads out of both audio caches and preserves scheme-less cache requests. */
internal class DownloadPlaybackDataSource(
    private val content: DataSource,
    private val cached: DataSource,
    private val downloaded: DataSource,
) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        content.addTransferListener(transferListener)
        cached.addTransferListener(transferListener)
        downloaded.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        check(active == null)
        val source = when {
            dataSpec.uri.scheme == "content" -> content
            dataSpec.customData is SavedDownload -> downloaded
            else -> cached
        }
        active = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(active).read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }
}
