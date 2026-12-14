// CsvImport.kt

package com.mochyy.mochymusic.importer

import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.InputStream
import java.io.Reader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val MAX_CSV_BYTES = 40L * 1024 * 1024

// The byte limit alone permits millions of tiny records or millions of cells in a single row.
private const val MAX_IMPORT_ROWS = 100_000
private const val MAX_COLUMNS = 1024
private const val MAX_RECORD_CHARS = 1024 * 1024
private const val MAX_DURATION_MS = Int.MAX_VALUE * 1000L

internal class CsvTooLarge : java.io.IOException("Playlist file exceeds the import limits")

/** The caller owns the stream. Enforce the actual byte count even if SIZE is absent or stale. */
internal suspend fun readImportCsv(
    input: InputStream,
    fallbackPlaylistName: String = "Imported playlist",
): ParsedImport {
    val context = currentCoroutineContext()
    val bounded = object : FilterInputStream(input) {
        private var remaining = MAX_CSV_BYTES
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            context.ensureActive()
            val count = super.read(buffer, offset, minOf(length.toLong(), remaining + 1).toInt())
            if (count > remaining) throw CsvTooLarge()
            if (count > 0) remaining -= count
            return count
        }
        override fun read(): Int {
            context.ensureActive()
            val byte = super.read()
            if (byte != -1) {
                if (remaining == 0L) throw CsvTooLarge()
                remaining--
            }
            return byte
        }
    }
    val result = parseImportCsv(bounded.reader(Charsets.UTF_8), fallbackPlaylistName)
    context.ensureActive()
    return result
}

/** reads playlist csvs from tunemymusic, exportify and mochy's own export, columns are found by header name so order doesn't matter */
fun parseImportCsv(text: String, fallbackPlaylistName: String = "Imported playlist"): ParsedImport =
    parseImportCsv(text.reader(), fallbackPlaylistName)

private fun parseImportCsv(reader: Reader, fallbackPlaylistName: String): ParsedImport {
    val rows = parseCsvRows(reader.buffered()).filter { row -> row.any { it.isNotBlank() } }.iterator()
    if (!rows.hasNext()) return ParsedImport(emptyList(), emptyMap())

    val header = rows.next().map { normalizeHeader(it) }
    fun column(vararg names: String): Int = names.firstNotNullOfOrNull { name ->
        header.indexOf(normalizeHeader(name)).takeIf { it >= 0 }
    } ?: -1

    val titleIdx = column("Track name", "Track", "Title", "Song", "Song name", "Name")
    val artistIdx = column("Artist name", "Artist name(s)", "Artist", "Artists", "Artist names")
    val albumIdx = column("Album", "Album name", "Album title")
    val playlistIdx = column("Playlist name", "Playlist")
    val typeIdx = column("Type")
    val durationMsIdx = column("Duration (ms)", "Duration ms", "Track duration (ms)")
    val durationIdx = column("Duration", "Length", "Time")
    val videoIdIdx = column("Video ID", "YouTube ID", "VideoId")
    val thumbnailIdx = column("Thumbnail", "Thumbnail URL")
    if (titleIdx < 0) return ParsedImport(emptyList(), emptyMap())

    val liked = mutableListOf<ImportedTrack>()
    val playlists = linkedMapOf<String, MutableList<ImportedTrack>>()

    var rowCount = 0
    for (row in rows) {
        if (++rowCount > MAX_IMPORT_ROWS) throw CsvTooLarge()
        fun cell(idx: Int): String? = idx.takeIf { it >= 0 }?.let { row.getOrNull(it)?.trim() }?.takeIf { it.isNotEmpty() }

        val type = cell(typeIdx)?.lowercase()
        val isLiked = type == "favorite" || type == "favorites" || type == "liked" || type == "liked songs"
        // tunemymusic also lists albums/artists the user follows; only songs are importable
        if (type != null && !isLiked && type != "playlist" && type != "track" && type != "song") continue

        val playlistName = cell(playlistIdx) ?: fallbackPlaylistName
        val title = cell(titleIdx)
        if (title == null) {
            // a playlist row with no track keeps an empty playlist from a mochy export
            if (!isLiked && playlistIdx >= 0 && cell(playlistIdx) != null) playlists.getOrPut(playlistName) { mutableListOf() }
            continue
        }
        val videoId = cell(videoIdIdx)?.takeIf { YOUTUBE_ID_REGEX.matches(it) }
        val artist = cell(artistIdx).orEmpty()
        // without an artist, search is a guess — only keep those rows when the exact id is known
        if (artist.isEmpty() && videoId == null) continue

        val track = ImportedTrack(
            title = title,
            artist = artist,
            album = cell(albumIdx),
            durationMs = cell(durationMsIdx)?.toLongOrNull()?.takeIf { it in 1..MAX_DURATION_MS }
                ?: cell(durationIdx)?.let(::parseDurationMs),
            videoId = videoId,
            thumbnailUrl = cell(thumbnailIdx)?.takeIf { it.startsWith("https://") },
        )
        if (isLiked) liked.add(track) else playlists.getOrPut(playlistName) { mutableListOf() }.add(track)
    }

    return ParsedImport(liked, playlists)
}

/** kept for the setup wizard, which only ever offered tunemymusic files */
fun parseTuneMyMusicCsv(text: String): ParsedImport = parseImportCsv(text)

/** one row of a mochy export; playlistName is null for liked songs */
data class CsvExportRow(
    val playlistName: String?,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val videoId: String?,
    val thumbnailUrl: String?,
)

fun writeMochyCsv(rows: List<CsvExportRow>): String = buildString {
    appendCsvLine(listOf("Type", "Playlist name", "Track name", "Artist name", "Album", "Duration (ms)", "Video ID", "Thumbnail"))
    for (row in rows) {
        appendCsvLine(
            listOf(
                if (row.playlistName == null) "Favorite" else "Playlist",
                row.playlistName.orEmpty(),
                row.title.orEmpty(),
                row.artist.orEmpty(),
                row.album.orEmpty(),
                row.durationMs?.takeIf { it > 0 }?.toString().orEmpty(),
                row.videoId.orEmpty(),
                row.thumbnailUrl.orEmpty(),
            )
        )
    }
}

private val YOUTUBE_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")

private fun normalizeHeader(name: String): String =
    name.removePrefix("﻿").trim().lowercase().replace(Regex("[\\s_]+"), " ")

/** "3:25", "1:02:03" or plain seconds */
private fun parseDurationMs(text: String): Long? {
    val parts = text.split(':', limit = 4)
    if (parts.size > 3) return null
    var seconds = 0L
    for ((index, part) in parts.withIndex()) {
        val value = part.trim().toLongOrNull() ?: return null
        if (value !in 0..Int.MAX_VALUE.toLong() || (index > 0 && value >= 60)) return null
        seconds = seconds * 60 + value
        if (seconds > Int.MAX_VALUE) return null
    }
    return (seconds * 1000).takeIf { it > 0 }
}

private fun StringBuilder.appendCsvLine(fields: List<String>) {
    fields.forEachIndexed { index, field ->
        if (index > 0) append(',')
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            append('"').append(field.replace("\"", "\"\"")).append('"')
        } else {
            append(field)
        }
    }
    append("\r\n")
}

// Inspect one bounded header without retaining the entire input. Ignore quoted separators.
private fun delimiter(reader: BufferedReader): Char {
    val headerLimit = 64 * 1024
    reader.mark(headerLimit + 1)
    var quoted = false
    var commas = 0
    var semicolons = 0
    var started = false
    for (i in 0 until headerLimit) {
        val c = reader.read()
        if (c == -1) break
        when (val char = c.toChar()) {
            '"' -> quoted = !quoted
            ';' -> if (!quoted) semicolons++
            ',' -> if (!quoted) commas++
            '\r', '\n' -> if (!quoted && (started || commas + semicolons > 0)) break
            else -> if (!char.isWhitespace() && char != '\uFEFF') started = true
        }
    }
    reader.reset()
    return if (semicolons > commas) ';' else ','
}

private fun parseCsvRows(reader: BufferedReader): Sequence<List<String>> = sequence {
    val delimiter = delimiter(reader)
    val field = StringBuilder()
    var row = mutableListOf<String>()
    var inQuotes = false
    var length = 0
    var next = reader.read()
    if (next == 0xFEFF) next = reader.read()

    fun endField() {
        if (row.size >= MAX_COLUMNS) throw CsvTooLarge()
        row.add(field.toString())
        field.clear()
    }

    while (next != -1) {
        if (++length > MAX_RECORD_CHARS) throw CsvTooLarge()
        val c = next.toChar()
        next = reader.read()
        when {
            c == '"' && inQuotes && next == '"'.code -> {
                field.append('"')
                next = reader.read()
                if (++length > MAX_RECORD_CHARS) throw CsvTooLarge()
            }
            c == '"' -> inQuotes = !inQuotes
            inQuotes -> field.append(c)
            c == delimiter -> endField()
            c == '\r' || c == '\n' -> {
                if (c == '\r' && next == '\n'.code) next = reader.read()
                endField()
                yield(row)
                row = mutableListOf()
                length = 0
            }
            else -> field.append(c)
        }
    }
    require(!inQuotes) { "Unterminated quoted CSV field" }
    if (field.isNotEmpty() || row.isNotEmpty()) {
        endField()
        yield(row)
    }
}
