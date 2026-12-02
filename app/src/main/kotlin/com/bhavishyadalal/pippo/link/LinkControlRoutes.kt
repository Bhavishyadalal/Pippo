// LinkControlRoutes.kt

package com.bhavishyadalal.pippo.link

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import com.bhavishyadalal.pippo.constants.PlayerStyleKey
import com.bhavishyadalal.pippo.extensions.metadata
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.bhavishyadalal.pippo.extensions.togglePlayPause
import com.bhavishyadalal.pippo.playback.PlayerConnection
import com.bhavishyadalal.pippo.playback.queues.ListQueue
import com.bhavishyadalal.pippo.utils.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// what a paired phone may ask of the device it controls: what's on, play this, line that up, skip, and the settings it may change here
internal class LinkControlRoutes(
    context: Context,
    private val onOpenPlayer: () -> Unit = {},
    private val onSync: () -> Unit = {},
) {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val settings = LinkSettings(context)

    // asked of the system, so worked out on the first call instead of while the app starts
    private val styles by lazy { LinkSettings.stylesOn(this.context) }

    // songs go straight to the service: a phone that is itself steering something mustn't pass them on again
    fun handle(request: LinkRequest, connection: PlayerConnection): LinkResponse {
        val body = if (request.method == "POST") runCatching { JSONObject(request.bodyText()) }.getOrNull() ?: JSONObject() else JSONObject()
        return when (request.path) {
            "/now" -> LinkResponse.json(now(connection).toString())
            "/play" -> {
                val songs = LinkSongs.listFromJson(body.optJSONArray("songs"))
                if (songs.isEmpty()) return LinkResponse.status(400)
                val start = body.optInt("index", 0)
                if (start !in songs.indices) return LinkResponse.status(400)
                onMain {
                    connection.service.playQueue(
                        ListQueue(
                            title = body.optString("title").ifBlank { null },
                            items = songs.map { it.toMediaItem() },
                            startIndex = start,
                            position = body.optLong("position").coerceAtLeast(0L),
                        ),
                    )
                    onOpenPlayer()
                }
                ok()
            }
            "/next" -> {
                val songs = LinkSongs.listFromJson(body.optJSONArray("songs"))
                onMain { connection.service.playNext(songs.map { it.toMediaItem() }) }
                ok()
            }
            "/queue" -> {
                val songs = LinkSongs.listFromJson(body.optJSONArray("songs"))
                onMain { connection.service.addToQueue(songs.map { it.toMediaItem() }) }
                ok()
            }
            "/jump" -> {
                val index = body.optInt("index", -1)
                var accepted = false
                onMainAndWait {
                    val player = connection.player
                    if (matchesQueueRow(connection, body, index)) {
                        connection.service.transport.cancel()
                        player.seekToDefaultPosition(index)
                        connection.play()
                        accepted = true
                    }
                }
                if (accepted) ok() else LinkResponse.status(409)
            }
            "/remove" -> {
                val index = body.optInt("index", -1)
                var accepted = false
                onMainAndWait {
                    val player = connection.player
                    if (index != player.currentMediaItemIndex && matchesQueueRow(connection, body, index)) {
                        player.removeMediaItem(index)
                        accepted = true
                    }
                }
                if (accepted) ok() else LinkResponse.status(409)
            }
            "/control" -> control(connection, body)
            // older phones change the look through here instead of the settings
            "/style" -> {
                val style = body.optString("style")
                if (styles.none { it.name == style }) return LinkResponse.status(400)
                settings.write("playerStyle", style)
                onMain(onOpenPlayer)
                ok()
            }
            "/settings" -> {
                if (request.method == "POST" && !settings.write(body.optString("key"), body.opt("value"))) return LinkResponse.status(400)
                LinkResponse.json(JSONObject().put("settings", settings.read()).toString())
            }
            else -> LinkResponse.status(404)
        }
    }

    private fun control(connection: PlayerConnection, body: JSONObject): LinkResponse {
        val position = body.optLong("position", -1L)
        when (body.optString("action")) {
            "sync" -> onSync()
            else -> onMain {
                when (body.optString("action")) {
                    "toggle" -> connection.togglePlayPause()
                    "play" -> connection.play()
                    "pause" -> connection.pause()
                    "next" -> connection.seekToNext()
                    "previous" -> connection.seekToPrevious()
                    "seek" -> if (position >= 0) connection.seekTo(position)
                    "like" -> connection.toggleLike()
                    "open" -> onOpenPlayer()
                }
            }
        }
        return ok()
    }

    // what this device is playing and what comes after it, read on the main thread where the player lives
    private fun now(connection: PlayerConnection): JSONObject {
        var json = JSONObject()
        onMainAndWait {
            val player = connection.player
            val song = connection.mediaMetadata.value
            json = JSONObject()
                .put("playing", connection.isPlaying.value)
                .put("position", player.currentPosition.coerceAtLeast(0L))
                .put("duration", player.duration.coerceAtLeast(0L))
                .put("index", player.currentMediaItemIndex)
                .put("upNext", upNext(connection))
                .apply { song?.let { put("song", LinkSongs.toJson(it)) } }
        }
        val songId = json.optJSONObject("song")?.optString("id")
        val liked = songId?.let { id -> runCatching { connection.database.getSongByIdBlocking(id)?.song?.liked }.getOrNull() } == true
        val style = runBlocking { context.dataStore.data.first()[PlayerStyleKey] }
        return json
            .put("liked", liked)
            .put("style", style ?: styles.first().name)
            .put("styles", JSONArray(styles.map { JSONObject().put("name", it.name).put("label", it.selectorName) }))
    }

    // the songs still to play, in the order they will, shuffle included
    private fun matchesQueueRow(connection: PlayerConnection, body: JSONObject, index: Int): Boolean {
        val player = connection.player
        if (index !in 0 until player.mediaItemCount) return false
        val expected = body.optString("occurrence")
        if (expected.isNotBlank() && connection.queueWireToken(index) != expected) return false
        val id = body.optString("mediaId")
        return id.isBlank() || player.getMediaItemAt(index).mediaId == id
    }

    private fun upNext(connection: PlayerConnection): JSONArray {
        val player = connection.player
        val out = JSONArray()
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return out
        var index = player.currentMediaItemIndex
        while (out.length() < MaxUpNext) {
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET) break
            val song = player.getMediaItemAt(index).metadata ?: continue
            out.put(JSONObject().put("index", index).put("song", LinkSongs.toJson(song)).apply {
                connection.queueWireToken(index)?.let { put("occurrence", it) }
            })
        }
        return out
    }

    private fun ok() = LinkResponse.json("{}")

    private fun onMain(block: () -> Unit) {
        main.post(block)
    }

    private fun onMainAndWait(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) { block(); return }
        val done = CountDownLatch(1)
        val action = Runnable { try { block() } finally { done.countDown() } }
        main.post(action)
        if (!done.await(2, TimeUnit.SECONDS)) main.removeCallbacks(action)
    }

    private companion object {
        const val MaxUpNext = 25
    }
}
