// DownloadExporter.kt

package com.bhavishyadalal.pippo.playback

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.exoplayer.offline.Download
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.LyricsEntity
import com.mochyy.mochymusic.db.entities.Song
import com.bhavishyadalal.pippo.songedit.LyricsFileReader
import com.bhavishyadalal.pippo.ui.utils.resize
import com.bhavishyadalal.pippo.utils.DocumentTree
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

// the folder everything goes into, wherever the user points the export
private const val RootFolder = "mochy-preserve"

private const val CoverPx = 1200

private val SyncedLine = Regex("^\\s*\\[\\d+:\\d", RegexOption.MULTILINE)

// how the exported songs are sorted into folders
enum class ExportLayout { Playlists, Albums }

data class ExportChoice(val layout: ExportLayout, val covers: Boolean, val lyrics: Boolean)

sealed interface ExportStep {
    data object Idle : ExportStep
    data class Working(val done: Int, val total: Int) : ExportStep
    data class Done(val songs: Int, val skipped: Int) : ExportStep
    data class Failed(val message: String) : ExportStep
}

// copies downloaded songs out as plain files into a folder the user picked; where mochy keeps its own downloads never changes
@Singleton
class DownloadExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val downloadUtil: DownloadUtil,
) {
    // one song headed for one folder; [folderCover] is the picture that folder shares, when it has one
    private class Entry(val path: List<String>, val song: Song, val folderCover: String?)

    // app-wide so leaving the storage page doesn't stop an export halfway
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _step = MutableStateFlow<ExportStep>(ExportStep.Idle)
    val step: StateFlow<ExportStep> = _step.asStateFlow()

    fun start(tree: Uri, choice: ExportChoice) {
        if (_step.value is ExportStep.Working) return
        _step.value = ExportStep.Working(0, 0)
        scope.launch {
            runCatching { export(tree, choice) }
                .onSuccess { _step.value = it }
                .onFailure {
                    Log.e("DownloadExporter", "Export stopped", it)
                    _step.value = ExportStep.Failed(context.getString(R.string.storage_export_failed))
                }
        }
    }

    fun clear() {
        if (_step.value !is ExportStep.Working) _step.value = ExportStep.Idle
    }

    internal suspend fun copyCompletedDownload(tree: Uri, mediaId: String) {
        if (downloadUtil.downloads.value[mediaId]?.state != Download.STATE_COMPLETED) throw IOException("The download is not complete")
        if (downloadUtil.isFolderDownload(mediaId)) {
            // Already saved directly to a folder; do not silently report a copy of missing bytes.
            val file = downloadUtil.folderDownload(mediaId) ?: throw IOException("The downloaded file is unavailable")
            if (file.tree != tree) throw IOException("The download is already saved in a different folder")
            return
        }
        val song = database.song(mediaId).first() ?: throw IOException("Downloaded song metadata is unavailable")
        val audio = audioOf(mediaId) ?: throw IOException("The download is incomplete")
        val documents = DocumentTree(context.contentResolver, tree)
        // Different recordings can have identical titles and credits. Keep a stable name on retry.
        val identity = "$mediaId:${audio.spans.sumOf(File::length)}"
        val suffix = UUID.nameUUIDFromBytes(identity.toByteArray()).toString().take(12)
        writeAudio(documents, documents.rootId, "${baseName(song)} [$suffix]", audio, tagsOf(song, null, null), keepExisting = true)
    }

    private suspend fun export(tree: Uri, choice: ExportChoice): ExportStep.Done {
        val ids = downloadUtil.downloads.value.values.filter { it.state == Download.STATE_COMPLETED }.map { it.request.id }
        val songs = if (ids.isEmpty()) emptyList() else database.getSongsByIds(ids)
        val entries = when (choice.layout) {
            ExportLayout.Playlists -> byPlaylist(songs)
            ExportLayout.Albums -> byAlbum(songs)
        }
        val documents = DocumentTree(context.contentResolver, tree)
        val root = documents.folder(documents.rootId, RootFolder)
        val folders = HashMap<List<String>, String>()
        val usedNames = HashMap<List<String>, MutableSet<String>>()
        val coveredFolders = HashSet<List<String>>()
        val covers = CoverMemo()
        var skipped = 0

        entries.forEachIndexed { index, entry ->
            _step.value = ExportStep.Working(index, entries.size)
            val folder = folders.getOrPut(entry.path) {
                entry.path.fold(root) { parent, name -> documents.folder(parent, name) }
            }
            val stored = downloadUtil.folderDownload(entry.song.id)
            val audio = if (stored == null) audioOf(entry.song.id) else null
            if (stored == null && audio == null) {
                skipped++
                return@forEachIndexed
            }
            val base = uniqueName(usedNames.getOrPut(entry.path) { HashSet() }, baseName(entry.song))
            val lyrics = if (choice.lyrics) lyricsOf(entry.song.id) else null
            val cover = if (choice.covers) (entry.folderCover ?: entry.song.song.thumbnailUrl)?.let { covers.get(it) } else null
            val tags = tagsOf(entry.song, lyrics?.first, cover)
            if (stored != null) {
                documents.write(folder, "$base.${stored.extension}") { output ->
                    val input = context.contentResolver.openInputStream(stored.uri)
                        ?: throw IOException("Couldn't open the saved download")
                    input.use {
                        when (stored.extension) {
                            "opus" -> ExportTagWriter.copyOpus(it.buffered(), output, tags)
                            "flac" -> ExportTagWriter.copyFlac(it.buffered(), output, tags)
                            else -> it.copyTo(output, 64 * 1024)
                        }
                    }
                }
            } else if (audio != null) {
                writeAudio(documents, folder, base, audio, tags)
            }

            lyrics?.let { (text, ext) ->
                documents.write(folder, "$base.$ext") { it.write(text.toByteArray()) }
            }
            if (cover != null) {
                // an album folder shares one cover.jpg, a mixed folder gets a picture per song; a missing cover never stops the songs
                val name = if (entry.folderCover != null) "cover.jpg".takeIf { coveredFolders.add(entry.path) } else "$base.jpg"
                if (name != null) runCatching { documents.write(folder, name) { it.write(cover.jpeg) } }
            }
        }
        return ExportStep.Done(songs = entries.size - skipped, skipped = skipped)
    }

    // liked songs and each playlist get a folder under Playlist, everything in neither goes in Music
    private suspend fun byPlaylist(songs: List<Song>): List<Entry> {
        val byId = songs.associateBy { it.id }
        val out = ArrayList<Entry>()
        val placed = HashSet<String>()
        val playlistFolder = context.getString(R.string.storage_export_folder_playlists)

        val liked = songs.filter { it.song.liked }.sortedByDescending { it.song.likedDate }
        liked.forEach { out += Entry(listOf(playlistFolder, context.getString(R.string.storage_export_folder_liked)), it, null) }
        placed += liked.map { it.id }

        val playlistIds = if (byId.isEmpty()) emptyList() else database.playlistIdsContainingSongs(byId.keys.toList())
        val takenNames = HashSet<String>()
        for (playlistId in playlistIds) {
            val playlist = database.playlist(playlistId).first() ?: continue
            val name = uniqueName(takenNames, DocumentTree.safeName(playlist.playlist.name, playlistId))
            database.playlistSongs(playlistId).first()
                .mapNotNull { byId[it.map.songId] }
                .distinctBy { it.id }
                .forEach { song ->
                    out += Entry(listOf(playlistFolder, name), song, null)
                    placed += song.id
                }
        }

        val musicFolder = context.getString(R.string.storage_export_folder_music)
        songs.filter { it.id !in placed }.sortedBy { it.song.title.lowercase() }
            .forEach { out += Entry(listOf(musicFolder), it, null) }
        return out
    }

    // a folder per album under Albums with the album's cover, songs from no album go in Music
    private fun byAlbum(songs: List<Song>): List<Entry> {
        val albumsFolder = context.getString(R.string.storage_export_folder_albums)
        val musicFolder = context.getString(R.string.storage_export_folder_music)
        val (withAlbum, loose) = songs.partition { albumTitle(it) != null }
        val out = ArrayList<Entry>()
        val takenNames = HashSet<String>()
        withAlbum.groupBy { song ->
            song.album?.id?.takeIf { it.isNotBlank() }?.let { "id:$it" }
                ?: "title:${albumTitle(song)}\u0000artist:${song.artists.firstOrNull()?.id.orEmpty()}\u0000${song.artists.firstOrNull()?.name.orEmpty()}"
        }.entries
            .sortedWith(compareBy({ albumTitle(it.value.first())!!.lowercase() }, { it.key }))
            .forEach { (_, albumSongs) ->
                val first = albumSongs.first()
                val name = uniqueName(takenNames, DocumentTree.safeName(albumTitle(first)!!, first.id))
                val cover = first.album?.thumbnailUrl ?: first.song.thumbnailUrl
                albumSongs.forEach { out += Entry(listOf(albumsFolder, name), it, cover) }
            }
        loose.sortedBy { it.song.title.lowercase() }.forEach { out += Entry(listOf(musicFolder), it, null) }
        return out
    }

    private fun albumTitle(song: Song): String? = (song.album?.title ?: song.song.albumName)?.takeIf { it.isNotBlank() }

    // "artist - title", the way most music players and file browsers expect a loose song
    private fun baseName(song: Song): String {
        val artist = song.artists.joinToString(", ") { it.name }
        val raw = if (artist.isBlank()) song.song.title else "$artist - ${song.song.title}"
        return DocumentTree.safeName(raw, song.id)
    }

    private fun uniqueName(taken: MutableSet<String>, name: String): String {
        var candidate = name
        var n = 2
        while (!taken.add(candidate.lowercase())) candidate = "$name ($n)".also { n++ }
        return candidate
    }

    // the song's own audio, only youtube's webm opus moves into an .opus file since players skip .webm; opus and flac carry the song's tags
    private fun writeAudio(
        documents: DocumentTree,
        folder: String,
        base: String,
        audio: CachedAudio,
        tags: ExportTags,
        keepExisting: Boolean = false,
    ) {
        fun write(name: String, block: (OutputStream) -> Unit) {
            if (keepExisting) documents.writeNew(folder, name, block) else documents.write(folder, name, block)
        }
        if (audio.extension == "webm" && Build.VERSION.SDK_INT >= 29) {
            val temp = File.createTempFile("export", ".opus", context.cacheDir)
            try {
                if (OggOpusRemux.remux(audio.spans, temp)) {
                    write("$base.opus") { out -> temp.inputStream().buffered(256 * 1024).use { ExportTagWriter.copyOpus(it, out, tags) } }
                    return
                }
            } finally {
                temp.delete()
            }
        }
        // lossless sources often send flac inside an mp4, which goes out as a real .flac instead of an .m4a
        if (audio.extension == "m4a") {
            Mp4FlacRemux.flacHeader(audio.spans)?.let { header ->
                val tagged = ExportTagWriter.retagFlacHeader(header, tags) ?: header
                write("$base.flac") { out -> Mp4FlacRemux.write(audio.spans, tagged, out) }
                return
            }
        }
        write("$base.${audio.extension}") { out ->
            when (audio.extension) {
                "opus" -> audio.open().use { ExportTagWriter.copyOpus(it, out, tags) }
                "flac" -> audio.open().use { ExportTagWriter.copyFlac(it, out, tags) }
                else -> audio.copyTo(out)
            }
        }
    }

    // a downloaded song's bytes, straight from the pieces in the download cache, and what kind of file they make
    private class CachedAudio(val spans: List<File>, val extension: String) {
        fun copyTo(out: OutputStream) = spans.forEach { span -> span.inputStream().use { it.copyTo(out, 256 * 1024) } }

        fun open() = object : InputStream() {
            private val remaining = spans.iterator()
            private var current: InputStream? = null
            private var closed = false

            override fun read(): Int = readFromSpans { it.read() }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                require(offset >= 0 && length >= 0 && offset <= buffer.size - length)
                if (length == 0) return 0
                return readFromSpans { it.read(buffer, offset, length) }
            }

            private inline fun readFromSpans(read: (InputStream) -> Int): Int {
                if (closed) throw IOException("Download stream is closed")
                while (true) {
                    val stream = current ?: if (remaining.hasNext()) {
                        remaining.next().inputStream().also { current = it }
                    } else return -1
                    val count = read(stream)
                    if (count >= 0) return count
                    current = null
                    stream.close()
                }
            }

            override fun close() {
                closed = true
                val stream = current
                current = null
                stream?.close()
            }
        }.buffered(256 * 1024)
    }

    // what goes into the file's own tags; ttml lyrics go in as lrc so other players can read them too
    private fun tagsOf(song: Song, lyrics: String?, cover: ExportCover?) = ExportTags(
        title = song.song.title,
        artist = song.artists.joinToString(", ") { it.name }.ifBlank { null },
        album = albumTitle(song),
        // an album sorts under its lead artist, so a guest on one song doesn't split it when it comes back in
        albumArtist = albumTitle(song)?.let { song.artists.firstOrNull()?.name },
        year = song.song.year ?: song.album?.year,
        lyrics = lyrics?.let { LyricsFileReader.parse(it.toByteArray()) ?: it },
        cover = cover,
    )

    // null when the download isn't whole, so a broken song is skipped rather than written out short
    private fun audioOf(mediaId: String): CachedAudio? {
        val cache = downloadUtil.downloadCache
        val download = downloadUtil.downloads.value[mediaId]?.takeIf { it.state == Download.STATE_COMPLETED } ?: return null
        val key = download.request.customCacheKey ?: download.request.uri.toString()
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key)).takeIf { it > 0 }
            ?: download.contentLength.takeIf { it > 0 }
            ?: download.bytesDownloaded
        if (length <= 0) return null
        val spans = cache.getCachedSpans(key).filter { it.isCached }.sortedBy { it.position }
        var expected = 0L
        for (span in spans) {
            if (span.position != expected) return null
            expected += span.length
        }
        if (spans.isEmpty() || (length > 0 && expected != length)) return null
        val files = spans.map { span ->
            val file = span.file ?: return null
            if (file.length() != span.length) return null
            file
        }
        val extension = try {
            extensionOf(files)
        } catch (_: IOException) {
            // A cache file can disappear while scanning; skip this track, not the whole export.
            null
        } ?: return null
        return CachedAudio(files, extension)
    }

    // read off the file's first bytes rather than the saved format, since a module download can carry any container
    private fun extensionOf(files: List<File>): String? {
        val head = ByteArray(64)
        var read = 0
        for (file in files) {
            if (read == head.size) break
            file.inputStream().use { input ->
                while (read < head.size) {
                    val count = input.read(head, read, head.size - read)
                    if (count <= 0) break
                    read += count
                }
            }
        }
        return downloadAudioExtension(head, read)
    }

    // timed lyrics go out as .lrc next to the song, which most players pick up; apple-style ones as .ttml and plain ones as .txt
    private suspend fun lyricsOf(songId: String): Pair<String, String>? {
        val text = database.lyrics(songId).first()?.lyrics ?: return null
        if (text.isBlank() || text == LyricsEntity.LYRICS_NOT_FOUND) return null
        val trimmed = text.trimStart()
        val ext = when {
            trimmed.startsWith("<") -> "ttml"
            SyncedLine.containsMatchIn(text) -> "lrc"
            else -> "txt"
        }
        return text to ext
    }

    // an album's songs share one cover, so the last one loaded is kept instead of compressed again for every song
    private inner class CoverMemo {
        private var url: String? = null
        private var cover: ExportCover? = null

        suspend fun get(url: String): ExportCover? {
            if (url != this.url) {
                this.url = url
                cover = load(url)
            }
            return cover
        }

        private suspend fun load(url: String): ExportCover? {
            val request = ImageRequest.Builder(context)
                .data(url.resize(CoverPx, CoverPx))
                .allowHardware(false)
                .build()
            val bitmap = runCatching { context.imageLoader.execute(request).image?.toBitmap() }.getOrNull() ?: return null
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) return null
            return ExportCover(out.toByteArray(), bitmap.width, bitmap.height)
        }
    }
}
