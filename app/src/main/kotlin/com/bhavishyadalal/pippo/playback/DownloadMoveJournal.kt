package com.bhavishyadalal.pippo.playback

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/** Records owned paths before renaming either the old destination or the verified copy. */
internal class DownloadMoveJournal(private val context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "download_move_v1.json"))

    fun write(source: File, target: File, staging: File, displaced: File?) {
        val value = JSONObject()
            .put("source", source.path).put("target", target.path).put("staging", staging.path)
            .put("displaced", displaced?.path.orEmpty())
        val stream = file.startWrite()
        try {
            stream.write(value.toString().encodeToByteArray())
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun clear() = file.delete()

    fun recover(): Boolean {
        return try {
            val contents = try {
                file.readFully()
            } catch (_: FileNotFoundException) {
                return true
            }
            recover(JSONObject(contents.decodeToString()))
        } catch (_: Exception) {
            Log.w("PippoStorage", "Download move needs recovery")
            false
        }
    }

    private fun recover(value: JSONObject): Boolean {
        val source = File(value.getString("source"))
        val target = File(value.getString("target"))
        val staging = File(value.getString("staging"))
        val displaced = value.getString("displaced").takeIf(String::isNotEmpty)?.let(::File)
        val parent = target.parentFile ?: return false
        if (source.name != "download" || target.name != "download" || target == source ||
            staging.parentFile != parent || !staging.name.startsWith("download-moving-") ||
            listOf(source, target, staging).any { it.canonicalFile != it }
        ) return false
        if (displaced != null && (displaced.canonicalFile != displaced || displaced.name != target.name ||
                displaced.parentFile?.parentFile != parent ||
                displaced.parentFile?.name?.startsWith("download-backup-") != true)
        ) return false
        val selected = StoragePlaces.configuredDirectory(context, StoredKind.Downloads).canonicalFile
        if (selected == target) {
            if (!target.isDirectory || !target.canRead()) return false
        } else {
            if (selected != source || !source.isDirectory || !source.canRead() || !parent.canWrite()) return false
            if (displaced?.isDirectory == true) {
                // Return the previous destination without deleting either complete copy.
                if (target.exists() && (staging.exists() || !target.renameTo(staging))) return false
                if (!displaced.renameTo(target)) return false
                displaced.parentFile?.delete()
            }
            // A journal-owned staging copy is redundant only while the original source
            // is still selected and accessible. Never delete an ambiguous installed target.
            if (staging.exists() && !staging.deleteRecursively()) return false
        }
        clear()
        return true
    }
}
