// RemoteControl.kt

package com.bhavishyadalal.pippo.link.remote

import android.content.Context
import androidx.media3.common.MediaItem
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.di.ApplicationScope
import com.bhavishyadalal.pippo.extensions.metadata
import com.bhavishyadalal.pippo.link.LinkPlayer
import com.bhavishyadalal.pippo.link.LinkSongs
import com.bhavishyadalal.pippo.link.isTelevision
import com.bhavishyadalal.pippo.link.phone.LiveDevice
import com.bhavishyadalal.pippo.link.phone.PairedDevice
import com.bhavishyadalal.pippo.link.phone.PhoneLinkHost
import com.mochyy.mochymusic.models.MediaMetadata
import com.bhavishyadalal.pippo.playback.queues.Queue
import com.bhavishyadalal.pippo.ui.component.TopToaster
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface RemoteControlEntryPoint {
    fun remoteControl(): RemoteControl
}

// the phone as a remote: which paired device it steers, what that device plays, and the songs picked here that go there instead
@Singleton
class RemoteControl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val host: PhoneLinkHost,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _target = MutableStateFlow<RemoteTarget?>(null)
    val target: StateFlow<RemoteTarget?> = _target.asStateFlow()

    private val _now = MutableStateFlow<RemoteNow?>(null)
    val now: StateFlow<RemoteNow?> = _now.asStateFlow()

    private val _reachable = MutableStateFlow(true)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    // how many remotes are open; while one is, the device is asked every second instead of now and then
    private val watchers = MutableStateFlow(0)
    private var playJob: Job? = null
    private var refreshRevision = 0L
    @Volatile private var playRevision = 0L
    private fun owns(target: RemoteTarget): Boolean = _target.value === target
    private fun invalidatePlay() {
        playRevision++
        playJob?.cancel()
        playJob = null
    }

    init {
        if (!context.isTelevision()) {
            scope.launch(Dispatchers.Main.immediate) { poll() }
            scope.launch(Dispatchers.Main.immediate) { host.arrivals.collect(::onArrival) }
            // a device unlinked, or with remote control switched off, can't be steered any more
            scope.launch(Dispatchers.Main.immediate) {
                host.devices.collect { list ->
                    val steered = _target.value ?: return@collect
                    if (list.none { it.id == steered.id && it.remoteControl }) stop()
                }
            }
            // mochy may open after the device already turned up, which is an arrival too
            host.liveDevices().firstOrNull { live -> autoControls(live.id) }?.let(::onArrival)
        }
    }

    // steer a device from here on, and when asked, what this phone is playing moves there first
    fun start(device: PairedDevice, handOver: Boolean) {
        invalidatePlay()
        _target.value = null
        _target.value = RemoteTarget(device.id, device.name, device.kind)
        _now.value = null
        _reachable.value = host.liveDevice(device.id) != null
        if (handOver && LinkPlayer.connection?.isPlaying?.value == true) handOver()
    }

    fun stop() {
        invalidatePlay()
        _target.value = null
        _now.value = null
        _reachable.value = false
    }

    fun isSteering(id: String) = _target.value?.id == id

    // the remote sheet asks for a lively position while it's open
    fun watch(open: Boolean) = watchers.update { (it + if (open) 1 else -1).coerceAtLeast(0) }

    fun toggle() {
        val now = System.currentTimeMillis()
        // the button answers at once, the device's own answer follows a moment later
        _now.update { it?.copy(playing = !it.playing, position = it.positionAt(now), readAt = now) }
        command("toggle")
    }

    fun next() = command("next")

    fun previous() = command("previous")

    fun seek(position: Long) {
        _now.update { it?.copy(position = position, readAt = System.currentTimeMillis()) }
        command("seek", JSONObject().put("position", position))
    }

    fun like() {
        _now.update { it?.copy(liked = !it.liked) }
        command("like")
    }

    // a tv pulls the phone's library now, so a playlist change made here shows there straight away
    fun syncLibrary() = command("sync")

    fun jump(item: RemoteQueueItem) = send("/jump", queueRequest(item))

    fun remove(item: RemoteQueueItem) = send("/remove", queueRequest(item))

    private fun queueRequest(item: RemoteQueueItem) = JSONObject().put("index", item.index).put("mediaId", item.song.id)
        .apply { item.occurrence?.let { put("occurrence", it) } }

    // the steered device's settings, in its own words; null when it couldn't be reached
    suspend fun settings(target: RemoteTarget): List<RemoteSetting>? {
        if (!owns(target)) return null
        return ask(target, "/settings", null)?.takeIf { owns(target) }?.let(RemoteSetting::listFromJson)
    }

    suspend fun changeSetting(target: RemoteTarget, key: String, value: Any): List<RemoteSetting>? {
        if (!owns(target)) return null
        return ask(target, "/settings", JSONObject().put("key", key).put("value", value))?.takeIf { owns(target) }?.let(RemoteSetting::listFromJson)
    }

    // a queue picked anywhere in the app plays on the steered device instead; false when nothing is steered
    fun takeQueue(queue: Queue): Boolean {
        val target = _target.value ?: return false
        invalidatePlay()
        val revision = playRevision
        playJob = scope.launch(Dispatchers.Main.immediate) {
            val status = try { withContext(Dispatchers.IO) { queue.getInitialStatus() } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            if (!owns(target) || revision != playRevision) return@launch
            val indexed = status?.items?.mapIndexedNotNull { index, item -> item.metadata?.let { index to it } }.orEmpty()
            val songs = indexed.map { it.second }
            val start = indexed.indexOfFirst { it.first == status?.mediaItemIndex }
            if (status == null || start < 0 || songs.isEmpty()) {
                TopToaster.error(context.getString(R.string.tv_menu_unreachable, target.name))
                return@launch
            }
            // a long playlist goes over as a window around the song picked
            val from = (start - MaxBefore).coerceAtLeast(0)
            val window = songs.subList(from, minOf(songs.size, from + MaxSent))
            val body = JSONObject()
                .put("songs", LinkSongs.listToJson(window))
                .put("index", start - from)
                .put("position", status.position)
                .apply { status.title?.let { put("title", it) } }
            val answer = ask(target, "/play", body)
            if (revision == playRevision) announce(target, answer, R.string.tv_menu_sent, window.getOrNull(start - from))
        }
        return true
    }

    fun takeNext(items: List<MediaItem>): Boolean = takeSongs(items, "/next", R.string.tv_menu_next_sent)

    fun takeQueueEnd(items: List<MediaItem>): Boolean = takeSongs(items, "/queue", R.string.remote_queued_on)

    // what this phone plays moves to the steered device, at the same spot, and the phone goes quiet
    fun handOver() {
        val target = _target.value ?: return
        val connection = LinkPlayer.connection ?: return
        val player = connection.player
        val from = player.currentMediaItemIndex.coerceAtLeast(0)
        val songs = (from until minOf(player.mediaItemCount, from + MaxSent)).mapNotNull { player.getMediaItemAt(it).metadata }
        if (songs.isEmpty()) return
        val body = JSONObject().put("songs", LinkSongs.listToJson(songs)).put("index", 0).put("position", player.currentPosition)
        val generation = connection.progressState.value.playbackGeneration
        val pauseGeneration = connection.service.transport.pauseGeneration
        val originalIntent = player.playWhenReady
        invalidatePlay()
        val revision = playRevision
        playJob = scope.launch(Dispatchers.Main.immediate) {
            val sent = ask(target, "/play", body)
            if (sent != null) withContext(Dispatchers.Main) {
                if (owns(target) && revision == playRevision && LinkPlayer.connection === connection &&
                    connection.player === player && connection.progressState.value.playbackGeneration == generation &&
                    connection.service.transport.pauseGeneration == pauseGeneration && player.playWhenReady == originalIntent) connection.pause()
            }
            if (revision == playRevision) announce(target, sent, R.string.tv_menu_sent, songs.first())
        }
    }

    private fun takeSongs(items: List<MediaItem>, path: String, done: Int): Boolean {
        val target = _target.value ?: return false
        val songs = items.mapNotNull { it.metadata }
        if (songs.isEmpty()) return true
        scope.launch(Dispatchers.Main.immediate) { announce(target, ask(target, path, JSONObject().put("songs", LinkSongs.listToJson(songs))), done, songs.first()) }
        return true
    }

    private fun announce(target: RemoteTarget, answer: JSONObject?, done: Int, song: MediaMetadata?) {
        if (!owns(target)) return
        if (answer == null) {
            TopToaster.error(context.getString(R.string.tv_menu_unreachable, target.name))
            return
        }
        TopToaster.show(context.getString(done, target.name), thumbnail = song?.thumbnailUrl, iconRes = R.drawable.cast_connected)
        scope.launch(Dispatchers.Main.immediate) { refresh(target) }
    }

    private fun command(action: String, extra: JSONObject = JSONObject()) = send("/control", extra.put("action", action))

    private fun send(path: String, body: JSONObject) {
        val target = _target.value ?: return
        scope.launch(Dispatchers.Main.immediate) {
            if (ask(target, path, body) == null && owns(target)) TopToaster.error(context.getString(R.string.tv_menu_unreachable, target.name))
            refresh(target)
        }
    }

    // one call to the steered device: a get without a body, a post with one
    private suspend fun ask(target: RemoteTarget, path: String, body: JSONObject?): JSONObject? {
        if (!owns(target)) return null
        val live = host.liveDevice(target.id)
        if (live == null) {
            if (owns(target)) _reachable.value = false
            return null
        }
        return host.tell(live, path, body).takeIf { owns(target) }
    }

    private suspend fun refresh(target: RemoteTarget) {
        if (!owns(target)) return
        val revision = ++refreshRevision
        val answer = ask(target, "/now", null)
        if (!owns(target) || revision != refreshRevision) return
        _reachable.value = answer != null
        if (answer != null) _now.value = RemoteNow.fromJson(answer, System.currentTimeMillis())
    }

    // only while mochy is on screen, quick while a remote is open and slow otherwise, so the pill knows the device is still there
    private suspend fun poll() {
        combine(_target, host.foreground, watchers) { target, shown, open -> Triple(target, shown, open > 0) }
            .distinctUntilChanged()
            .collectLatest { (target, shown, open) ->
                if (target == null || !shown) return@collectLatest
                while (true) {
                    refresh(target)
                    delay(if (open) FastPollMs else SlowPollMs)
                }
            }
    }

    private fun autoControls(id: String) = host.devices.value.any { it.id == id && it.autoControl && it.remoteControl }

    // a device that just turned up is taken over when it asked for that and nothing else is steered
    private fun onArrival(device: LiveDevice) {
        if (_target.value != null || !autoControls(device.id)) return
        val paired = host.devices.value.firstOrNull { it.id == device.id } ?: return
        start(paired, handOver = false)
        TopToaster.show(context.getString(R.string.remote_controlling, paired.name), iconRes = R.drawable.cast_connected)
    }

    private companion object {
        const val FastPollMs = 1_000L
        const val SlowPollMs = 5_000L
        const val MaxSent = 300
        const val MaxBefore = 50
    }
}
