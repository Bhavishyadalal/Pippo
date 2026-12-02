// TransferImport.kt

package com.bhavishyadalal.pippo.importer.transfer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import com.bhavishyadalal.pippo.db.AllMigrations
import com.bhavishyadalal.pippo.db.MusicDatabaseVersion
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** reads a transfer zip, checks it, unpacks it next to the app's data and converts it for this app; TransferRestore swaps it in on the next start */
@Singleton
class TransferImporter @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    /** what's inside a zip, from its first entry only, failing with a message ready to show */
    suspend fun peek(source: Uri): Result<TransferManifest> = withContext(Dispatchers.IO) {
        runCatching { readManifest(source) }.friendly()
    }

    /** unpacks and converts source, onProgress goes from 0 to 1; once it succeeds the app restarts to finish */
    suspend fun stage(source: Uri, onProgress: (Float) -> Unit): Result<TransferManifest> = withContext(Dispatchers.IO) {
        if (!TransferRestore.importLock.tryLock()) return@withContext Result.failure(TransferException("An import is already running."))
        try {
            runCatching { unpackAndConvert(source, onProgress) }.friendly()
        } finally {
            TransferRestore.importLock.unlock()
        }
    }

    private suspend fun unpackAndConvert(source: Uri, onProgress: (Float) -> Unit): TransferManifest {
        val manifest = readManifest(source)
        // the zip's contents land next to the data, so they need about as much room as the zip itself
        val free = context.dataDir.usableSpace
        check(manifest.bytes in 0..(free - SpareBytes).coerceAtLeast(0)) { "Not enough free space or invalid backup size" }
        val needed = manifest.bytes + SpareBytes
        if (context.dataDir.usableSpace < needed) {
            throw TransferException("Not enough free space. Pippo needs about ${needed / 1_000_000} MB free to import this.")
        }

        val destination = TransferRestore.stagingDir(context)
        TransferRestore.checkCanStage(destination)
        val staging = File(context.dataDir, "transfer-import-" + java.util.UUID.randomUUID())
        check(staging.mkdirs())
        try {
            unpack(source, staging, total = manifest.bytes, onProgress)

            val library = File(staging, TransferArchive.LibraryEntry)
            if (!library.exists()) throw TransferException("That export has no library inside. Export again from your old app.")

            val moveToHere = pathMover(manifest)
            val missingLocal = convertLibrary(library, File(staging, TransferArchive.LocalSongsEntry), moveToHere)
            validateStagedLibrary(context, library)
            File(staging, TransferArchive.MediaEntry).takeIf(File::exists)?.let { media ->
                SQLiteDatabase.openDatabase(media.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                        if (!cursor.moveToFirst() || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                            throw TransferException("The downloads index in this export is damaged.")
                        }
                    }
                }
            }
            rewriteSettings(File(staging, TransferArchive.SettingsEntry), moveToHere)
            File(staging, TransferArchive.PrefsPrefix).listFiles().orEmpty().forEach { prefs ->
                if (prefs.name.removeSuffix(".json") in TransferArchive.PrefsToCarry) rewriteSettings(prefs, moveToHere) else prefs.delete()
            }

            // written last: without it the next start throws the half-made folder away instead of using it
            File(staging, TransferRestore.ReadyMarker).writeText(
                JSONObject()
                    .put("songs", manifest.songs)
                    .put("playlists", manifest.playlists)
                    .put("missingLocal", missingLocal)
                    .toString()
            )
            currentCoroutineContext().ensureActive()
            TransferRestore.installStaging(staging, destination)
            onProgress(1f)
            return manifest
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun readManifest(source: Uri): TransferManifest {
        val stream = context.contentResolver.openInputStream(source)
            ?: throw TransferException("Couldn't open that file. Try picking it again.")
        val json = ZipInputStream(stream.buffered()).use { zip ->
            val first = zip.nextEntry
            if (first?.name != TransferArchive.ManifestEntry) throw NotAnExport()
            JSONObject(readBoundedManifest(zip).toString(Charsets.UTF_8))
        }
        val manifest = TransferManifest.fromJson(json) ?: throw NotAnExport()
        if (manifest.formatVersion > TransferArchive.FormatVersion || manifest.databaseVersion > MusicDatabaseVersion) {
            throw TransferException("This export comes from a newer Pippo. Update Pippo first, then import it again.")
        }
        // without a path room would fall back to an empty library, so refuse before touching anything
        if (!hasMigrationPath(manifest.databaseVersion, MusicDatabaseVersion)) {
            throw TransferException("This export is too old for Pippo to read. Update your old app, export again and import that.")
        }
        return manifest
    }

    // copies the known entries into staging, everything else in the zip is ignored
    private suspend fun unpack(source: Uri, staging: File, total: Long, onProgress: (Float) -> Unit) {
        val stream = context.contentResolver.openInputStream(source)
            ?: throw TransferException("Couldn't open that file. Try picking it again.")
        val root = staging.canonicalPath + File.separator
        var copied = 0L
        val budget = ImportByteBudget(context.dataDir.usableSpace, total)
        val seen = HashSet<String>()
        val buffer = ByteArray(128 * 1024)
        ZipInputStream(stream.buffered(256 * 1024)).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val target = File(staging, entry.name)
                val wanted = !entry.isDirectory && isWanted(entry.name) && target.canonicalPath.startsWith(root)
                if (wanted) {
                    check(seen.add(target.canonicalPath)) { "Duplicate backup entry" }
                    check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                }
                // Count ignored entries too: advancing ZipInputStream otherwise inflates them
                // without enforcing cancellation or a decompressed byte budget.
                val out = if (wanted) target.outputStream().buffered(256 * 1024) else null
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = zip.read(buffer)
                        if (read < 0) break
                        budget.consume(read)
                        if (out != null) {
                            out.write(buffer, 0, read)
                            copied += read
                            if (total > 0) onProgress((copied.toDouble() / total).toFloat().coerceIn(0f, 0.97f))
                        }
                    }
                } finally {
                    out?.close()
                }
                if (wanted && entry.time > 0) target.setLastModified(entry.time)
            }
        }
    }

    private fun isWanted(name: String): Boolean = when {
        name == TransferArchive.LibraryEntry || name == TransferArchive.MediaEntry -> true
        name == TransferArchive.SettingsEntry || name == TransferArchive.LocalSongsEntry -> true
        name.startsWith(TransferArchive.PrefsPrefix) -> name.endsWith(".json")
        name.startsWith(TransferArchive.FilesPrefix) -> TransferArchive.carriesFile(name.removePrefix(TransferArchive.FilesPrefix).substringBefore('/'))
        else -> false
    }

    // points saved file paths (covers, shared songs, the profile photo) from the old app's folder at this one
    private fun pathMover(manifest: TransferManifest): PathMover {
        val here = context.dataDir.path.trimEnd('/') + "/"
        val from = buildSet {
            if (manifest.dataDir.isNotBlank()) add(manifest.dataDir.trimEnd('/') + "/")
            if (manifest.appId.isNotBlank()) {
                add("/data/data/${manifest.appId}/")
                add("/data/user/0/${manifest.appId}/")
            }
        }.filter { it != here }
        return PathMover(from, here)
    }

    // fixes paths, relinks local songs to the files on this phone and leaves one plain file; returns how many local songs weren't found
    private fun convertLibrary(library: File, localSongs: File, mover: PathMover): Int {
        var missing = 0
        SQLiteDatabase.openDatabase(library.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.beginTransaction()
            try {
                if (mover.from.isNotEmpty()) rewritePaths(db, mover)
                if (localSongs.exists()) missing = relinkLocalSongs(db, JSONArray(localSongs.readText()))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            foldIntoOneFile(db)
            db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                if (!cursor.moveToFirst() || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                    throw TransferException("The library in that export is damaged. Export again from your old app.")
                }
            }
        }
        listOf("-wal", "-shm", "-journal").forEach { File(library.path + it).delete() }
        return missing
    }

    // every text column of every table, so paths get fixed wherever a feature kept one
    private fun rewritePaths(db: SQLiteDatabase, mover: PathMover) {
        val tables = db.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('android_metadata', 'room_master_table')",
            null,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        for (table in tables) {
            val columns = db.rawQuery("PRAGMA table_info(`$table`)", null).use { cursor ->
                val nameAt = cursor.getColumnIndexOrThrow("name")
                val typeAt = cursor.getColumnIndexOrThrow("type")
                buildList {
                    while (cursor.moveToNext()) {
                        val type = cursor.getString(typeAt).orEmpty().uppercase()
                        if (type.isEmpty() || "TEXT" in type || "CHAR" in type || "CLOB" in type) add(cursor.getString(nameAt))
                    }
                }
            }
            for (column in columns) for (old in mover.from) {
                db.execSQL(
                    "UPDATE OR IGNORE `$table` SET `$column` = REPLACE(`$column`, ?, ?) WHERE instr(`$column`, ?) > 0",
                    arrayOf(old, mover.to, old),
                )
            }
        }
    }

    // a picked file's access can't move to a new app, so its song points at the same file through the media store instead
    private fun relinkLocalSongs(db: SQLiteDatabase, songs: JSONArray): Int {
        var missing = 0
        for (i in 0 until songs.length()) {
            val song = songs.optJSONObject(i) ?: continue
            val id = song.optString("id")
            if (id.isBlank()) continue
            val uri = Uri.parse(song.optString("uri"))
            if (uri.scheme != "content") continue
            val name = song.optString("name")
            val size = song.optLong("size", -1L)
            // Older exports may lack enough metadata to establish the old MediaStore
            // ID's identity on this device. Do not silently bind it to an unrelated file.
            if (name.isBlank() || size <= 0L) {
                db.execSQL("UPDATE song SET localUri = ? WHERE id = ?", arrayOf(null, id))
                missing++
                continue
            }
            val previous = if (uri.authority == MediaStore.AUTHORITY) uri
                else Uri.parse(song.optString("mediaUri"))
            val found = previous.takeIf { matchesMediaFile(it, name, size) }?.toString()
                ?: findInMediaStore(name, size)
            if (found == null) missing++
            // An old MediaStore ID can point to a different song on this device.
            db.execSQL("UPDATE song SET localUri = ? WHERE id = ?", arrayOf(found, id))
        }
        return missing
    }

    private fun matchesMediaFile(uri: Uri, name: String, size: Long): Boolean {
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY || name.isBlank() || size <= 0) return false
        val columns = arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE)
        return runCatching {
            context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == name && cursor.getLong(1) == size
            } == true
        }.getOrDefault(false)
    }

    // looks the file up by name and size, null without audio permission or when it isn't on this phone
    private fun findInMediaStore(name: String, size: Long): String? {
        if (name.isBlank() || size <= 0L) return null
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val selection = "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.SIZE} = ?"
        val args = arrayOf(name, size.toString())
        return runCatching {
            context.contentResolver.query(collection, arrayOf(MediaStore.Audio.Media._ID), selection, args, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val id = cursor.getLong(0)
                if (cursor.moveToNext()) null else Uri.withAppendedPath(collection, id.toString()).toString()
            }
        }.getOrNull()
    }

    // drops any login that slipped in and moves saved paths, in settings.json and each prefs file alike
    private fun rewriteSettings(file: File, mover: PathMover) {
        if (!file.exists()) return
        val json = JSONObject(file.readText())
        TransferArchive.LoginKeys.forEach { json.remove(it) }
        file.writeText(TransferArchive.mapStrings(json, mover::move).toString())
    }

    private fun Result<TransferManifest>.friendly(): Result<TransferManifest> = recoverCatching { error ->
        throw when (error) {
            is CancellationException -> error
            is TransferException -> error
            is NotAnExport -> TransferException("That isn't a Pippo export. Pick the .zip you exported from your old app.")
            else -> TransferException("Couldn't import that file. Make sure there's free space and try again.", error)
        }
    }

    private class NotAnExport : Exception()

    private class PathMover(val from: List<String>, val to: String) {
        fun move(value: String): String = from.fold(value) { text, old -> text.replace(old, to) }
    }

    companion object {
        private const val SpareBytes = 64L * 1024 * 1024

        /** true when room can walk the old database up to this version without wiping it, picking migrations the way room does */
        fun hasMigrationPath(from: Int, to: Int): Boolean {
            if (from == to) return true
            if (from <= 0 || from > to) return false
            var at = from
            while (at < to) {
                at = AllMigrations.filter { it.startVersion == at && it.endVersion <= to }.maxOfOrNull { it.endVersion } ?: return false
            }
            return true
        }
    }
}
