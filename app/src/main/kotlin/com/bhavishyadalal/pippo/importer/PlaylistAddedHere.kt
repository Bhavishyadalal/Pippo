// PlaylistAddedHere.kt

package com.bhavishyadalal.pippo.importer

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray

// for playlists that mirror youtube: the songs added in mochy (newest first) and what youtube had last time, so a sync keeps one and follows the other
object PlaylistAddedHere {
    private const val Prefs = "playlist_added_here"
    private const val MaxRemembered = 300

    @Synchronized
    fun add(context: Context, playlistId: String, songIds: List<String>) {
        val before = added(context, playlistId)
        val now = (songIds + before).take(MaxRemembered)
        context.getSharedPreferences(Prefs, Context.MODE_PRIVATE).edit { putString(addedKey(playlistId), JSONArray(now).toString()) }
    }

    @Synchronized
    fun acknowledge(context: Context, playlistId: String, songId: String) {
        val remaining = added(context, playlistId).toMutableList()
        if (remaining.remove(songId)) {
            context.getSharedPreferences(Prefs, Context.MODE_PRIVATE).edit {
                putString(addedKey(playlistId), JSONArray(remaining).toString())
            }
        }
    }

    // newest first
    fun added(context: Context, playlistId: String): List<String> {
        val text = context.getSharedPreferences(Prefs, Context.MODE_PRIVATE).getString(addedKey(playlistId), null) ?: return emptyList()
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }

    // what youtube's copy held at the last sync; null before the first one
    fun remoteSeen(context: Context, playlistId: String): Set<String>? =
        context.getSharedPreferences(Prefs, Context.MODE_PRIVATE).getStringSet(seenKey(playlistId), null)

    // Record the remote snapshot independently from foreground additions.
    @Synchronized
    fun rememberRemote(context: Context, playlistId: String, remoteIds: List<String>) {
        context.getSharedPreferences(Prefs, Context.MODE_PRIVATE).edit {
            putStringSet(seenKey(playlistId), remoteIds.toSet())
        }
    }

    private fun addedKey(playlistId: String) = "$playlistId:added"
    private fun seenKey(playlistId: String) = "$playlistId:seen"
}
