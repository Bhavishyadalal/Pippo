// LocalAudioImport.kt
//
// Turning one audio file into a song in the library: tags, artwork, artist, album, lyrics and format row.
// Used by the local import (files picked or found on the phone, see LocalImportService) and by
// audio files shared into Mochy from other apps.

package com.bhavishyadalal.pippo.importer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MetadataRetriever
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.AlbumArtistMap
import com.mochyy.mochymusic.db.entities.AlbumEntity
import com.mochyy.mochymusic.db.entities.ArtistEntity
import com.mochyy.mochymusic.db.entities.FormatEntity
import com.mochyy.mochymusic.db.entities.SongAlbumMap
import com.mochyy.mochymusic.db.entities.SongArtistMap
import com.mochyy.mochymusic.db.entities.SongEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val AlacProbeTimeoutSeconds = 5L

/** Adds an audio file with a URI that remains readable after import. */
suspend fun importLocalAudio(
    context: Context,
    database: MusicDatabase,
    uri: Uri,
    lyricsFile: Uri? = null,
    coverFile: Uri? = null,
): String {
    val metadata = withContext(Dispatchers.IO) {
        extractAudioMetadata(context, uri)
    }

    // the file's own lyrics or the lyrics file beside it, saved with the song so they work offline from the first play
    val embeddedLyrics = withContext(Dispatchers.IO) {
        LocalSidecars.betterLyrics(
            embedded = com.bhavishyadalal.pippo.lyrics.readEmbeddedLyrics(context, uri),
            beside = lyricsFile?.let { LocalSidecars.readLyrics(context, it) },
        )
    }

    val isAlac = withContext(Dispatchers.IO) { isMp4(metadata.mimeType) && holdsAlac(context, uri) }

    val songId = "LOCAL_${UUID.randomUUID()}"
    // the picture inside the file, else the one beside it
    val thumbnailUrl = withContext(Dispatchers.IO) {
        (metadata.embeddedArtwork ?: coverFile?.let { LocalSidecars.readCover(context, it) })
            ?.let { LocalArtwork.save(context, songId, it) }
    }
    val albumTitle = metadata.album?.trim()?.takeIf { it.isNotEmpty() }
    val albumArtist = metadata.albumArtist?.trim()?.takeIf { it.isNotEmpty() } ?: metadata.artist

    database.withTransaction {
        insert(
            SongEntity(
                id = songId,
                title = metadata.title,
                duration = metadata.durationSeconds,
                thumbnailUrl = thumbnailUrl,
                albumName = metadata.album,
                isLocal = true,
                inLibrary = LocalDateTime.now(),
                localUri = uri.toString(),
            ),
        )

        val artistName = metadata.artist
        val artistId = artistByName(artistName)?.id
            ?: ArtistEntity.generateArtistId()
        insert(
            ArtistEntity(
                id = artistId,
                name = artistName,
                isLocal = true,
            ),
        )
        insert(
            SongArtistMap(
                songId = songId,
                artistId = artistId,
                position = 0,
            ),
        )

        if (albumTitle != null) {
            linkLocalAlbum(songId, albumTitle, albumArtist, metadata.year, metadata.discNumber, metadata.trackNumber, thumbnailUrl)
        }

        embeddedLyrics?.let { lyrics ->
            upsert(
                com.mochyy.mochymusic.db.entities.LyricsEntity(
                    id = songId,
                    lyrics = lyrics,
                    provider = com.bhavishyadalal.pippo.lyrics.EmbeddedLyrics.Provider,
                ),
            )
        }

        val mimeType = metadata.mimeType ?: "audio/mpeg"
        val codecs = when {
            mimeType.contains("flac") -> "flac"
            isAlac -> "alac"
            mimeType.contains("opus") || mimeType.contains("ogg") -> "opus"
            isMp4(mimeType) || mimeType.contains("aac") -> "mp4a.40.2"
            mimeType.contains("wav") -> "pcm"
            else -> "mp3"
        }
        upsert(
            FormatEntity(
                id = songId,
                itag = -1,
                mimeType = mimeType,
                codecs = codecs,
                bitrate = metadata.bitrate ?: 0,
                sampleRate = metadata.sampleRate,
                contentLength = 0L,
                loudnessDb = null,
                perceptualLoudnessDb = null,
                playbackUrl = null,
            ),
        )
    }
    return songId
}

/** gives files imported before local albums existed their album, reading the tags again while the file still opens */
suspend fun groupLocalAlbums(context: Context, database: MusicDatabase) {
    database.localSongsWithoutAlbum().forEach { song ->
        val tags = song.song.localUri?.let { uri ->
            withContext(Dispatchers.IO) { extractAudioMetadata(context, Uri.parse(uri)) }
        }
        val title = (tags?.album ?: song.song.albumName)?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
        val albumArtist = tags?.albumArtist?.trim()?.takeIf { it.isNotEmpty() }
            ?: song.artists.firstOrNull()?.name
            ?: tags?.artist
            ?: return@forEach
        database.transaction {
            linkLocalAlbum(song.id, title, albumArtist, tags?.year, tags?.discNumber, tags?.trackNumber, song.song.thumbnailUrl)
        }
    }
}

// puts a local song on its album, making the album when its first file comes in, the way local players group by album and album artist
private fun MusicDatabase.linkLocalAlbum(
    songId: String,
    title: String,
    albumArtist: String,
    year: Int?,
    disc: Int?,
    track: Int?,
    thumbnailUrl: String?,
) {
    val albumId = localAlbumId(title, albumArtist)
    insert(AlbumEntity(id = albumId, title = title, year = year, thumbnailUrl = thumbnailUrl, songCount = 0, duration = 0, isLocal = true))
    val artistId = artistByName(albumArtist)?.id
        ?: ArtistEntity.generateArtistId().also { insert(ArtistEntity(id = it, name = albumArtist, isLocal = true)) }
    insert(AlbumArtistMap(albumId = albumId, artistId = artistId, order = 0))
    setSongAlbum(songId, albumId)
    insert(SongAlbumMap(songId = songId, albumId = albumId, index = trackOrder(disc, track)))
    refreshLocalAlbum(albumId, thumbnailUrl, year)
}

// the same title by the same album artist is one album, whatever the letter case
private fun localAlbumId(title: String, albumArtist: String): String =
    "LOCAL_ALBUM_" + UUID.nameUUIDFromBytes("${title.lowercase()}\n${albumArtist.lowercase()}".toByteArray())

// disc first, then track, so a two-disc album plays in order; a file with no number goes last on its disc
private fun trackOrder(disc: Int?, track: Int?): Int = (disc ?: 1) * 1000 + (track ?: 999)

/** Reuses a durable file link or copies the audio when the share grants only temporary access. */
suspend fun importSharedAudio(
    context: Context,
    database: MusicDatabase,
    shared: Uri,
) {
    val original = withContext(Dispatchers.IO) { durableSharedAudioUri(context, shared) }
    if (original != null) {
        importLocalAudio(context, database, original)
        return
    }

    val directory = File(context.filesDir, "shared_audio/${UUID.randomUUID()}")
    var copiedUri: Uri? = null
    try {
        val copy = withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val name = runCatching {
                resolver.query(shared, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()?.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                ?.takeUnless { it.isBlank() || it == "." || it == ".." } ?: "audio"
            if (!directory.mkdirs()) throw IOException("Could not create the imported audio directory")
            File(directory, name).also { file ->
                val input = resolver.openInputStream(shared) ?: throw IOException("Could not open the shared audio file")
                input.use { source ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        val budget = (directory.usableSpace - 32L * 1024 * 1024).coerceAtLeast(0L)
                        var copied = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            if (count.toLong() > budget - copied) throw IOException("Not enough storage to import audio")
                            output.write(buffer, 0, count)
                            copied += count
                        }
                        if (copied == 0L) throw IOException("The shared audio file is empty")
                        currentCoroutineContext().ensureActive()
                    }
                }
            }
        }
        val uri = Uri.fromFile(copy)
        copiedUri = uri
        importLocalAudio(context, database, uri)
    } catch (e: Exception) {
        // Cancellation can arrive after Room commits. Keep the file if the library now owns it.
        withContext(NonCancellable + Dispatchers.IO) {
            val uri = copiedUri
            if (uri == null || runCatching { uri.toString() !in database.localUris() }.getOrDefault(false)) {
                directory.deleteRecursively()
            }
        }
        throw e
    }
}

private fun durableSharedAudioUri(context: Context, shared: Uri): Uri? {
    if (shared.scheme != "content") return null
    val resolver = context.contentResolver
    fun canOpen(uri: Uri) = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { true } == true
    }.getOrDefault(false)

    val grantKept = runCatching {
        resolver.takePersistableUriPermission(shared, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }.isSuccess
    if (grantKept && canOpen(shared)) return shared

    if (!DeviceMusicScanner.hasAccess(context)) return null
    val mediaUri = when {
        shared.authority == MediaStore.AUTHORITY -> shared
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
            runCatching { MediaStore.getMediaUri(context, shared) }.getOrNull()
        else -> null
    }
    return mediaUri?.takeIf(::canOpen)
}

private fun isMp4(mimeType: String?) = mimeType != null && (mimeType.contains("mp4") || mimeType.contains("m4a"))

// an m4a holds aac or alac and its tags don't say which, so media3 reads the file's own track list
@OptIn(UnstableApi::class)
private fun holdsAlac(context: Context, uri: Uri): Boolean = runCatching {
    val tracks = MetadataRetriever.retrieveMetadata(context, MediaItem.fromUri(uri)).get(AlacProbeTimeoutSeconds, TimeUnit.SECONDS)
    (0 until tracks.length).any { tracks[it].getFormat(0).sampleMimeType == MimeTypes.AUDIO_ALAC }
}.getOrDefault(false)
