// Playback and downloads follow separate provider orders.

package com.mochyy.mochymusic.modules

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import com.mochyy.mochymusic.constants.DownloadQuality
import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.ServerListModule
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.applemusic.AppleMusicModule
import com.mochyy.mochymusic.module.jiosaavn.JioSaavnModule
import com.mochyy.mochymusic.module.monochrome.MonochromeModule
import com.mochyy.mochymusic.modules.web.WebModule
import com.mochyy.mochymusic.utils.DataSaver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

internal fun validStreamAddress(address: String): Boolean = runCatching {
    val uri = java.net.URI(address)
    uri.scheme?.lowercase(java.util.Locale.ROOT) in setOf("http", "https") &&
        !uri.host.isNullOrBlank() && uri.userInfo == null
}.getOrDefault(false)

// The bundled Apple Music client rewrites a licensed HLS playlist locally.
// Keep this exception out of the web-module and progressive download validators.
private const val ApplePlaylistPrefix = "data:application/vnd.apple.mpegurl;base64,"

internal fun validPlaybackStream(module: SourceModule, stream: SourceStream): Boolean =
    (module is AppleMusicModule && stream.format == StreamFormat.Hls &&
        stream.url.startsWith(ApplePlaylistPrefix) && stream.url.length > ApplePlaylistPrefix.length) ||
        validStreamAddress(stream.url)

@Singleton
class SourceModules @Inject constructor(
    @ApplicationContext private val context: Context,
    private val registry: ModuleRegistry,
) {
    private val prefs = context.getSharedPreferences("source_modules", Context.MODE_PRIVATE)

    // where modules look songs up, apart from whoever asked, so a call that won't stop never keeps a song waiting
    private val resolveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private data class ModuleLookup(
        val module: SourceModule, val track: TrackQuery, val picks: Map<String, String>, val servers: List<String>,
        val settings: Map<String, String>, val speculative: Boolean, val download: Boolean,
    )
    private val sharedLookups = SharedLookups<ModuleLookup, ResolveResult>(resolveScope)
    // Count actual executing calls, not their callers' waiting deadlines. A provider
    // that ignores cancellation retains its permit until it really exits.
    // Reserve execution capacity for the first eligible provider of a group.
    private val resolvePermits = Semaphore(6)
    private val headPermits = Semaphore(2)
    private val downloadPermits = Semaphore(2)
    // A background lookup must never occupy all the real execution slots. Separate
    // sharing keys keep a foreground caller from inheriting a speculative rejection.
    private val speculativePermits = Semaphore(1)
    private val foregroundResolvers = MutableStateFlow(0)
    internal val foregroundLookupCount = foregroundResolvers.asStateFlow()
    internal val isForegroundResolving: Boolean get() = foregroundResolvers.value > 0
    internal suspend fun <T> foregroundLookup(block: suspend () -> T): T {
        foregroundResolvers.update { it + 1 }
        try { return block() } finally { foregroundResolvers.update { it - 1 } }
    }

    private suspend fun resolveBounded(
        module: SourceModule, track: TrackQuery, picks: Map<String, String>, speculative: Boolean, priorityHead: Boolean, download: Boolean,
    ): ResolveResult {
        if (speculative && (isForegroundResolving || !speculativePermits.tryAcquire())) {
            return ResolveResult.Unavailable("Playback has priority")
        }
        try {
            return withTimeoutOrNull(ModuleTimeoutMs) {
                if (speculative) {
                    currentCoroutineContext().ensureActive()
                    if (isForegroundResolving) ResolveResult.Unavailable("Playback has priority")
                    else module.resolve(track, picks)
                } else if (download) {
                    downloadPermits.withPermit {
                        currentCoroutineContext().ensureActive()
                        module.resolve(track, picks)
                    }
                } else if (priorityHead && headPermits.tryAcquire()) {
                    try {
                        currentCoroutineContext().ensureActive()
                        module.resolve(track, picks)
                    } finally { headPermits.release() }
                } else resolvePermits.withPermit {
                    currentCoroutineContext().ensureActive()
                    module.resolve(track, picks)
                }
            } ?: ResolveResult.Unavailable("Provider lookup timed out")
        } finally {
            if (speculative) speculativePermits.release()
        }
    }

    private val _order = MutableStateFlow(readOrder())

    val order: StateFlow<List<String>> = _order.asStateFlow()

    private fun readOrder(): List<String> {
        val saved = prefs.getString("provider_order", null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        // Defaults apply only to a new order. A migration must not move a user's
        // already-saved first provider, even if the old migration flag is absent.
        val full = if (saved.isEmpty()) withBundledSources(saved)
            else (saved + KnownOrder + BundledAudioModules.ids + JioSaavnModule.Id).distinct()
        if (full != saved || !prefs.getBoolean("order_monochrome_first", false)) {
            prefs.edit {
                putString("provider_order", full.joinToString(","))
                putBoolean("order_monochrome_first", true)
            }
        }
        return full
    }

    @Synchronized
    fun setOrder(ids: List<String>) {
        val full = (ids + _order.value).distinct()
        if (full == _order.value) return
        prefs.edit { putString("provider_order", full.joinToString(",")) }
        _order.value = full
    }

    /** a new order for the providers a page shows; the ones it hides (modules switched off) keep their places */
    @Synchronized
    fun setVisibleOrder(visible: List<String>) = setOrder(reorderVisible(_order.value, visible))

    // downloads walk their own order, started as a copy of the playback one, since a kept file may want another source than what plays
    private val _downloadOrder = MutableStateFlow(readDownloadOrder())

    val downloadOrder: StateFlow<List<String>> = _downloadOrder.asStateFlow()

    private fun readDownloadOrder(): List<String> {
        val saved = prefs.getString("download_order", null)?.split(',')?.filter { it.isNotBlank() }
        if (saved != null) return withBundledSources(saved)
        val copy = _order.value
        prefs.edit { putString("download_order", copy.joinToString(",")) }
        return copy
    }

    @Synchronized
    fun setDownloadOrder(ids: List<String>) {
        val full = (ids + _downloadOrder.value).distinct()
        if (full == _downloadOrder.value) return
        prefs.edit { putString("download_order", full.joinToString(",")) }
        _downloadOrder.value = full
    }

    @Synchronized
    internal fun commitVisibleDownloadOrder(visible: List<String>, deadlineElapsedMs: Long): Boolean {
        // Check after acquiring this monitor: a queued request must not start a
        // disk write after its UI intent has expired. An already-running commit
        // cannot be interrupted safely; publish its real result.
        if (android.os.SystemClock.elapsedRealtime() >= deadlineElapsedMs) return false
        val next = reorderVisible(_downloadOrder.value, visible)
        if (next == _downloadOrder.value) return true
        if (!prefs.edit().putString("download_order", next.joinToString(",")).commit()) {
            prefs.edit { putString("download_order", _downloadOrder.value.joinToString(",")) }
            return false
        }
        _downloadOrder.value = next
        return true
    }

    private fun reorderVisible(current: List<String>, visible: List<String>): List<String> {
        val requested = visible.filter { it in current }.distinct()
        val shown = requested.toSet()
        val reordered = ArrayDeque(requested)
        return current.map { if (it in shown && reordered.isNotEmpty()) reordered.removeFirst() else it } + reordered
    }

    /** Health reports from account-free providers are advisory. Only sign-in can block a lookup. */
    fun isUsable(id: String): Boolean {
        if (!isEnabled(id)) return false
        if (id == YouTubeId) return true
        val source = module(id) ?: return false
        return source.signIn == null || runCatching { source.accountState() }.getOrNull() is AccountState.SignedIn
    }

    /** whether [id] can give a download: youtube always, since downloads have always fallen back to it, a module when on and signed in */
    fun isUsableForDownload(id: String): Boolean = id == YouTubeId ||
        (isUsable(id) && (module(id) as? WebModule)?.downloadsAllowed != false)

    fun nameOf(id: String): String = if (id == YouTubeId) "YouTube Music" else module(id)?.info?.name ?: id

    /** where a song plays from */
    sealed interface Route {
        data class Module(val module: SourceModule, val stream: SourceStream, val selectedQuality: String?) : Route
        /** hand it to YouTube, by its video id */
        data object YouTube : Route
        /** No provider could open the song. A timed-out or unavailable provider may work on retry. */
        data class Exhausted(val temporaryFailure: Boolean) : Route
    }

    internal data class PlaybackConfig(
        val picks: Map<String, String>, val servers: List<String>, val settings: Map<String, String>,
    )
    private fun moduleSettings(id: String): Map<String, String> =
        registry.entries.value.firstOrNull { it.id == id }?.values.orEmpty().toMap()

    private fun playbackConfig(module: SourceModule): PlaybackConfig = PlaybackConfig(
        playbackPicks(module.info.id, module).toMap(),
        (module as? ServerListModule)?.servers?.map { it.url }.orEmpty(),
        moduleSettings(module.info.id),
    )

    internal data class PlaybackProvider(val id: String, val module: SourceModule?, val config: PlaybackConfig?)

    internal fun playbackOrder(skip: Set<String>): List<PlaybackProvider> = order.value.mapNotNull { id ->
        if (id in skip || !isUsable(id)) return@mapNotNull null
        if (id == YouTubeId) return@mapNotNull PlaybackProvider(id, null, null)
        val module = module(id) ?: return@mapNotNull null
        PlaybackProvider(id, module, playbackConfig(module))
    }

    /**
     * Start eligible lookups together and consume completions as they arrive.
     * Fast mode restores the quality-aware v0.1.8 grace windows. Strict mode
     * does not trade a valid higher-ranked answer for quality or speed: a lower
     * answer becomes eligible only after earlier requests fail or time out.
     * When a playable fallback is already waiting, strict mode uses a bounded
     * priority deadline; without a fallback, retain the full recovery budget.
     * Speculation always asks just the first eligible provider.
     */
    internal suspend fun route(
        track: TrackQuery?,
        order: List<PlaybackProvider>,
        speculative: Boolean = false,
        strictPriority: Boolean = false,
        validateYouTube: (suspend () -> Boolean)? = null,
        onUndecodable: (id: String, stream: SourceStream) -> Unit = { _, _ -> },
    ): Route {
        if (speculative && isForegroundResolving) return Route.Exhausted(temporaryFailure = true)
        val candidates = when {
            speculative -> order.take(1)
            strictPriority -> order
            else -> {
                // Fast mode retains the v0.1.8 YouTube boundary. Providers after
                // YouTube are reconsidered only when recovery excludes YouTube.
                val boundary = order.indexOfFirst { it.id == YouTubeId }
                if (boundary < 0) order else order.take(boundary + 1)
            }
        }
        if (candidates.isEmpty()) return Route.Exhausted(temporaryFailure = false)
        val youtubeIndex = candidates.indexOfFirst { it.id == YouTubeId }
        if (track == null) return if (youtubeIndex >= 0) Route.YouTube else Route.Exhausted(false)
        if (candidates.size == 1 && youtubeIndex == 0) return Route.YouTube

        if (!speculative) foregroundResolvers.update { it + 1 }
        try {
            data class Answer(val index: Int, val route: Route?, val temporary: Boolean,
                val undecodable: SourceStream? = null, val completedAt: Long = SystemClock.elapsedRealtime())

            val started = SystemClock.elapsedRealtime()
            val deadline = started + ModuleTimeoutMs
            val priorityDeadline = started + StrictReadyDeadlineMs
            val answers = Channel<Answer>(candidates.size)
            val requested = candidates.map { provider ->
                val module = provider.module
                val picks = provider.config?.picks
                when {
                    module == null || picks == null -> null
                    module.info.id == MonochromeModule.Id -> LosslessRank
                    module is WebModule && module.wantsPlayableAtmos(picks) -> null
                    else -> qualityRank(streamQuality(module, picks))
                }
            }
            fun stillConfigured(index: Int): Boolean {
                val provider = candidates[index]
                if (provider.id == YouTubeId) return isUsable(YouTubeId)
                val current = module(provider.id) ?: return false
                return isUsable(provider.id) && current === provider.module && playbackConfig(current) == provider.config
            }

            val firstModule = candidates.indexOfFirst { it.module != null }
            val jobs = candidates.mapIndexed { index, provider ->
                resolveScope.launch {
                    val answer = try {
                        if (provider.id == YouTubeId) {
                            // Avoid an unnecessary YouTube lookup on a quick preferred-module hit.
                            // The fallback still starts almost immediately and uses the same deadline.
                            if (index > 0) delay(YouTubeFallbackHeadStartMs)
                            val playable = validateYouTube?.invoke() ?: true
                            Answer(index, if (playable) Route.YouTube else null, !playable)
                        } else {
                            val module = checkNotNull(provider.module)
                            val config = checkNotNull(provider.config)
                            val response = resolve(module, track, speculative,
                                priorityHead = index == firstModule,
                                reuseSpeculative = !speculative && index == firstModule) { config.picks }
                            when (val result = response?.first) {
                                is ResolveResult.Found -> {
                                    val stream = result.stream
                                    when {
                                        !validPlaybackStream(module, stream) || !TrackMatcher.isCompatible(track, stream.matched) ->
                                            Answer(index, null, false)
                                        !DeviceDecoders.canPlay(stream) -> Answer(index, null, false, stream)
                                        else -> Answer(index, Route.Module(module, stream, response?.second), false)
                                    }
                                }
                                is ResolveResult.NotFound -> Answer(index, null, false)
                                else -> Answer(index, null, true)
                            }
                        }
                    } catch (error: Exception) {
                        currentCoroutineContext().ensureActive()
                        Answer(index, null, true)
                    }
                    answers.trySend(answer)
                }
            }
            val pending = candidates.indices.toMutableSet()
            val ready = mutableMapOf<Int, Route>()
            val readyAt = mutableMapOf<Int, Long>()
            val rejected = mutableMapOf<Int, SourceStream>()
            var firstReadyAt: Long? = null
            var temporaryFailure = false

            fun receive(answer: Answer) {
                if (!pending.remove(answer.index)) return
                if (answer.completedAt > deadline || !stillConfigured(answer.index)) {
                    temporaryFailure = true
                    return
                }
                temporaryFailure = temporaryFailure || answer.temporary
                answer.undecodable?.let { rejected[answer.index] = it }
                answer.route?.let {
                    ready[answer.index] = it
                    readyAt[answer.index] = answer.completedAt
                    firstReadyAt = minOf(firstReadyAt ?: answer.completedAt, answer.completedAt)
                }
            }
            fun choose(index: Int): Route {
                rejected.entries.filter { it.key < index }.minByOrNull { it.key }?.let {
                    onUndecodable(candidates[it.key].id, it.value)
                }
                if (!speculative) {
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val detail = (if (strictPriority) "Strict" else "Fast") +
                        " · " + candidates[index].id + " · rank " + (index + 1) + " · " + elapsed + " ms"
                    android.util.Log.d(Tag, "Playback resolution: " + detail)
                    com.mochyy.mochymusic.utils.PlaybackLogManager.log(
                        com.mochyy.mochymusic.utils.PlaybackLogLevel.DEBUG, "Provider lookup completed", detail)
                }
                return checkNotNull(ready[index])
            }
            fun rankOf(route: Route): Int? = (route as? Route.Module)?.let { streamRank(it.stream) }

            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    // Drain completed responses before making a deadline decision.
                    while (true) {
                        val answer = answers.tryReceive().getOrNull() ?: break
                        receive(answer)
                    }
                    pending.toList().filterNot(::stillConfigured).forEach { index ->
                        pending.remove(index)
                        jobs[index].cancel()
                        temporaryFailure = true
                    }
                    ready.entries.removeAll { (index, _) ->
                        (!stillConfigured(index)).also { if (it) temporaryFailure = true }
                    }
                    readyAt.keys.retainAll(ready.keys)
                    firstReadyAt = readyAt.values.minOrNull()
                    val now = SystemClock.elapsedRealtime()
                    // Once a fallback is ready, close admission at the strict
                    // deadline (or the first playable answer if it arrived later).
                    // A delayed consumer must not admit an answer that missed it.
                    val strictCutoff = firstReadyAt?.let { maxOf(priorityDeadline, it) }
                    val first = if (strictPriority && strictCutoff != null && now >= strictCutoff)
                        ready.keys.filter { (readyAt[it] ?: Long.MAX_VALUE) <= strictCutoff }.minOrNull()
                    else ready.keys.minOrNull()
                    var waitUntil = deadline
                    var best = first

                    if (first != null) {
                        if (strictPriority || speculative) {
                            // A lower ready result does not defeat an earlier valid result.
                            // It only shortens the time we allow an unanswered higher rank.
                            val earlier = pending.any { it < first }
                            if (!earlier) return choose(first)
                            waitUntil = minOf(deadline, strictCutoff ?: priorityDeadline)
                        } else {
                            val target = requested[first]
                            val delivered = rankOf(checkNotNull(ready[first]))
                            val downgraded = target != null && delivered != null && delivered < target &&
                                (delivered != UnspecifiedLossyRank || target >= LosslessRank)
                            if (downgraded && target != null && delivered != null) {
                                // Same quality-aware preference as 0.1.8; do not promote
                                // a lower module across an eligible YouTube boundary for quality.
                                val boundary = youtubeIndex.takeIf { it > first && (it in pending || it in ready) }
                                best = ready.entries.filter { (index, value) ->
                                    value is Route.Module && (boundary == null || index < boundary)
                                }.minWithOrNull(compareByDescending<Map.Entry<Int, Route>> { candidate ->
                                    val rank = rankOf(candidate.value) ?: delivered
                                    if (delivered == UnspecifiedLossyRank && rank < LosslessRank) delivered
                                    else minOf(rank, target)
                                }.thenBy { it.key })?.key ?: first
                            }
                            val selected = checkNotNull(best)
                            val bestRank = rankOf(checkNotNull(ready[selected]))
                            val qualityBoundary = youtubeIndex.takeIf { it > first && (it in pending || it in ready) }
                            val canImprove = downgraded && bestRank != null && target != null && bestRank < target &&
                                pending.any { candidates[it].module != null && (qualityBoundary == null || it < qualityBoundary) }
                            val earlier = pending.filter { it < selected }
                            if (earlier.isEmpty() && !canImprove) return choose(selected)
                            val needsQualityTime = canImprove || earlier.any { index ->
                                requested[index]?.let { bestRank == null || bestRank < it } == true
                            }
                            val grace = if (needsQualityTime) QualityProviderGraceMs else ReadyProviderGraceMs
                            waitUntil = minOf(deadline, (firstReadyAt ?: now) + grace)
                        }
                    }
                    if (pending.isEmpty() || now >= waitUntil) {
                        if (best != null && stillConfigured(best)) return choose(best)
                        temporaryFailure = temporaryFailure || pending.isNotEmpty()
                        break
                    }
                    val answer = withTimeoutOrNull((waitUntil - now).coerceAtLeast(1L)) { answers.receive() }
                    if (answer != null) receive(answer)
                    // Recompute from the queue even on timeout, to avoid dropping a
                    // completion delivered at the same moment as the timer.
                }
                rejected.entries.minByOrNull { it.key }?.let { onUndecodable(candidates[it.key].id, it.value) }
                return Route.Exhausted(temporaryFailure)
            } finally {
                jobs.forEach { it.cancel() }
                answers.cancel()
            }
        } finally {
            if (!speculative) foregroundResolvers.update { it - 1 }
        }
    }

    private fun qualityRank(option: String?): Int? {
        val tier = option?.trim()?.lowercase()?.replace('_', '-') ?: return null
        return when (tier) {
            "hires", "hi-res", "hi-res-lossless", "hi-res lossless", "hires lossless", "24-bit", "24 bit", "max" -> HiResRank
            "lossless", "flac", "alac", "cd quality", "cd lossless", "16-bit lossless", "16 bit lossless" -> LosslessRank
            "high" -> HighRank
            "medium" -> MediumRank
            "low" -> LowRank
            else -> BitrateTier.matchEntire(tier)?.groupValues?.get(1)?.toIntOrNull()?.let { kbps ->
                when {
                    kbps >= 192 -> HighRank
                    kbps >= 112 -> MediumRank
                    else -> LowRank
                }
            }
        }
    }

    private fun streamRank(stream: SourceStream): Int? {
        val codec = stream.codec?.trim()?.uppercase().orEmpty()
        val knownLossy = codec in LossyCodecs
        val labelRank = qualityRank(stream.qualityLabel)
        if (!knownLossy) {
            if (labelRank == HiResRank ||
                (stream.isLosslessDownload && (stream.sampleRateHz ?: 0) > 48_000)) return HiResRank
            if (stream.isLosslessDownload || labelRank == LosslessRank) return LosslessRank
        }
        return labelRank?.takeIf { it < LosslessRank } ?: UnspecifiedLossyRank.takeIf { knownLossy }
    }

    private suspend fun resolve(
        module: SourceModule,
        track: TrackQuery,
        speculative: Boolean = false,
        priorityHead: Boolean = false,
        reuseSpeculative: Boolean = false,
        download: Boolean = false,
        picksFor: () -> Map<String, String>,
    ): Pair<ResolveResult, String?>? = runCatching {
        val picks = picksFor()
        // Account-backed sessions and explicit/manual lookups keep their existing isolation.
        val result = if (module.signIn == null) {
            val snapshot = picks.toMap()
            val servers = (module as? ServerListModule)?.servers?.map { it.url }.orEmpty()
            val key = ModuleLookup(module, track, snapshot, servers, moduleSettings(module.info.id), speculative, download)
            // Give identical read-ahead a short opportunity to finish, but never
            // make real playback wait the entire timeout on speculative work.
            // Download requests do not join playback-only speculation.
            val prepared = if (reuseSpeculative) {
                try {
                    withTimeoutOrNull(SpeculativeJoinMs) { sharedLookups.awaitPending(key.copy(speculative = true)) }
                } catch (_: CancellationException) {
                    // Read-ahead can be discarded independently of this foreground request.
                    currentCoroutineContext().ensureActive()
                    null
                }
            } else null
            if (prepared is ResolveResult.Found) prepared
            else {
                if (reuseSpeculative) sharedLookups.cancelPending(key.copy(speculative = true))
                sharedLookups.get(key) {
                    resolveBounded(module, track, snapshot, speculative, priorityHead, download)
                }
            }
        } else resolveBounded(module, track, picks, speculative, priorityHead, download)
        result to streamQuality(module, picks)
    }.onFailure {
        if (it is CancellationException) {
            // A cancelled parent must stop resolving; a provider's own timeout can still fall back.
            currentCoroutineContext().ensureActive()
        } else android.util.Log.w(Tag, "${module.info.id} failed for ${track.title}", it)
    }.getOrNull()

    /** The first compatible whole file from the download order. */
    suspend fun downloadRoute(
        track: TrackQuery?,
        skip: Set<String>,
        quality: DownloadQuality,
        providerId: String?,
    ): Route =
        walk(
            if (providerId == null) _downloadOrder.value else listOf(providerId),
            track,
            skip,
            { id -> supportsDownloadQuality(id, quality) && isUsableForDownload(id) },
            { id, module ->
                val selected = picks(id)
                val choice = qualityChoice(module)
                val option = choice?.options?.firstOrNull { option ->
                    val tier = option.id.lowercase()
                    when (quality) {
                        DownloadQuality.HIGH -> tier in setOf("high", "320", "256")
                        DownloadQuality.MEDIUM -> tier in setOf("medium", "160", "128")
                        DownloadQuality.LOW -> tier in setOf("low", "96", "64")
                        DownloadQuality.LOSSLESS -> {
                            val name = "$tier ${option.label.lowercase()}"
                            ("lossless" in name || "flac" in name || "alac" in name) && "lossy" !in name
                        }
                    }
                }
                if (choice != null && option != null) selected + (choice.id to option.id) else selected
            },
        ) { id, stream ->
            (stream.format == StreamFormat.Progressive && stream.drm == null &&
                (quality != DownloadQuality.LOSSLESS || stream.isLosslessDownload) && DeviceDecoders.canPlay(stream)).also { savable ->
                if (!savable) android.util.Log.i(Tag, "$id: ${track?.title}: can't download a ${stream.format} ${stream.codec} stream at the requested quality")
            }
        }

    private suspend fun walk(
        order: List<String>,
        track: TrackQuery?,
        skip: Set<String>,
        usable: (String) -> Boolean,
        picksFor: (id: String, module: SourceModule) -> Map<String, String>,
        accept: (id: String, stream: SourceStream) -> Boolean,
    ): Route = withContext(Dispatchers.IO) {
        // the providers worth asking, in order, up to youtube, which needs no asking
        val asked = mutableListOf<String>()
        for (id in order) {
            if (id in skip || !usable(id)) continue
            asked += id
            if (id == YouTubeId) break
        }
        // every module ahead of youtube is asked at once, so a slow one up front no longer holds up the rest; answers are still taken in order
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val answers = if (track == null) emptyMap() else asked.mapNotNull { id ->
            val module = module(id) ?: return@mapNotNull null
            val response = resolveScope.async {
                resolve(module, track, download = true) { picksFor(id, module) }
            }
            id to (module to response)
        }.toMap()
        var temporaryFailure = false
        try {
            for (id in asked) {
                if (!usable(id)) continue
                if (id == YouTubeId) return@withContext Route.YouTube
                val (module, answer) = answers[id] ?: continue
                // timed on the waiting side, so a module stuck in a call that ignores cancelling can't hold the song either
                val left = ModuleTimeoutMs - (android.os.SystemClock.elapsedRealtime() - startedAt)
                val response = try {
                    withTimeoutOrNull(left.coerceAtLeast(1L)) { answer.await() }
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                // A provider can be disabled or replaced while its lookup is in flight.
                if (!usable(id) || module(id) !== module) continue
                if (response == null) {
                    temporaryFailure = true
                    if (answer.isActive) android.util.Log.i(Tag, "$id took longer than ${ModuleTimeoutMs / 1000} s for ${track?.title}, moving on")
                    continue
                }
                val (result, quality) = response
                when (result) {
                    is ResolveResult.Found -> {
                        val matched = result.stream.matched
                        if (track != null && !TrackMatcher.isCompatible(track, matched)) {
                            android.util.Log.i(Tag, "$id: ${track.title} did not match ${matched.title}")
                            continue
                        }
                        if (!validStreamAddress(result.stream.url) || !accept(id, result.stream)) continue
                        android.util.Log.i(Tag, "$id: ${track?.title} -> ${result.stream.matched.title} (${result.stream.qualityLabel})")
                        return@withContext Route.Module(module, result.stream, quality)
                    }
                    is ResolveResult.NotFound -> android.util.Log.i(Tag, "$id: ${track?.title}: ${result.reason}")
                    is ResolveResult.Unavailable -> {
                        temporaryFailure = true
                        android.util.Log.i(Tag, "$id unavailable for ${track?.title}: ${result.reason}")
                    }
                }
            }
            Route.Exhausted(temporaryFailure)
        } finally {
            // the ones further down the order aren't needed once one has the song
            answers.values.forEach { (_, answer) -> answer.cancel() }
        }
    }

    /** every module, whatever it adds; playback only looks at the ones that add audio */
    val entries: StateFlow<List<ModuleEntry>> = registry.entries

    /** a module songs can play from; null for youtube and for modules that only add lyrics or a look */
    fun module(id: String): SourceModule? =
        (registry.module(id) as? SourceModule)?.takeIf { ModuleFeature.AudioSource in it.adds }

    fun isEnabled(id: String): Boolean = registry.isEnabled(id)

    private val _youTubeEnabled = MutableStateFlow(isEnabled(YouTubeId))

    /** youtube music isn't a module, so it has no entry: the settings watch its switch here */
    val youTubeEnabled: StateFlow<Boolean> = _youTubeEnabled.asStateFlow()

    fun setEnabled(id: String, enabled: Boolean) {
        registry.setEnabled(id, enabled)
        if (id == YouTubeId) _youTubeEnabled.value = enabled
        refreshOrders()
    }

    fun picks(id: String): Map<String, String> = registry.picks(id)

    /**
     * the picks a song plays with: with data saver on, a module's stream quality steps down to its
     * "high" option (or one below its best when it has none), and a lighter pick stays as it is
     */
    fun qualityChoice(module: SourceModule) = module.choices.firstOrNull { it.id == QualityChoice }
        ?: module.choices.firstOrNull { it.id.contains(QualityChoice, ignoreCase = true) }

    fun streamQuality(module: SourceModule, picks: Map<String, String>): String? =
        qualityChoice(module)?.let { choice ->
            val saved = picks[choice.id]
            (choice.options.firstOrNull { it.id == saved } ?: choice.options.firstOrNull())?.id
        }

    internal sealed interface PlaybackLookup {
        data class Found(val stream: SourceStream, val quality: String?) : PlaybackLookup
        data class NotFound(val reason: String) : PlaybackLookup
        data class Unavailable(val reason: String) : PlaybackLookup
        data object WrongRecording : PlaybackLookup
        data object UnsupportedAudio : PlaybackLookup
    }

    /** Shared by the player’s provider picker and the setup screen. */
    internal suspend fun lookupForPlayback(
        module: SourceModule,
        track: TrackQuery,
        option: Pair<String, String>? = null,
    ): PlaybackLookup {
        val picks = playbackPicks(module.info.id, module, option)
        return when (val result = module.resolve(track, picks)) {
            is ResolveResult.Found -> when {
                !validPlaybackStream(module, result.stream) -> PlaybackLookup.Unavailable("Invalid audio stream address")
                !TrackMatcher.isCompatible(track, result.stream.matched) -> PlaybackLookup.WrongRecording
                !DeviceDecoders.canPlay(result.stream) -> PlaybackLookup.UnsupportedAudio
                else -> PlaybackLookup.Found(result.stream, streamQuality(module, picks))
            }
            is ResolveResult.NotFound -> PlaybackLookup.NotFound(result.reason)
            is ResolveResult.Unavailable -> PlaybackLookup.Unavailable(result.reason)
        }
    }

    fun playbackPicks(id: String, module: SourceModule, requestedOption: Pair<String, String>? = null): Map<String, String> {
        val saved = picks(id)
        val requested = if (requestedOption == null) saved else saved + requestedOption
        val choice = qualityChoice(module) ?: return requested
        val quality = choice.options
        val picks = if (quality.any { it.id == requested[choice.id] }) requested else requested - choice.id
        if (!DataSaver.isActive(context)) return picks
        val cap = quality.indexOfFirst { it.id == SaverOption }.takeIf { it >= 0 } ?: 1
        val picked = quality.indexOfFirst { it.id == picks[choice.id] }.takeIf { it >= 0 } ?: 0
        if (picked >= cap || cap >= quality.size) return picks
        return picks + (choice.id to quality[cap].id)
    }

    fun setPick(id: String, choiceId: String, optionId: String) = registry.setPick(id, choiceId, optionId)

    fun refresh() {
        registry.refresh()
        refreshOrders()
    }

    private fun refreshOrders() {
        val installed = registry.all().filter { ModuleFeature.AudioSource in it.adds }.map { it.info.id }
        synchronized(this) {
            // Newly installed streaming modules must not jump ahead of a user's
            // existing priorities (including a user who put YouTube first).
            setOrder(_order.value + installed.filter { it !in _order.value })
            slotIn(installed, _downloadOrder.value, ::setDownloadOrder)
        }
    }

    // Preserve the existing separate download-order insertion policy.
    private fun slotIn(installed: List<String>, current: List<String>, save: (List<String>) -> Unit) {
        val missing = installed.filter { it !in current }
        if (missing.isEmpty()) return
        val at = current.indexOf(YouTubeId).let { if (it < 0) current.size else it }
        save(current.take(at) + missing + current.drop(at))
    }

    private fun withBundledSources(saved: List<String>): List<String> {
        val order = (saved + KnownOrder).distinct()
        val bundled = BundledAudioModules.ids + JioSaavnModule.Id
        val at = order.indexOf(YouTubeId)
        return order.take(at) + bundled.filter { it !in order } + order.drop(at)
    }

    companion object {
        private const val Tag = "SourceModules"
        // how long a module may take to find a song before the next provider in the order plays it
        private const val ModuleTimeoutMs = 12_000L
        private const val StrictReadyDeadlineMs = 4_500L
        private const val SpeculativeJoinMs = 120L
        private const val YouTubeFallbackHeadStartMs = 150L
        private const val ReadyProviderGraceMs = 500L
        private const val QualityProviderGraceMs = 3_000L
        private const val UnspecifiedLossyRank = 0
        private const val LowRank = 1
        private const val MediumRank = 2
        private const val HighRank = 3
        private const val LosslessRank = 4
        private const val HiResRank = 5
        private val BitrateTier = Regex("""(?:(?:he[- ]?aac|aac|he|mp3|opus)\s*)?(\d{2,3})(?:\s*kbps)?""")
        private val LossyCodecs = setOf("AAC", "HE-AAC", "OPUS", "MP3", "VORBIS", "E-AC-3", "AC-3", "E-AC-3 JOC", "DOLBY ATMOS")
        // the choice every module names its stream quality with, and the option data saver steps down to
        const val QualityChoice = "quality"
        private const val SaverOption = "high"
        /** youtube music in the provider order: not a module, and needs no account */
        const val YouTubeId = "youtube"

        // These built-in sources only offer lossy audio. Other modules are checked
        // against the actual stream because an advertised quality may still fall back.
        internal fun supportsDownloadQuality(id: String, quality: DownloadQuality): Boolean =
            quality != DownloadQuality.LOSSLESS || (id != YouTubeId && id != JioSaavnModule.Id)
        // modules added later (jiosaavn, link modules) aren't listed: refresh slots them in just ahead of youtube, where they get asked
        private val KnownOrder = listOf(MonochromeModule.Id, AppleMusicModule.Id, YouTubeId)
    }
}

internal val SourceStream.isLosslessDownload: Boolean
    get() = when (codec?.trim()?.uppercase()) {
        "FLAC", "ALAC" -> true
        else -> false
    }
