// DownloadUtil.kt

package com.mochyy.mochymusic.playback

import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import com.mochyy.mochymusic.utils.followAppProxy
import com.music.innertube.YouTube
import com.mochyy.mochymusic.constants.AudioQuality
import com.mochyy.mochymusic.constants.DownloadQuality
import com.mochyy.mochymusic.constants.DownloadQualityKey
import com.mochyy.mochymusic.constants.DownloadProviderKey
import com.mochyy.mochymusic.constants.DownloadFolderKey
import com.mochyy.mochymusic.constants.IpVersionKey
import com.mochyy.mochymusic.constants.OfflineModeKey
import com.mochyy.mochymusic.extensions.toEnum
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.modules.SourceModules
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.retryPreferenceReads
import com.music.innertube.models.IpVersion
import okhttp3.Dns
import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.FormatEntity
import com.mochyy.mochymusic.db.entities.LyricsEntity
import com.mochyy.mochymusic.db.entities.Song
import com.mochyy.mochymusic.db.entities.SongEntity
import com.mochyy.mochymusic.lyrics.LyricsHelper
import com.mochyy.mochymusic.models.TransferBatch
import com.mochyy.mochymusic.models.TransferItem
import com.mochyy.mochymusic.models.TransferState
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.utils.OfflineMode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.mochyy.mochymusic.di.DownloadCache
import com.mochyy.mochymusic.ui.utils.resize
import com.mochyy.mochymusic.utils.YTPlayerUtils
import com.mochyy.mochymusic.utils.enumPreference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import java.time.LocalDateTime
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadUtil
@Inject
constructor(
    @ApplicationContext private val context: Context,
    val database: MusicDatabase,
    val databaseProvider: DatabaseProvider,
    @DownloadCache val downloadCache: SimpleCache,
    private val sourceModules: SourceModules,
    private val lyricsHelper: LyricsHelper,
) {
    private val connectivityManager = context.getSystemService<ConnectivityManager>()!!
    private val ipVersion by enumPreference(context, IpVersionKey, IpVersion.AUTO)
    private data class DownloadSelection(val quality: DownloadQuality, val providerId: String?)
    private val selections = java.util.concurrent.ConcurrentHashMap<String, DownloadSelection>()
    private data class YouTubeDownload(
        val url: String,
        val expiresAt: Long,
        val headers: Map<String, String>,
        val quality: DownloadQuality,
        val identity: String,
    )

    private val songUrlCache = java.util.concurrent.ConcurrentHashMap<String, YouTubeDownload>()

    // The providers each song's download already failed from, so a retry can use another source.
    private val failedProviders = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** a module's file for each song being downloaded from one, looked up once since the download opens it more than once */
    private class ModuleDownload(
        val selection: DownloadSelection,
        val providerId: String,
        val url: String,
        val headers: Map<String, String>,
    )

    private val moduleDownloads = java.util.concurrent.ConcurrentHashMap<String, ModuleDownload>()

    // Stored with the cached bytes, so the format guard survives process restarts.
    private val streamIdentityKey = "custom_download_stream_identity"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val downloads = MutableStateFlow<Map<String, Download>>(emptyMap())

    private val completedDownloads = downloads.map { current ->
        current.filterValues { it.state == Download.STATE_COMPLETED }
    }.distinctUntilChanged()

    private val storageRevision = MutableStateFlow(0L)

    private val recheckOnForeground = callbackFlow<Unit> {
        val lifecycle = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                trySend(Unit)
            }
        }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val storageEvents = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
                trySend(Unit)
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_MEDIA_MOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_REMOVED)
            addAction(android.content.Intent.ACTION_MEDIA_EJECT)
            addDataScheme("file")
        }
        val registered = runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                context, storageEvents, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.onFailure { android.util.Log.w(LOG_TAG, "Could not monitor storage changes", it) }.isSuccess
        main.post { lifecycle.addObserver(observer) }
        awaitClose {
            main.post { lifecycle.removeObserver(observer) }
            if (registered) runCatching { context.unregisterReceiver(storageEvents) }
        }
    }

    enum class Availability { Verifying, Readable, Missing, Inaccessible }

    internal val completedAvailability: Flow<Map<Download, Availability>>
        get() = combine(completedDownloads, checkedDownloads, storageRevision) { current, checked, _ ->
            current.values.associateWith { download -> availabilityOf(download, checked[download.request.id]) }
        }.distinctUntilChanged()

    private fun availabilityOf(download: Download, checked: CheckedDownload?): Availability =
        checked?.takeIf { it.download === download && it.revision == storageRevision.value }?.availability
            ?: Availability.Verifying
    private data class CheckedDownload(val download: Download, val availability: Availability, val revision: Long)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val checkedDownloads = kotlinx.coroutines.flow.channelFlow {
        var previous = emptyMap<String, CheckedDownload>()
        launch { recheckOnForeground.collect { storageRevision.update { it + 1 } } }
        var lastGeneration: Long? = null
        combine(completedDownloads, storageRevision) { downloads, revision -> downloads to revision }
            .collectLatest { (complete, revision) ->
                val reusable = if (lastGeneration == revision) previous else emptyMap()
                val checked = mutableMapOf<String, CheckedDownload>()
                complete.forEach { (id, download) -> reusable[id]?.takeIf { it.download === download }?.let { checked[id] = it } }
                send(checked.toMap())
                var pending = 0
                for ((id, download) in complete) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (checked.containsKey(id)) continue
                        val status = try {
                            offlineAvailability(download)
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            android.util.Log.w(LOG_TAG, "Could not verify completed download", error)
                            Availability.Inaccessible
                        }
                        checked[id] = CheckedDownload(download, status, revision)
                        if (++pending % 8 == 0) send(checked.toMap())
                }
                previous = checked.toMap()
                lastGeneration = revision
                send(previous)
            }
    }.flowOn(Dispatchers.IO)
        .shareIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000, replayExpirationMillis = 0), replay = 1)

    internal fun storageChanged() {
        storageRevision.update { it + 1 }
    }

    internal val readableDownloads: Flow<Set<String>> = combine(downloads, checkedDownloads, storageRevision) { current, checked, _ ->
        checked.entries.filter { (id, value) ->
            current[id] === value.download && availabilityOf(value.download, value) == Availability.Readable
        }.mapTo(HashSet()) { it.key }
    }.distinctUntilChanged()

    private class NoLosslessDownload : java.io.IOException("No downloadable FLAC or ALAC stream")
    private class SelectedDownloadUnavailable(val providerId: String, val quality: DownloadQuality) :
        java.io.IOException("The selected download provider has no compatible file for this song")
    private val repairLock = Mutex()
    private val fileOperationLock = Mutex()
    private var locationChangePending = false
    private var downloadPauseHolds = 0
    private var resumeAfterHolds = false
    // DownloadManager commands and their callbacks are serialized on the application thread.
    private fun Download.ownership() =
        DownloadAttemptOwnership(request.data.downloadPolicy()?.attemptId, startTimeMs, updateTimeMs)

    private val pendingDownloadRequests = mutableMapOf<String, DownloadRequest>()
    private val unavailableLossless = MutableStateFlow<Set<String>>(emptySet())
    internal val losslessFailures = unavailableLossless.asStateFlow()
    private val _providerFailures = MutableStateFlow<Map<String, Pair<String, DownloadQuality>>>(emptyMap())
    internal val providerFailures = _providerFailures.asStateFlow()
    private val _folderFailures = MutableStateFlow<Set<String>>(emptySet())
    internal val folderFailures = _folderFailures.asStateFlow()

    private val _batch = MutableStateFlow(TransferBatch())

    /**
     * The songs downloaded since the last time nothing was downloading, with how far each has got,
     * for the Library's progress card and sheet. A finished batch stays until the next download
     * starts, so the sheet can still save it as a playlist.
     */
    val batch: StateFlow<TransferBatch> = _batch.asStateFlow()

    // Straight from the network, never through the player's cache. The player caches the stream it
    // played, which is often another format than the download asks for (a lower quality, another
    // client's stream). A download that took the cached start from there and the rest from its own
    // stream was two files glued together: the song played for a few seconds, then went silent.
    private val dataSourceFactory =
        ResolvingDataSource.Factory(
            OkHttpDataSource.Factory(
                OkHttpClient.Builder()
                    .dns(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            val addresses = Dns.SYSTEM.lookup(hostname)
                            return when (this@DownloadUtil.ipVersion) {
                                IpVersion.IPV4 -> addresses.filter { it is Inet4Address }.ifEmpty { addresses }
                                IpVersion.IPV6 -> addresses.filter { it is Inet6Address }.ifEmpty { addresses }
                                IpVersion.AUTO -> addresses
                            }
                        }
                    })
                    .followAppProxy()
                    .addNetworkInterceptor { chain ->
                        val original = chain.call().request()
                        val request = chain.request()
                        val origin = original.url
                        if (origin.scheme == request.url.scheme && origin.host == request.url.host &&
                            origin.port == request.url.port
                        ) chain.proceed(request)
                        else {
                            // A signed redirect is self-contained. Keep byte ranges,
                            // but never forward provider credentials to another origin.
                            val safe = request.newBuilder()
                            original.headers.names().forEach { name ->
                                if (!name.equals("Range", true) && !name.equals("Accept-Encoding", true) &&
                                    !name.equals("User-Agent", true) && !name.equals("Accept", true)
                                ) safe.removeHeader(name)
                            }
                            chain.proceed(safe.build())
                        }
                    }
                    .build(),
            ).setContentTypePredicate { isDownloadContentType(it) },
        ) { dataSpec ->
            val mediaId = dataSpec.key ?: error("No media id")
            if (OfflineMode.isOn) throw com.music.innertube.OfflineModeException()
            val selection = selections.computeIfAbsent(mediaId) {
                downloads.value[mediaId]?.request?.data?.downloadPolicy()?.let {
                    return@computeIfAbsent DownloadSelection(it.quality, it.providerId)
                }
                val prefs = runBlocking(Dispatchers.IO) { context.dataStore.data.first() }
                DownloadSelection(
                    prefs[DownloadQualityKey].toEnum(DownloadQuality.HIGH),
                    prefs[DownloadProviderKey]?.takeIf(String::isNotBlank),
                )
            }
            val quality = selection.quality
            val lossless = quality == DownloadQuality.LOSSLESS

            // a tv copying a song its linked phone already has takes the phone's file, the very same song and much quicker
            if (!lossless && selection.providerId == null) com.mochyy.mochymusic.link.PhoneFiles.streamUrl(mediaId)?.let {
                rememberDownloadStream(mediaId, "phone:$it", dataSpec.position)
                return@Factory dataSpec.withUri(it.toUri())
            }

            moduleDownload(mediaId, selection)?.let { found ->
                rememberDownloadStream(mediaId, "module:${found.providerId}:${found.url}", dataSpec.position)
                return@Factory dataSpec.buildUpon()
                    .setUri(found.url.toUri())
                    .setHttpRequestHeaders(dataSpec.httpRequestHeaders + found.headers)
                    .build()
            }

            if (selection.providerId != null && (lossless || selection.providerId != SourceModules.YouTubeId)) {
                throw SelectedDownloadUnavailable(selection.providerId, quality)
            }
            if (lossless) throw NoLosslessDownload()

            // only while it still works. This used to keep the url's lifetime instead of when it ends,
            // and compare the wrong way round, so a dead url was reused for every retry of a download
            songUrlCache[mediaId]?.takeIf { it.quality == quality && it.expiresAt > System.currentTimeMillis() }?.let {
                rememberDownloadStream(mediaId, it.identity, dataSpec.position)
                return@Factory dataSpec
                    .withUri(it.url.toUri())
                    .withRequestHeaders(dataSpec.httpRequestHeaders + it.headers)
            }

            val playbackData = runBlocking(Dispatchers.IO) {
                YTPlayerUtils.playerResponseForPlayback(
                    mediaId,
                    audioQuality = quality.youTubeQuality,
                    connectivityManager = connectivityManager,
                )
            }.getOrThrow()
            val format = playbackData.format

            // Signed URLs may change while the bytes stay the same. A new
            // format or revision needs a fresh writer starting at byte zero.
            val identity = "youtube:${format.itag}:${format.lastModified}:${format.contentLength}:${format.mimeType}"
            rememberDownloadStream(mediaId, identity, dataSpec.position)

            database.query {
                upsert(
                    FormatEntity(
                        id = mediaId,
                        itag = format.itag,
                        mimeType = format.mimeType.split(";")[0],
                        codecs = format.mimeType.substringAfter("codecs=", "").removeSurrounding("\""),
                        bitrate = format.bitrate,
                        sampleRate = format.audioSampleRate,
                        // some formats don't say; the real size is saved when the download finishes.
                        // Asserting it here failed those songs' downloads every time they were tried
                        contentLength = format.contentLength ?: 0L,
                        loudnessDb = playbackData.audioConfig?.loudnessDb,
                        perceptualLoudnessDb = playbackData.audioConfig?.perceptualLoudnessDb,
                        playbackUrl = playbackData.playbackTracking?.videostatsPlaybackUrl?.baseUrl
                    ),
                )

                val updatedSong = getSongByIdBlocking(mediaId)?.song ?: SongEntity(
                    id = mediaId,
                    title = playbackData.videoDetails?.title ?: "Unknown",
                    duration = playbackData.videoDetails?.lengthSeconds?.toIntOrNull() ?: 0,
                    thumbnailUrl = playbackData.videoDetails?.thumbnail?.thumbnails?.lastOrNull()?.url?.resize(1200, 1200),
                ).also { insert(it) }

                updatedSong.thumbnailUrl?.let { url ->
                    val request = ImageRequest.Builder(context)
                        .data(url)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .build()
                    SingletonImageLoader.get(context).enqueue(request)
                }
            }

            // Media3 sets the Range header from the actual resume position. A second
            // zero-based query range also truncated files with no reported size.
            val streamUrl = playbackData.streamUrl

            songUrlCache[mediaId] = YouTubeDownload(
                url = streamUrl,
                expiresAt = System.currentTimeMillis() + playbackData.streamExpiresInSeconds * 1000L,
                headers = playbackData.streamHeaders,
                quality = quality,
                identity = identity,
            )
            dataSpec
                .withUri(streamUrl.toUri())
                .withRequestHeaders(dataSpec.httpRequestHeaders + playbackData.streamHeaders)
        }

    private val replacements = DownloadReplacementJournal(context)
    private val folderDownloads = FolderDownloads(context)

    internal fun folderDownload(id: String): FolderDownloads.Saved? =
        if (downloads.value[id]?.state == Download.STATE_COMPLETED) folderDownloads.saved(id, verifyUnknownLength = true) else null

    internal fun isFolderDownload(id: String): Boolean = folderDownloads.hasDocument(id)

    private val cachedDownloadFactory = DefaultDownloaderFactory(
        CacheDataSource.Factory().setCache(downloadCache).setUpstreamDataSourceFactory(dataSourceFactory),
        Executor(Runnable::run),
    )

    val downloadNotificationHelper =
        DownloadNotificationHelper(context, ExoDownloadService.CHANNEL_ID)

    @OptIn(DelicateCoroutinesApi::class)
    val downloadManager: DownloadManager =
        DownloadManager(
            context,
            DefaultDownloadIndex(databaseProvider),
        ) { request ->
            val policy = request.data.downloadPolicy()
            if (policy != null) selections[request.id] = DownloadSelection(policy.quality, policy.providerId)
            folderDownloads.downloader(
                request,
                { cachedDownloadFactory.createDownloader(request) },
                dataSourceFactory,
                destination = {
                    val folder = if (policy != null) policy.folder else
                        runBlocking(Dispatchers.IO) { context.dataStore.data.first()[DownloadFolderKey] }
                    folder?.takeIf(String::isNotBlank)?.toUri()?.also {
                        // This request will use a complete file from byte zero in the chosen folder.
                        downloadCache.removeResource(request.customCacheKey ?: request.id)
                    }
                },
                clearStream = { retrySameProvider, rejected -> forgetStream(request.id, retrySameProvider, rejected) },
            )
        }.apply {
            maxParallelDownloads = 3
            addListener(
                object : DownloadManager.Listener {
                    override fun onInitialized(downloadManager: DownloadManager) {
                        scope.launch { reconcileReplacements() }
                    }

                    override fun onDownloadChanged(
                        downloadManager: DownloadManager,
                        download: Download,
                        finalException: Exception?,
                    ) {
                        val id = download.request.id
                        val pending = pendingDownloadRequests[id]
                        if (replacements.contains(id) && pending != null &&
                            !pending.data.contentEquals(download.request.data) && download.state != Download.STATE_REMOVING
                        ) return
                        val owner = download.ownership()
                        val previous = downloads.value[id]?.ownership()
                        if (previous != null &&
                            !owner.supersedes(previous) &&
                            pendingDownloadRequests[id]?.data?.contentEquals(download.request.data) != true
                        ) return
                        if (download.state != Download.STATE_REMOVING &&
                            pendingDownloadRequests[id]?.data?.contentEquals(download.request.data) == true
                        ) {
                            pendingDownloadRequests.remove(id)
                            replacements.clear(download.request)
                        }
                        downloads.update { it + (id to download) }
                        val causes = generateSequence<Throwable>(finalException) { it.cause }
                        val folderFailed = download.state == Download.STATE_FAILED && causes.any { it is FolderDownloads.StorageFailure }
                        _folderFailures.update { if (folderFailed) it + id else it - id }
                        val providerFailure = causes.filterIsInstance<SelectedDownloadUnavailable>().firstOrNull()
                            ?.takeIf { download.state == Download.STATE_FAILED }
                        val losslessFailed = download.state == Download.STATE_FAILED &&
                            (providerFailure?.quality == DownloadQuality.LOSSLESS || causes.any { it is NoLosslessDownload })
                        unavailableLossless.update { if (losslessFailed) it + id else it - id }
                        val failedSelection = if (download.state == Download.STATE_FAILED && finalException != null && !folderFailed) {
                            selections[id]?.let { selection -> selection.providerId?.let { it to selection.quality } }
                                ?: providerFailure?.let { it.providerId to it.quality }
                        } else null
                        _providerFailures.update { failures ->
                            when {
                                failedSelection != null -> failures + (id to failedSelection)
                                download.state == Download.STATE_FAILED && !folderFailed -> failures
                                else -> failures - id
                            }
                        }

                        scope.launch {
                            val completed = repairLock.withLock {
                                if (downloads.value[id] !== download) return@withLock false
                                when (download.state) {
                                    Download.STATE_COMPLETED -> {
                                        recordDownloadedLength(download)
                                        val available = isAvailableOffline(download)
                                        if (downloads.value[id] !== download) return@withLock false
                                        database.updateDownloadedInfo(id, available, LocalDateTime.now().takeIf { available })
                                        if (downloads.value[id] !== download) return@withLock false
                                        songUrlCache.remove(id)
                                        moduleDownloads.remove(id)
                                        failedProviders.remove(id)
                                        selections.remove(id)
                                        return@withLock available
                                    }
                                    Download.STATE_FAILED -> {
                                        database.updateDownloadedInfo(id, false, null)
                                        if (downloads.value[id] !== download) return@withLock false
                                        forgetStream(id)
                                        if (folderFailed) failedProviders.remove(id)
                                        folderDownloads.clearDestination(id)
                                        selections.remove(id)
                                        // Release builds keep this log so a failure has a diagnostic reason.
                                        android.util.Log.w(LOG_TAG, "Download of $id failed", finalException)
                                    }
                                    Download.STATE_STOPPED,
                                    Download.STATE_REMOVING,
                                    Download.STATE_RESTARTING -> database.updateDownloadedInfo(id, false, null)
                                }
                                false
                            }
                            if (completed && downloads.value[id] === download) saveLyrics(id)
                        }
                    }

                    override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
                        val id = download.request.id
                        val previous = downloads.value[id]
                        if (previous != null && !previous.ownership().isSameAttempt(download.ownership())) return
                        // A removal acknowledgement must not release a replacement queued behind it.
                        val replacement = pendingDownloadRequests.remove(id)
                        downloads.update { it - id }
                        unavailableLossless.update { it - id }
                        _providerFailures.update { it - id }
                        _folderFailures.update { it - id }
                        songUrlCache.remove(id)
                        moduleDownloads.remove(id)
                        failedProviders.remove(id)
                        selections.remove(id)
                        if (replacement != null && replacements.contains(id)) {
                            scheduleReplacement(replacement)
                            return
                        }
                        scope.launch {
                            repairLock.withLock {
                                if (downloads.value[id] == null && withContext(Dispatchers.Main.immediate) { id !in pendingDownloadRequests }) {
                                    database.updateDownloadedInfo(id, false, null)
                                }
                            }
                        }
                    }
                }
            )
        }

    init {
        val result = mutableMapOf<String, Download>()
        downloadManager.downloadIndex.getDownloads().use { cursor ->
            while (cursor.moveToNext()) {
                result[cursor.download.request.id] = cursor.download
            }
        }
        downloads.value = result

        scope.launch { followBatches() }
        scope.launch { followAutoDownloads(context) }

        // Offline mode and file operations hold the same pause. Turning Offline Mode off
        // cannot restart the writer during a copy, and an existing pause stays in place.
        scope.launch {
            var offlineHold = false
            context.dataStore.data.retryPreferenceReads()
                .map { it[OfflineModeKey] ?: false }
                .distinctUntilChanged()
                .collect { offline ->
                    withContext(Dispatchers.Main) {
                        if (offline && !offlineHold) holdDownloads()
                        if (!offline && offlineHold) releaseDownloads()
                        offlineHold = offline
                    }
                    if (!offline) reconcileReplacements()
                }
        }
    }

    private fun holdDownloads() {
        if (downloadPauseHolds == 0) {
            resumeAfterHolds = !downloadManager.downloadsPaused
            if (resumeAfterHolds) downloadManager.pauseDownloads()
        }
        downloadPauseHolds++
    }

    private fun releaseDownloads() {
        downloadPauseHolds--
        if (downloadPauseHolds == 0 && resumeAfterHolds) downloadManager.resumeDownloads()
    }

    internal suspend fun <T> withDownloadFilesPaused(
        keepPausedUntilRestart: Boolean = false,
        action: suspend () -> T,
    ): T = fileOperationLock.withLock {
        check(!locationChangePending) { "Downloads are waiting for the app to restart" }
        var held = false
        var complete = false
        try {
            withContext(Dispatchers.Main) {
                holdDownloads()
                held = true
            }
            check(withTimeoutOrNull(10_000L) {
                while (!withContext(Dispatchers.Main) { downloadManager.isIdle }) delay(100L)
                true
            } == true) { "Downloads did not stop writing" }
            action().also {
                complete = true
                if (keepPausedUntilRestart) locationChangePending = true
            }
        } finally {
            if (held) storageChanged()
            if (held && (!complete || !keepPausedUntilRestart)) {
                withContext(Dispatchers.Main + NonCancellable) { releaseDownloads() }
            }
        }
    }

    private fun rememberDownloadStream(mediaId: String, identity: String, position: Long) {
        // Folder transfers retry from the first byte and never write spans to this cache.
        if (folderDownloads.isDirectTransfer(mediaId)) return
        val previous = downloadCache.getContentMetadata(mediaId).get(streamIdentityKey, "")
        val hasPartialBytes = position > 0L || downloadCache.getCachedSpans(mediaId).any { it.isCached }
        // Signed URLs may contain credentials. Migrate matching legacy identities
        // in place and never persist a new URL as the resume fingerprint.
        val fingerprint = "sha256:" + android.util.Base64.encodeToString(
            java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()),
            android.util.Base64.NO_WRAP,
        )
        if (hasPartialBytes && previous != fingerprint && previous != identity) throw DownloadRenditionChanged()
        if (previous != fingerprint) {
            downloadCache.applyContentMetadataMutations(
                mediaId,
                ContentMetadataMutations().set(streamIdentityKey, fingerprint),
            )
        }
    }

    // a failed download retries with a fresh stream from the next provider down, and drops its bytes so two formats never get glued together
    private fun forgetStream(mediaId: String, retrySameProvider: Boolean = false, rejected: Boolean = false) {
        songUrlCache.remove(mediaId)
        moduleDownloads.remove(mediaId)?.let { failed ->
            if (rejected) {
                (sourceModules.module(failed.providerId) as? com.mochyy.mochymusic.modules.web.WebModule)
                    ?.rejectWebStream(failed.url)
            }
            if (!retrySameProvider) failedProviders.merge(mediaId, setOf(failed.providerId)) { a, b -> a + b }
        }
        runCatching { downloadCache.removeResource(mediaId) }
    }

    /** the first module in the download order with a whole file of [mediaId]; null when youtube comes first or nothing else has it */
    private fun moduleDownload(mediaId: String, selection: DownloadSelection): ModuleDownload? {
        if (selection.providerId == SourceModules.YouTubeId) return null
        moduleDownloads[mediaId]?.takeIf { it.selection == selection }?.let { return it }
        val song = runBlocking(Dispatchers.IO) { database.song(mediaId).first() }
        val track = song?.let {
            TrackQuery(
                title = it.song.title,
                artists = it.artists.map { artist -> artist.name },
                album = it.song.albumName ?: it.album?.title,
                durationMs = it.song.duration.takeIf { seconds -> seconds > 0 }?.times(1000L),
            )
        }
        val failed = if (selection.providerId == null) failedProviders[mediaId].orEmpty() else emptySet()
        val route = runBlocking(Dispatchers.IO) {
            sourceModules.downloadRoute(track, failed, selection.quality, selection.providerId)
        }
        // An exhausted automatic order must not bypass the configured route.
        // The caller reports lossless and explicit-provider failures separately.
        if (route is SourceModules.Route.Exhausted && selection.providerId == null &&
            selection.quality != DownloadQuality.LOSSLESS
        ) throw java.io.IOException("No enabled download provider has this track")
        val (module, stream) = route as? SourceModules.Route.Module ?: return null
        val (mimeType, codecs) = savedFormatOf(stream.codec)

        database.query {
            // the length is filled in when the download finishes: see recordDownloadedLength
            upsert(
                FormatEntity(
                    id = mediaId,
                    itag = -1,
                    mimeType = mimeType,
                    codecs = codecs,
                    bitrate = 0,
                    sampleRate = stream.sampleRateHz,
                    contentLength = 0L,
                    loudnessDb = null,
                    perceptualLoudnessDb = null,
                    playbackUrl = null,
                ),
            )
        }
        return ModuleDownload(selection, module.info.id, stream.url, stream.headers).also { moduleDownloads[mediaId] = it }
    }

    // the saved file as the format badges read it, a mime type and a codec, from the codec the module named
    private fun savedFormatOf(codec: String?): Pair<String, String> = when (codec?.trim()?.uppercase()) {
        "FLAC" -> "audio/flac" to "flac"
        "ALAC" -> "audio/mp4" to "alac"
        "AAC", "HE-AAC" -> "audio/mp4" to "aac"
        "MP3" -> "audio/mpeg" to "mp3"
        "OPUS" -> "audio/ogg" to "opus"
        "E-AC-3", "DOLBY ATMOS" -> "audio/mp4" to "ec-3"
        else -> "audio/*" to codec?.lowercase().orEmpty()
    }

    /** One lyrics lookup at a time: an album finishing downloading would otherwise ask every provider at once per song. */
    private val lyricsLock = Mutex()

    /**
     * A downloaded song's lyrics, saved with it so they're there offline. Lyrics were only ever
     * fetched when a song played with lyrics on, so a download played offline had none. A song
     * that already has lyrics keeps them; one saved as "not found" is asked again.
     */
    private suspend fun saveLyrics(songId: String) {
        if (OfflineMode.isOn) return
        lyricsLock.withLock {
            val stored = database.lyrics(songId).first()
            if (stored != null && stored.lyrics != LyricsEntity.LYRICS_NOT_FOUND) return
            val song = database.song(songId).first() ?: return
            val found = runCatching { lyricsHelper.getLyrics(song.toMediaMetadata()) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: return
            if (found.provider == LyricsHelper.NoConnectionProvider) return
            database.query { insertLyricsIfAbsent(LyricsEntity(id = songId, lyrics = found.lyrics, provider = found.provider)) }
        }
    }

    /**
     * The downloaded file's real size into the song's format record. Playback checks the download
     * holds the whole song against that size, and a FLAC is several times the size YouTube's
     * stream was recorded at.
     */
    private suspend fun recordDownloadedLength(download: Download) {
        val key = download.request.customCacheKey ?: download.request.uri.toString()
        val folderFile = folderDownload(download.request.id)
        val metadataLength = ContentMetadata.getContentLength(downloadCache.getContentMetadata(key))
        val length = folderFile?.length
            ?: download.contentLength.takeIf { it > 0 }
            ?: metadataLength.takeIf { it > 0 }
            ?: download.bytesDownloaded.takeIf { it > 0 }
            ?: return
        if (folderFile == null && metadataLength <= 0 && downloadCache.isCached(key, 0, length)) {
            runCatching {
                val metadata = ContentMetadataMutations.setContentLength(ContentMetadataMutations(), length)
                downloadCache.applyContentMetadataMutations(key, metadata)
            }.onFailure { android.util.Log.w(LOG_TAG, "Couldn't record downloaded length", it) }
        }
        val format = database.format(download.request.id).first() ?: return
        if (format.contentLength != length) database.query { upsert(format.copy(contentLength = length)) }
    }

    private val DownloadQuality.youTubeQuality: AudioQuality
        get() = when (this) {
            DownloadQuality.LOSSLESS -> error("YouTube cannot provide lossless downloads")
            DownloadQuality.HIGH -> AudioQuality.HIGH
            DownloadQuality.MEDIUM -> AudioQuality.MEDIUM
            DownloadQuality.LOW -> AudioQuality.LOW
        }

    /**
     * Keeps [batch] up to date. The manager only reports a download starting, finishing or
     * failing, never how far along it is, so while anything downloads this asks twice a second.
     * Nothing is polled while idle: it waits for [downloads] to show a download under way.
     */
    private suspend fun followBatches() {
        while (true) {
            val started = downloads.first { map -> map.values.any { it.isUnderWay } }
            val ids = started.values.filter { it.isUnderWay }.mapTo(LinkedHashSet()) { it.request.id }
            val songs = HashMap<String, com.mochyy.mochymusic.db.entities.Song?>()
            val availability = HashMap<Download, Availability>()
            while (true) {
                // the manager may only be read on the thread it was made on
                val running = kotlinx.coroutines.withContext(Dispatchers.Main) {
                    downloadManager.currentDownloads.filter { it.isUnderWay }
                }
                val active = running.associateBy { it.request.id }
                val known = downloads.value
                ids.addAll(known.values.filter { it.isUnderWay }.map { it.request.id })
                ids.addAll(active.keys)
                // Cancelled or deleted items leave the batch, while fast completions stay visible.
                ids.retainAll { id -> known[id]?.state.let { it != null && it != Download.STATE_REMOVING } }
                ids.forEach { id -> if (id !in songs) songs[id] = database.song(id).first() }
                val latest = downloads.value
                _batch.value = TransferBatch(
                    ids.mapNotNull { id ->
                        val download = latest[id]?.takeUnless { it.state == Download.STATE_REMOVING }
                            ?: return@mapNotNull null
                        val current = active[id]?.takeIf { it.state == download.state } ?: download
                        val available = if (current.state == Download.STATE_COMPLETED) {
                            availability.getOrPut(current) { offlineAvailability(current) }
                        } else null
                        transferItem(id, current, songs[id], available)
                    },
                )
                if (running.isEmpty()) break
                delay(500)
            }
            // a batch that ended on an out-of-date entry in downloads can't spin this loop
            delay(1_000)
        }
    }

    // a song added to a playlist with "download new songs" on, or liked with it on for liked songs, starts downloading as it comes in
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun followAutoDownloads(context: Context) {
        context.dataStore.data
            .map { AutoDownloads.marks(it) }
            .distinctUntilChanged()
            .collectLatest { marks ->
                if (marks.isEmpty()) return@collectLatest
                val sources = marks.map { (id, mark) ->
                    if (id == AutoDownloads.LikedId) database.likedSongIdsSince(mark) else database.playlistSongIdsAfter(id, mark)
                }
                combine(
                    combine(sources) { lists -> lists.flatMap { it }.toSet() }.distinctUntilChanged(),
                    context.dataStore.data.map { it[OfflineModeKey] ?: false }.distinctUntilChanged(),
                ) { ids, offline -> ids to offline }
                    .collect { (ids, offline) ->
                        if (!offline) ids.forEach { startAutoDownload(context, it) }
                    }
            }
    }

    private suspend fun startAutoDownload(context: Context, songId: String) {
        if (context.dataStore.data.first()[OfflineModeKey] == true) return
        // already saved, on its way, or stopped by hand: asking again would start a finished one over
        val known = downloads.value[songId]
        if (known != null && known.state != Download.STATE_FAILED) return
        val song = database.song(songId).first() ?: return
        // an imported file has no youtube id to download from
        if (song.song.isLocal) return
        val request = newSongDownload(context, songId, song.song.title) ?: return
        repairLock.withLock {
            if (!replacements.contains(songId)) submitDownload(request, known)
        }
    }

    internal enum class Admission { Accepted, Deferred, Available, Pending, Offline, Inaccessible, Rejected }

    private fun scheduleReplacement(request: DownloadRequest) {
        scope.launch {
            var wait = 1_000L
            repeat(5) { attempt ->
                val retry = repairLock.withLock {
                    if (OfflineMode.isOn || replacements.pending().none {
                            it.id == request.id && it.data.contentEquals(request.data)
                        }) return@withLock false
                    submitDownload(request, expected = null) == Admission.Rejected
                }
                if (!retry) return@launch
                if (attempt < 4) delay(wait)
                wait *= 2
            }
            android.util.Log.w(LOG_TAG, "Replacement recovery exhausted; manual retry remains available")
        }
    }

    private suspend fun reconcileReplacements() {
        if (OfflineMode.isOn) return
        try {
            repairLock.withLock {
                for (request in replacements.pending()) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val indexed = downloadManager.downloadIndex.getDownload(request.id)
                    val reserved = withContext(Dispatchers.Main.immediate) {
                        request.id in pendingDownloadRequests
                    }
                    // Do not clear an active remove/add reservation just because its
                    // previous row is still visible in the asynchronously updated index.
                    if (reserved) continue
                    when {
                        indexed?.request?.data?.contentEquals(request.data) == true -> replacements.clear(request)
                        indexed == null && downloads.value[request.id] == null -> submitDownload(request, expected = null)
                        indexed?.state == Download.STATE_REMOVING -> withContext(Dispatchers.Main.immediate) {
                            pendingDownloadRequests.putIfAbsent(request.id, request)
                        }
                        // The original record survived. Leave its bytes and let the user retry.
                        else -> replacements.clear(request)
                    }
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w(LOG_TAG, "Could not reconcile download replacements", error)
        }
    }

    // All ordinary admission is serialized on the DownloadManager application thread.
    private suspend fun submitDownload(request: DownloadRequest, expected: Download?, replace: Boolean = false): Admission {
        if (replace && !replacements.record(request)) return Admission.Rejected
        var removeIssued = false
        try {
            return withContext(Dispatchers.Main.immediate) {
                val id = request.id
                if (OfflineMode.isOn) return@withContext Admission.Offline
                if (downloads.value[id] !== expected || id in pendingDownloadRequests) return@withContext Admission.Pending
                if (expected != null && expected.state != Download.STATE_FAILED &&
                    !(replace && expected.state == Download.STATE_COMPLETED)) return@withContext Admission.Rejected
                pendingDownloadRequests[id] = request
                try {
                    if (expected?.state == Download.STATE_FAILED) {
                        songUrlCache.remove(id)
                        moduleDownloads.remove(id)
                        selections.remove(id)
                        failedProviders.remove(id)
                    }
                    if (replace) {
                        downloadManager.removeDownload(id)
                        removeIssued = true
                    } else downloadManager.addDownload(request)
                } catch (error: RuntimeException) {
                    if (pendingDownloadRequests[id] === request) pendingDownloadRequests.remove(id)
                    android.util.Log.w(LOG_TAG, "Could not submit download", error)
                    return@withContext Admission.Rejected
                }
                val started = startDownloadService()
                if (replace) Admission.Deferred else started
            }
        } finally {
            if (replace && !removeIssued) replacements.clear(request)
        }
    }

    private fun startDownloadService(): Admission = try {
        DownloadService.start(context, ExoDownloadService::class.java)
        Admission.Accepted
    } catch (error: RuntimeException) {
        android.util.Log.w(LOG_TAG, "Download queued; service launch deferred", error)
        Admission.Deferred
    }

    internal suspend fun enqueueRequests(
        requests: List<DownloadRequest>,
        keepExistingPolicy: Boolean = false,
    ): Map<String, Admission> = withContext(Dispatchers.IO) {
        repairLock.withLock {
            val results = linkedMapOf<String, Admission>()
            for (request in requests.distinctBy { it.id }) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val id = request.id
                val known = downloads.value[id]
                results[id] = when {
                    OfflineMode.isOn -> Admission.Offline
                    database.getSongById(id)?.song?.isLocal == true -> Admission.Rejected
                    known?.state == Download.STATE_STOPPED -> withContext(Dispatchers.Main.immediate) {
                        when {
                            OfflineMode.isOn -> Admission.Offline
                            downloads.value[id] !== known || id in pendingDownloadRequests -> Admission.Pending
                            else -> {
                                downloadManager.setStopReason(id, 0)
                                startDownloadService()
                            }
                        }
                    }
                    known?.state == Download.STATE_COMPLETED && isAvailableOffline(known) -> Admission.Available
                    isFolderDownload(id) && !folderDownloads.canRepair(id) ->
                        Admission.Inaccessible
                    known != null && known.state != Download.STATE_FAILED && known.state != Download.STATE_COMPLETED ->
                        Admission.Pending
                    else -> {
                        val reserved = withContext(Dispatchers.Main.immediate) { id in pendingDownloadRequests }
                        if (reserved) {
                            results[id] = Admission.Pending
                            continue
                        }
                        val replacement = replacements.pending().firstOrNull { it.id == id }
                        if (replacement != null) {
                            val indexed = downloadManager.downloadIndex.getDownload(id)
                            results[id] = if (known == null && indexed == null)
                                submitDownload(replacement, expected = null)
                            else Admission.Pending
                            continue
                        }
                        val next = if (keepExistingPolicy) known?.request?.renewAttempt() ?: request else request
                        val replace = known?.state == Download.STATE_COMPLETED ||
                            known?.state == Download.STATE_FAILED && !keepExistingPolicy
                        submitDownload(next, known, replace)
                    }
                }
            }
            results
        }
    }

    // Stop unfinished requests rather than deleting bytes, even if completion races the command.
    internal fun stopUnfinished(ids: Collection<String>) {
        scope.launch {
            repairLock.withLock {
                for (id in ids.distinct()) {
                    if (!replacements.cancel(id)) {
                        android.util.Log.w(LOG_TAG, "Could not durably cancel replacement")
                        continue
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (downloads.value[id]?.isUnderWay == true || id in pendingDownloadRequests) {
                            downloadManager.setStopReason(id, 1)
                        }
                    }
                }
            }
        }
    }

    internal fun aggregateDownloadState(ids: Collection<String>): Flow<Int> {
        val unique = ids.toSet()
        return combine(downloads, checkedDownloads, storageRevision) { current, checked, _ ->
            when {
                unique.isEmpty() -> Download.STATE_STOPPED
                unique.all { id ->
                    current[id]?.let { it.state == Download.STATE_COMPLETED &&
                        availabilityOf(it, checked[id]) == Availability.Readable } == true
                } -> Download.STATE_COMPLETED
                unique.any { current[it]?.isUnderWay == true } -> Download.STATE_DOWNLOADING
                else -> Download.STATE_STOPPED
            }
        }.distinctUntilChanged()
    }

    private val Download.isUnderWay: Boolean
        get() = state == Download.STATE_QUEUED || state == Download.STATE_DOWNLOADING || state == Download.STATE_RESTARTING

    private fun transferItem(
        id: String,
        download: Download?,
        song: com.mochyy.mochymusic.db.entities.Song?,
        available: Availability?,
    ): TransferItem =
        TransferItem(
            key = id,
            title = song?.song?.title
                ?: download?.request?.data?.takeIf { it.isNotEmpty() }?.downloadTitle()
                ?: "Song",
            subtitle = song?.artists?.joinToString { it.name }?.ifBlank { null },
            artworkUrl = song?.song?.thumbnailUrl,
            state = when (download?.state) {
                Download.STATE_COMPLETED -> when (available) {
                    Availability.Readable -> TransferState.Done
                    Availability.Inaccessible -> TransferState.Paused
                    Availability.Missing -> TransferState.Failed
                    Availability.Verifying, null -> TransferState.Waiting
                }
                Download.STATE_STOPPED -> TransferState.Paused
                Download.STATE_DOWNLOADING -> TransferState.Running
                Download.STATE_QUEUED, Download.STATE_RESTARTING -> TransferState.Waiting
                else -> TransferState.Failed
            },
            // unknown until the server says how big the file is
            progress = ((download?.percentDownloaded ?: 0f) / 100f).coerceIn(0f, 1f),
            songId = id,
        )

    internal fun isAvailableOffline(download: Download): Boolean {
        if (download.state != Download.STATE_COMPLETED) return false
        val id = download.request.id
        if (isFolderDownload(id)) return folderDownloads.saved(id, verifyUnknownLength = true) != null
        return cachedFile(download) != null
    }

    internal fun cachedDownload(id: String): SavedDownload? {
        val download = downloads.value[id] ?: return null
        if (download.state != Download.STATE_COMPLETED || isFolderDownload(id)) return null
        return cachedFile(download)?.takeIf { downloads.value[id] === download }
    }

    private fun cachedFile(download: Download): SavedDownload? {
        val cacheKey = download.request.customCacheKey ?: download.request.uri.toString()
        val length = download.contentLength.takeIf { it > 0 }
            ?: ContentMetadata.getContentLength(downloadCache.getContentMetadata(cacheKey)).takeIf { it > 0 }
            ?: download.bytesDownloaded
        if (length <= 0 || !downloadCache.isCached(cacheKey, 0, length)) return null
        val readable = hasReadableDownloadCoverage(length, downloadCache.getCachedSpans(cacheKey).asSequence().map { span ->
            val file = span.file
            val readableLength = if (file?.isFile == true && file.canRead()) minOf(span.length, file.length()) else 0L
            span.position to readableLength
        })
        if (!readable) return null
        val token = download.ownership().id ?: "legacy:${download.startTimeMs}"
        return SavedDownload(token, cacheKey, length)
    }

    internal fun needsPlaylistRepair(download: Download?): Boolean = when (download?.state) {
        null, Download.STATE_FAILED -> true
        Download.STATE_COMPLETED -> {
            val id = download.request.id
            (!isFolderDownload(id) || folderDownloads.canRepair(id)) && !isAvailableOffline(download)
        }
        else -> false
    }

    internal suspend fun repairPlaylist(songs: List<Song>): Int = withContext(Dispatchers.IO) {
        val prefs = DownloadQualitySettings.snapshot(context) ?: return@withContext 0
        enqueueRequests(songs.distinctBy { it.id }.filterNot { it.song.isLocal }.map {
            buildDownloadRequest(it.id, it.song.title, prefs)
        }, keepExistingPolicy = true).values.count { it == Admission.Accepted || it == Admission.Deferred }
    }

    private fun offlineAvailability(download: Download): Availability = when {
        isAvailableOffline(download) -> Availability.Readable
        isFolderDownload(download.request.id) && !folderDownloads.canRepair(download.request.id) -> Availability.Inaccessible
        else -> Availability.Missing
    }

    internal fun displayDownloadState(songId: String): Flow<Int?> =
        combine(downloads, checkedDownloads, storageRevision) { current, checked, _ ->
            val download = current[songId]
            if (download?.state != Download.STATE_COMPLETED) download?.state else when (availabilityOf(download, checked[songId])) {
                Availability.Readable -> Download.STATE_COMPLETED
                Availability.Missing -> Download.STATE_FAILED
                Availability.Inaccessible, Availability.Verifying -> Download.STATE_STOPPED
            }
        }.distinctUntilChanged()

    fun getDownload(songId: String): Flow<Download?> =
        downloads.map { it[songId] }.distinctUntilChanged()

    fun release() {
        scope.cancel()
    }

    private companion object {
        const val LOG_TAG = "MochyDownload"
    }
}
