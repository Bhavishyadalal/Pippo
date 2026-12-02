// CastConnectionHandler.kt

package com.bhavishyadalal.pippo.playback

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.media3.common.Player
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import com.bhavishyadalal.pippo.extensions.metadata
import com.mochyy.mochymusic.models.MediaMetadata as AppMediaMetadata
import com.bhavishyadalal.pippo.ui.utils.resize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

@Stable
class CastConnectionHandler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val musicService: MusicService
) {
    private var castContext: CastContext? = null
    private var sessionManager: SessionManager? = null
    private var mediaRouter: MediaRouter? = null
    private var routeSelector: MediaRouteSelector? = null
    private var remoteMediaClient: RemoteMediaClient? = null
    private var castSession: CastSession? = null

    private val _isCasting = MutableStateFlow(false)
    val isCasting: StateFlow<Boolean> = _isCasting.asStateFlow()

    private val _isConnecting = MutableStateFlow(false)
    val isConnecting: StateFlow<Boolean> = _isConnecting.asStateFlow()

    private val _castDeviceName = MutableStateFlow<String?>(null)
    val castDeviceName: StateFlow<String?> = _castDeviceName.asStateFlow()

    private val _castPosition = MutableStateFlow(0L)
    val castPosition: StateFlow<Long> = _castPosition.asStateFlow()

    private val _castDuration = MutableStateFlow(0L)
    val castDuration: StateFlow<Long> = _castDuration.asStateFlow()

    private val _castIsPlaying = MutableStateFlow(false)
    val castIsPlaying: StateFlow<Boolean> = _castIsPlaying.asStateFlow()

    private val _castIsBuffering = MutableStateFlow(false)
    val castIsBuffering: StateFlow<Boolean> = _castIsBuffering.asStateFlow()

    private val _castVolume = MutableStateFlow(1.0f)
    val castVolume: StateFlow<Float> = _castVolume.asStateFlow()

    private var positionUpdateJob: Job? = null
    private var currentMediaId: String? = null
    private var lastCastItemId: Int = -1
    private var isReloadingQueue: Boolean = false
    private var loadJob: Job? = null
    private var loadRevision = 0L

    private fun invalidateLoads() {
        loadRevision++
        loadJob?.cancel()
        loadJob = null
        isReloadingQueue = false
        syncResetJob?.cancel()
        isSyncingFromCast = false
    }

    var isSyncingFromCast: Boolean = false
        private set

    private val remoteMediaClientCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            remoteMediaClient?.let { client ->
                val mediaStatus = client.mediaStatus
                val playerState = mediaStatus?.playerState

                _castIsPlaying.value = playerState == MediaStatus.PLAYER_STATE_PLAYING ||
                                       playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                                       playerState == MediaStatus.PLAYER_STATE_LOADING
                _castIsBuffering.value = playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                                         playerState == MediaStatus.PLAYER_STATE_LOADING
                _castDuration.value = client.streamDuration

                val currentItemId = mediaStatus?.currentItemId ?: -1
                if (currentItemId != -1 && currentItemId != lastCastItemId && lastCastItemId != -1 && !isReloadingQueue && mediaStatus != null) {
                    Timber.d("Cast item changed: $lastCastItemId -> $currentItemId")
                    handleCastItemChanged(mediaStatus)
                }
                lastCastItemId = currentItemId

                Timber.d("Cast status updated: playing=${_castIsPlaying.value}, buffering=${_castIsBuffering.value}, itemId=$currentItemId")
            }
        }

        override fun onMediaError(error: com.google.android.gms.cast.MediaError) {
            Timber.e("Cast media error: ${error.reason}")
        }

        override fun onQueueStatusUpdated() {
            Timber.d("Cast queue status updated")
        }
    }

    private var syncResetJob: Job? = null

    private fun handleCastItemChanged(mediaStatus: MediaStatus) {
        val queueItems = mediaStatus.queueItems
        if (queueItems.isEmpty()) return
        val currentItemId = mediaStatus.currentItemId
        val currentIndex = queueItems.indexOfFirst { it.itemId == currentItemId }

        if (currentIndex < 0) return

        val currentQueueItem = queueItems[currentIndex]
        val customData = currentQueueItem.media?.customData
        val castMediaId = customData?.optString("mediaId")

        Timber.d("Cast switched to item: index=$currentIndex, mediaId=$castMediaId, queueSize=${queueItems.size}")

        if (castMediaId != null && castMediaId != currentMediaId) {
            currentMediaId = castMediaId

            syncResetJob?.cancel()

            isSyncingFromCast = true

            val player = musicService.player
            val playerItemCount = player.mediaItemCount

            for (i in 0 until playerItemCount) {
                val mediaItem = player.getMediaItemAt(i)
                if (mediaItem.mediaId == castMediaId) {
                    Timber.d("Syncing local player to index $i (mediaId=$castMediaId)")

                    player.pause()

                    player.seekTo(i, 0)

                    player.pause()

                    val itemsAhead = queueItems.size - 1 - currentIndex
                    val itemsBehind = currentIndex

                    if (itemsAhead < 2 || itemsBehind < 2) {
                        scope.launch {
                            val metadata = mediaItem.metadata
                            if (metadata != null) {
                                extendQueueIfNeeded(i, playerItemCount, queueItems)
                            }
                        }
                    }
                    break
                }
            }

            syncResetJob = scope.launch {
                delay(300)
                isSyncingFromCast = false
            }
        }
    }

    private suspend fun extendQueueIfNeeded(localPlayerIndex: Int, playerItemCount: Int, currentCastQueue: List<MediaQueueItem>) {
        if (isReloadingQueue) return

        val client = remoteMediaClient ?: return
        val revision = ++loadRevision
        val owner = musicService.player
        val timeline = owner.currentTimeline
        val currentCastIndex = currentCastQueue.indexOfFirst { it.itemId == client.mediaStatus?.currentItemId }
        if (currentCastIndex < 0) return

        isReloadingQueue = true

        try {

            val itemsAhead = currentCastQueue.size - 1 - currentCastIndex
            if (itemsAhead < 2) {

                val lastCastItem = currentCastQueue.lastOrNull()
                val lastMediaId = lastCastItem?.media?.customData?.optString("mediaId")

                var lastLocalIndex = -1
                for (i in 0 until playerItemCount) {
                    if (i < owner.mediaItemCount && owner.getMediaItemAt(i).mediaId == lastMediaId) {
                        lastLocalIndex = i
                        break
                    }
                }

                if (lastLocalIndex >= 0 && lastLocalIndex < playerItemCount - 1) {
                    val itemsToAdd = mutableListOf<MediaQueueItem>()
                    val addCount = minOf(2, playerItemCount - lastLocalIndex - 1)

                    for (i in 1..addCount) {
                        if (owner !== musicService.player || owner.currentTimeline != timeline) return
                        val nextItem = owner.getMediaItemAt(lastLocalIndex + i)
                        nextItem.metadata?.let { metadata ->
                            buildMediaInfo(metadata)?.let { mediaInfo ->
                                itemsToAdd.add(MediaQueueItem.Builder(mediaInfo).build())
                            }
                        }
                    }

                    if (itemsToAdd.isNotEmpty()) {
                        Timber.d("Appending ${itemsToAdd.size} items to Cast queue")
                        withContext(Dispatchers.Main) {
                            if (revision == loadRevision && remoteMediaClient === client && owner === musicService.player && owner.currentTimeline == timeline) {
                                client.queueAppendItem(itemsToAdd.first(), null)
                            }
                        }
                    }
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to extend Cast queue")
        } finally {
            if (revision == loadRevision) isReloadingQueue = false
        }
    }

    private fun reloadQueueForCurrentItem(metadata: AppMediaMetadata) {
        if (!_isCasting.value || isReloadingQueue) return
        loadMediaWithQueue(metadata, handover = false)
    }

    private val sessionManagerListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            Timber.d("Cast session starting")
            _isConnecting.value = true
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            Timber.d("Cast session started: $sessionId")
            _isCasting.value = true
            _isConnecting.value = false
            _castDeviceName.value = session.castDevice?.friendlyName
            invalidateLoads()
            remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
            castSession = session
            remoteMediaClient = session.remoteMediaClient
            remoteMediaClient?.registerCallback(remoteMediaClientCallback)

            _castVolume.value = session.volume.toFloat()

            startPositionUpdates()

            loadCurrentMedia()
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            Timber.e("Cast session start failed: $error")
            _isCasting.value = false
            _isConnecting.value = false
        }

        override fun onSessionEnding(session: CastSession) {
            if (castSession !== session) return
            invalidateLoads()
            Timber.d("Cast session ending")

            val castPosition = remoteMediaClient?.approximateStreamPosition ?: _castPosition.value
            if (castPosition > 0 && musicService.player.currentMediaItem?.mediaId == currentMediaId) {

                musicService.player.seekTo(castPosition)
                Timber.d("Saved Cast position: $castPosition")
            }
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            if (castSession !== session) return
            invalidateLoads()
            Timber.d("Cast session ended: error=$error")
            _isCasting.value = false
            _isConnecting.value = false
            _castDeviceName.value = null
            castSession = null

            remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
            remoteMediaClient = null

            stopPositionUpdates()
            _castIsPlaying.value = false
            _castIsBuffering.value = false
            _castDuration.value = 0L
            _castPosition.value = 0L

            musicService.player.pause()
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            _isConnecting.value = true
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            invalidateLoads()
            remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
            castSession = session
            _isCasting.value = true
            _isConnecting.value = false
            _castDeviceName.value = session.castDevice?.friendlyName

            remoteMediaClient = session.remoteMediaClient
            remoteMediaClient?.registerCallback(remoteMediaClientCallback)

            startPositionUpdates()
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            _isConnecting.value = false
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {}
    }

    fun initialize(): Boolean {
        return try {
            castContext = CastContext.getSharedInstance(context)
            sessionManager = castContext?.sessionManager
            mediaRouter = MediaRouter.getInstance(context)
            routeSelector = MediaRouteSelector.Builder()
                .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
                .build()

            sessionManager?.addSessionManagerListener(sessionManagerListener, CastSession::class.java)

            sessionManager?.currentCastSession?.let { session ->
                castSession = session
                _isCasting.value = true
                _castDeviceName.value = session.castDevice?.friendlyName
                remoteMediaClient = session.remoteMediaClient
                remoteMediaClient?.registerCallback(remoteMediaClientCallback)
                startPositionUpdates()
            }

            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to initialize Cast")
            false
        }
    }

    fun getAvailableRoutes(): List<MediaRouter.RouteInfo> {
        val router = mediaRouter ?: return emptyList()
        val selector = routeSelector ?: return emptyList()

        return router.routes.filter { route ->
            route.matchesSelector(selector) && !route.isDefault
        }
    }

    /** a cast receiver on the network, as the player's device sheet lists it */
    data class CastTarget(val id: String, val name: String, val detail: String?)

    private val _targets = MutableStateFlow<List<CastTarget>>(emptyList())
    val targets: StateFlow<List<CastTarget>> = _targets.asStateFlow()

    private val discoveryCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = publishTargets()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = publishTargets()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = publishTargets()
    }

    // only while the device sheet is open: active discovery keeps the wifi radio busy
    fun startDiscovery() {
        if (mediaRouter == null) initialize()
        val selector = routeSelector ?: return
        mediaRouter?.addCallback(selector, discoveryCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        publishTargets()
    }

    fun stopDiscovery() {
        mediaRouter?.removeCallback(discoveryCallback)
    }

    private fun publishTargets() {
        _targets.value = getAvailableRoutes().map { CastTarget(it.id, it.name, it.description?.takeIf { d -> d.isNotBlank() }) }
    }

    fun connectTo(id: String) {
        getAvailableRoutes().firstOrNull { it.id == id }?.let(::connectToRoute)
    }

    fun connectToRoute(route: MediaRouter.RouteInfo) {

        if (mediaRouter == null) {
            initialize()
        }
        _isConnecting.value = true
        mediaRouter?.selectRoute(route)
    }

    fun disconnect() {
        sessionManager?.endCurrentSession(true)
    }

    fun loadCurrentMedia() {
        val metadata = musicService.currentMediaMetadata.value ?: return
        loadMediaWithQueue(metadata)
    }

    fun loadMedia(metadata: AppMediaMetadata) {
        loadMediaWithQueue(metadata)
    }

    private suspend fun buildMediaInfo(metadata: AppMediaMetadata): MediaInfo? {
        val streamUrl = musicService.getStreamUrl(metadata.id) ?: return null

        val castMetadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(MediaMetadata.KEY_TITLE, metadata.title)
            putString(MediaMetadata.KEY_ARTIST, metadata.artists.joinToString(", ") { it.name })
            metadata.album?.title?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
            metadata.thumbnailUrl?.let { thumbUrl ->

                val highQualityUrl = thumbUrl.resize(1080, 1080)
                addImage(WebImage(Uri.parse(highQualityUrl)))
            }
        }

        return MediaInfo.Builder(streamUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType("audio/mp4")
            .setMetadata(castMetadata)
            .setCustomData(org.json.JSONObject().put("mediaId", metadata.id))
            .build()
    }

    private fun loadMediaWithQueue(metadata: AppMediaMetadata, handover: Boolean = true) {
        if (!_isCasting.value) return
        val client = remoteMediaClient ?: return
        val owner = musicService.player
        val timeline = owner.currentTimeline
        val currentIndex = owner.currentMediaItemIndex
        if (currentIndex !in 0 until owner.mediaItemCount || owner.currentMediaItem?.mediaId != metadata.id) return
        val shuffle = owner.shuffleModeEnabled
        val before = mutableListOf<AppMediaMetadata>()
        val after = mutableListOf<AppMediaMetadata>()
        var index = currentIndex
        repeat(2) {
            if (index != androidx.media3.common.C.INDEX_UNSET) {
                index = timeline.getPreviousWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
                if (index != androidx.media3.common.C.INDEX_UNSET) owner.getMediaItemAt(index).metadata?.let { before.add(0, it) }
            }
        }
        index = currentIndex
        repeat(2) {
            if (index != androidx.media3.common.C.INDEX_UNSET) {
                index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, shuffle)
                if (index != androidx.media3.common.C.INDEX_UNSET) owner.getMediaItemAt(index).metadata?.let(after::add)
            }
        }
        val revision = ++loadRevision
        loadJob?.cancel()
        isReloadingQueue = true
        _castIsBuffering.value = true
        fun owns() = revision == loadRevision && remoteMediaClient === client && _isCasting.value &&
            owner === musicService.player && owner.currentTimeline == timeline && owner.currentMediaItemIndex == currentIndex
        loadJob = scope.launch {
            try {
                val queueItems = before.mapNotNull { buildMediaInfo(it)?.let { info -> MediaQueueItem.Builder(info).build() } }.toMutableList()
                val start = queueItems.size
                val selected = buildMediaInfo(metadata) ?: return@launch
                queueItems += MediaQueueItem.Builder(selected).build()
                queueItems += after.mapNotNull { buildMediaInfo(it)?.let { info -> MediaQueueItem.Builder(info).build() } }
                if (!owns()) return@launch
                val position = if (handover) owner.currentPosition else client.approximateStreamPosition
                val accepted = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                    kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { continuation ->
                        client.queueLoad(queueItems.toTypedArray(), start, MediaStatus.REPEAT_MODE_REPEAT_OFF, position.coerceAtLeast(0L), org.json.JSONObject())
                            .setResultCallback { result ->
                                if (continuation.isActive) continuation.resumeWith(Result.success(result.status.isSuccess))
                            }
                    }
                } == true
                if (!accepted || !owns()) return@launch
                currentMediaId = metadata.id
                lastCastItemId = client.mediaStatus?.currentItemId ?: -1
                if (handover) owner.pause()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.e(error, "Failed to load media on Cast")
            } finally {
                if (revision == loadRevision) {
                    isReloadingQueue = false
                    _castIsBuffering.value = false
                }
            }
        }
    }

    fun play() {
        remoteMediaClient?.play()
    }

    fun pause() {
        remoteMediaClient?.pause()
    }

    fun seekTo(position: Long) {
        val duration = _castDuration.value
        val requested = position.coerceAtLeast(0L).let { if (duration > 0L) it.coerceAtMost(duration) else it }
        val seekOptions = MediaSeekOptions.Builder()
            .setPosition(requested)
            .build()
        remoteMediaClient?.seek(seekOptions)
    }

    fun setVolume(volume: Float) {
        try {
            if (!volume.isFinite()) return
            val clampedVolume = volume.coerceIn(0f, 1f)
            castSession?.volume = clampedVolume.toDouble()
            _castVolume.value = clampedVolume
            Timber.d("Set Cast volume to $clampedVolume")
        } catch (e: Exception) {
            Timber.e(e, "Failed to set Cast volume")
        }
    }

    fun navigateToMediaIfInQueue(mediaId: String): Boolean {
        val client = remoteMediaClient ?: return false
        val mediaStatus = client.mediaStatus ?: return false
        val queueItems = mediaStatus.queueItems
        if (queueItems.isEmpty()) return false

        val targetIndex = queueItems.indexOfFirst {
            it.media?.customData?.optString("mediaId") == mediaId
        }

        if (targetIndex < 0) {
            Timber.d("Media $mediaId not found in Cast queue")
            return false
        }

        val currentItemId = mediaStatus.currentItemId
        val currentIndex = queueItems.indexOfFirst { it.itemId == currentItemId }

        if (targetIndex == currentIndex) {

            currentMediaId = mediaId
            musicService.player.pause()
            return true
        }

        val targetItem = queueItems[targetIndex]
        Timber.d("Navigating Cast to item at index $targetIndex (mediaId=$mediaId)")

        isSyncingFromCast = true

        val player = musicService.player
        for (i in 0 until player.mediaItemCount) {
            if (player.getMediaItemAt(i).mediaId == mediaId) {
                player.seekTo(i, 0)
                break
            }
        }
        player.pause()

        client.queueJumpToItem(targetItem.itemId, org.json.JSONObject())
        currentMediaId = mediaId

        scope.launch {
            delay(300)
            isSyncingFromCast = false
        }

        return true
    }

    fun skipToNext() {

        val client = remoteMediaClient
        val mediaStatus = client?.mediaStatus
        if (mediaStatus != null && mediaStatus.queueItemCount > 0) {

            val currentItemId = mediaStatus.currentItemId
            val queueItems = mediaStatus.queueItems
            val currentIndex = queueItems.indexOfFirst { it.itemId == currentItemId }
            if (currentIndex >= 0 && currentIndex < queueItems.size - 1) {

                client.queueNext(org.json.JSONObject())

                musicService.player.pause()
                return
            }
        }

        val player = musicService.player
        if (player.hasNextMediaItem()) {

            player.pause()
            player.seekToNextMediaItem()

        }
    }

    fun skipToPrevious() {

        val client = remoteMediaClient
        val mediaStatus = client?.mediaStatus
        if (mediaStatus != null && mediaStatus.queueItemCount > 0) {

            val currentItemId = mediaStatus.currentItemId
            val queueItems = mediaStatus.queueItems
            val currentIndex = queueItems.indexOfFirst { it.itemId == currentItemId }
            if (currentIndex > 0) {

                client.queuePrev(org.json.JSONObject())

                musicService.player.pause()
                return
            }
        }

        val player = musicService.player
        if (player.hasPreviousMediaItem()) {

            player.pause()
            player.seekToPreviousMediaItem()
        }
    }

    private fun startPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = scope.launch {
            while (isActive && _isCasting.value) {
                remoteMediaClient?.let { client ->
                    _castPosition.value = client.approximateStreamPosition
                }
                delay(500)
            }
        }
    }

    private fun stopPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
    }

    fun release() {
        invalidateLoads()
        stopPositionUpdates()
        remoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
        sessionManager?.removeSessionManagerListener(sessionManagerListener, CastSession::class.java)
        remoteMediaClient = null
        castSession = null
        _isCasting.value = false
        _isConnecting.value = false
    }
}
