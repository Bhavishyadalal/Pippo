// ModulesViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.media.MediaDrm
import android.media.NotProvisionedException
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.modules.validPlaybackStream
import com.mochyy.mochymusic.utils.followAppProxy
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.ItemListModule
import com.mochyy.mochymusic.module.ItemProblem
import com.mochyy.mochymusic.module.ItemsAdded
import com.mochyy.mochymusic.module.LyricsModule
import com.mochyy.mochymusic.module.MetadataModule
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ModuleItem
import com.mochyy.mochymusic.module.ModuleServer
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.ServerListModule
import com.mochyy.mochymusic.module.ServerProblem
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.StreamDrm
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.constants.DownloadQuality
import com.mochyy.mochymusic.modules.CatalogModule
import com.mochyy.mochymusic.modules.ModuleCatalog
import com.mochyy.mochymusic.modules.ModuleRegistry
import com.mochyy.mochymusic.modules.SourceModules
import com.mochyy.mochymusic.modules.web.WebModule
import com.music.innertube.models.SongItem
import org.json.JSONObject
import com.mochyy.mochymusic.playback.custom.WidevineDrm
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** the modules settings: each module's account, switch, choices and settings, its test, ordering, and adding new ones */
@HiltViewModel
class ModulesViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val modules: SourceModules,
    private val registry: ModuleRegistry,
    private val moduleCatalog: ModuleCatalog,
) : ViewModel() {

    val entries = modules.entries

    /** the provider order: module ids and "youtube" */
    val order = modules.order

    /** reorders only the providers a page shows, the switched-off modules it hides keep their places */
    fun setVisibleOrder(ids: List<String>) = modules.setVisibleOrder(ids)

    /** the order downloads are looked for in, apart from the one songs play in */
    val downloadOrder = modules.downloadOrder

    fun setVisibleDownloadOrder(ids: List<String>, onResult: (Boolean) -> Unit) {
        val app = context.applicationContext as com.mochyy.mochymusic.App
        val deadline = android.os.SystemClock.elapsedRealtime() + 10_000L
        val requested = ids.toList()
        app.applicationScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val saved = try {
                kotlinx.coroutines.withContext(downloadOrderWriter) {
                    modules.commitVisibleDownloadOrder(requested, deadline)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                onResult(false)
                throw error
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Download provider order save failed")
                false
            }
            onResult(saved)
            if (!saved && android.os.SystemClock.elapsedRealtime() < deadline + 5_000L)
                android.widget.Toast.makeText(app, com.mochyy.mochymusic.R.string.pippo_settings_save_failed,
                android.widget.Toast.LENGTH_LONG).show()
        }
    }



    val downloadQuality = com.mochyy.mochymusic.playback.DownloadQualitySettings.observe(context)

    fun setDownloadQuality(quality: DownloadQuality) =
        com.mochyy.mochymusic.playback.DownloadQualitySettings.select(context, quality)

    /** YouTube Music's switch; it's not a module, so it isn't in [entries] */
    val youTubeEnabled = modules.youTubeEnabled

    fun isUsable(id: String): Boolean = modules.isUsable(id)

    fun nameOf(id: String): String = modules.nameOf(id)

    fun qualityChoice(module: SourceModule) = modules.qualityChoice(module)

    private val _steps = MutableStateFlow<List<DiagnosticStep>>(emptyList())
    val steps: StateFlow<List<DiagnosticStep>> = _steps.asStateFlow()

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    // true while a check-server or check-account press is waiting on the service
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _servers = MutableStateFlow<List<ModuleServer>>(emptyList())
    val servers: StateFlow<List<ModuleServer>> = _servers.asStateFlow()

    private val _items = MutableStateFlow<List<ModuleItem>>(emptyList())
    val items: StateFlow<List<ModuleItem>> = _items.asStateFlow()

    private var testJob: Job? = null
    private var signedIn = false
    private var signInRevision = 0L
    private var signInJob: Job? = null

    // the module being updated right now, for its button's spinner
    private val _updating = MutableStateFlow<String?>(null)
    val updating: StateFlow<String?> = _updating.asStateFlow()

    // the module whose source is being asked for a newer copy by hand
    private val _checkingUpdate = MutableStateFlow<String?>(null)
    val checkingUpdate: StateFlow<String?> = _checkingUpdate.asStateFlow()

    init {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                modules.refresh()
                registry.checkUpdates(force = false)
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Module metadata refresh failed")
            }
        }
    }

    /** asks one module's github project or link for a newer copy right now */
    fun checkUpdate(id: String) {
        if (_checkingUpdate.value != null) return
        _checkingUpdate.value = id
        viewModelScope.launch {
            runCatching { registry.checkUpdates(force = true, only = id) }
            modules.refresh()
            _checkingUpdate.value = null
        }
    }

    /** puts the newer copy in place; gives back what the check came to, so a problem can be said */
    suspend fun update(id: String): ModuleRegistry.LinkCheck {
        _updating.value = id
        val result = runCatching { registry.update(id) }.getOrDefault(ModuleRegistry.LinkCheck.Unreachable)
        modules.refresh()
        _updating.value = null
        return result
    }

    fun setEnabled(id: String, on: Boolean) = modules.setEnabled(id, on)

    /** puts a look above the others that are on, so what it brings wins where they meet */
    fun raise(id: String) {
        registry.raise(id)
        modules.refresh()
    }

    fun setPick(id: String, choiceId: String, optionId: String) = modules.setPick(id, choiceId, optionId)

    /** one of the module's own settings; a look that's on changes with it */
    fun setField(id: String, fieldId: String, value: String) = registry.setField(id, fieldId, value)

    /** Audio rows share the streaming order. The registry still controls other module features. */
    fun reorder(ids: List<String>, looks: Boolean) {
        val all = entries.value.associateBy { it.id }
        val shown = ids.distinct().filter { it in all }
        if (shown.isEmpty()) return
        if (!looks) {
            val audio = shown.filter { all.getValue(it).adds(ModuleFeature.AudioSource) }
            if (audio.size > 1) setVisibleOrder(audio)
        }
        val shownIds = shown.toSet()
        val others = all.keys.filterNot { it in shownIds }
        registry.setOrder(if (looks) others + shown else shown + others)
    }

    // ---- the test's song search ----

    private val _found = MutableStateFlow<List<SongItem>>(emptyList())
    val found: StateFlow<List<SongItem>> = _found.asStateFlow()

    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private var searchJob: Job? = null

    /** looks songs up on youtube music to test the module with, the latest query wins */
    fun searchSongs(query: String) {
        searchJob?.cancel()
        _found.value = emptyList()
        _searching.value = query.isNotBlank()
        if (query.isBlank()) return
        searchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(350)
            val items = searchModuleTestSongs(query)
            currentCoroutineContext().ensureActive()
            _found.value = items
            _searching.value = false
        }
    }

    fun signOut(id: String) {
        testJob?.cancel()
        registry.module(id)?.signOut()
        modules.setEnabled(id, false)
        _steps.value = emptyList()
    }

    fun verify(id: String) {
        if (_checking.value) return
        _checking.value = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { registry.module(id)?.verifyAccount() }
                modules.refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("ModulesViewModel", "Couldn't verify module account", error)
            } finally {
                _checking.value = false
            }
        }
    }

    // ---- a module's servers ----

    fun loadServers(id: String) {
        _servers.value = (registry.module(id) as? ServerListModule)?.servers.orEmpty()
    }

    /** checks the link and adds the server it finds; null once it's in, otherwise why not */
    suspend fun addServer(id: String, link: String): ServerProblem? {
        val module = registry.module(id) as? ServerListModule ?: return ServerProblem.NotAServer
        val problem = withContext(Dispatchers.IO) { runCatching { module.addServer(link) }.getOrDefault(ServerProblem.Unreachable) }
        loadServers(id)
        modules.refresh()
        return problem
    }

    fun removeServer(id: String, url: String) {
        (registry.module(id) as? ServerListModule)?.removeServer(url)
        loadServers(id)
        modules.refresh()
    }

    // ---- what people added to a module ----

    /** what adding to a module's list came to, for the sheet to say */
    sealed interface ItemsOutcome {
        data class Added(val names: List<String>) : ItemsOutcome
        /** it was a web module and nothing the module could use, so it went in on its own like "find more sources" would add it */
        data class AddedAsModule(val name: String) : ItemsOutcome
        data class Problem(val problem: ItemProblem) : ItemsOutcome
    }

    fun loadItems(id: String) {
        _items.value = (registry.module(id) as? ItemListModule)?.items.orEmpty()
    }

    suspend fun addItemsZip(id: String, uri: android.net.Uri): ItemsOutcome {
        val module = registry.module(id) as? ItemListModule ?: return ItemsOutcome.Problem(ItemProblem.NothingFound)
        val (name, bytes) = withContext(Dispatchers.IO) { registry.readFile(uri, MaxItemsZipBytes) } ?: return ItemsOutcome.Problem(ItemProblem.NotAZip)
        if (bytes.size > MaxItemsZipBytes) return ItemsOutcome.Problem(ItemProblem.TooBig)
        val added = withContext(Dispatchers.IO) { runCatching { module.addZip(name, bytes) }.getOrDefault(ItemsAdded.Problem(ItemProblem.Broken)) }
        return settleItems(id, added, fallBackOn = setOf(ItemProblem.NothingFound)) { registry.checkZip(uri) }
    }

    suspend fun addItemsLink(id: String, link: String): ItemsOutcome {
        val module = registry.module(id) as? ItemListModule ?: return ItemsOutcome.Problem(ItemProblem.NothingFound)
        val added = withContext(Dispatchers.IO) { runCatching { module.addLink(link) }.getOrDefault(ItemsAdded.Problem(ItemProblem.Unreachable)) }
        // a web module's own link often answers nothing at its root, only at its manifest.json
        return settleItems(id, added, fallBackOn = setOf(ItemProblem.NothingFound, ItemProblem.Unreachable)) { registry.check(link) }
    }

    fun removeItem(id: String, itemId: String) {
        (registry.module(id) as? ItemListModule)?.removeItem(itemId)
        loadItems(id)
        modules.refresh()
    }

    // something that plays over plain http is a web module, so when the module found nothing it could use it goes in that way, switched off like any new module
    private suspend fun settleItems(
        id: String,
        added: ItemsAdded,
        fallBackOn: Set<ItemProblem>,
        asWebModule: suspend () -> ModuleRegistry.LinkCheck,
    ): ItemsOutcome {
        loadItems(id)
        modules.refresh()
        if (added is ItemsAdded.Added) return ItemsOutcome.Added(added.names)
        val problem = (added as ItemsAdded.Problem).problem
        if (problem !in fallBackOn) return ItemsOutcome.Problem(problem)
        val check = try {
            asWebModule()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return ItemsOutcome.Problem(problem)
        }
        if (check !is ModuleRegistry.LinkCheck.Ready || check.base == null || install(check) == null) {
            return ItemsOutcome.Problem(problem)
        }
        return ItemsOutcome.AddedAsModule(check.name)
    }

    /** a header from the sign-in page; [onDone] runs once, when the account is in */
    fun onSignInHeader(id: String, name: String, value: String, url: String, onDone: (AccountState) -> Unit) {
        val module = registry.module(id) ?: return
        if (signedIn || !module.onSignInHeader(name, value, url)) return
        signedIn = true
        val revision = signInRevision
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            val verified = withContext(Dispatchers.IO) {
                try { module.verifyAccount() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
            currentCoroutineContext().ensureActive()
            if (revision != signInRevision) return@launch
            val state = verified ?: module.accountState()
            if (state is AccountState.SignedIn) modules.setEnabled(id, true) else modules.refresh()
            if (revision == signInRevision) onDone(state)
        }
    }

    fun resetSignIn(): Long {
        signInJob?.cancel()
        signInJob = null
        signedIn = false
        return ++signInRevision
    }

    fun ownsSignIn(revision: Long): Boolean = revision == signInRevision

    fun endSignIn(revision: Long) {
        if (ownsSignIn(revision)) resetSignIn()
    }

    /** what the import's musickit probe read off music.apple.com: the same two tokens the web player sends as headers */
    fun onApplePageProbe(id: String, raw: String?, onDone: (AccountState) -> Unit) {
        if (raw.isNullOrBlank() || raw == "null") return
        val tokens = runCatching { JSONObject(raw) }.getOrNull() ?: return
        tokens.optString("dev").takeIf { it.length > 20 && it != "null" }?.let {
            onSignInHeader(id, "authorization", "Bearer $it", AppleApi, onDone)
        }
        tokens.optString("user").takeIf { it.length > 20 && it != "null" }?.let {
            onSignInHeader(id, "media-user-token", it, AppleApi, onDone)
        }
    }

    /** apple also keeps the user token as a cookie on music.apple.com */
    fun onAppleCookies(id: String, cookies: String?, onDone: (AccountState) -> Unit) {
        cookies?.split(';')?.forEach { pair ->
            if (pair.substringBefore('=').trim().equals("media-user-token", ignoreCase = true)) {
                onSignInHeader(id, "media-user-token", pair.substringAfter('=').trim(), "https://music.apple.com/", onDone)
            }
        }
    }

    // ---- finding and adding modules ----

    suspend fun check(link: String): ModuleRegistry.LinkCheck = registry.check(link)

    suspend fun checkZip(uri: android.net.Uri): ModuleRegistry.LinkCheck = registry.checkZip(uri)

    /** adds a checked module, switched off so nothing changes until the user turns it on; gives back its id, null when a zip's code wouldn't start */
    suspend fun install(ready: ModuleRegistry.LinkCheck.Ready): String? {
        // a zip's pictures and fonts are unpacked on the way in, and its code is copied and started
        val id = withContext(Dispatchers.IO) { registry.install(ready) }
        modules.refresh()
        return id
    }

    /** a module's skin (its player, font and pages), when it brings one */
    fun skinOf(id: String): com.mochyy.mochymusic.modules.skin.ModuleSkin? =
        (registry.module(id) as? com.mochyy.mochymusic.modules.skin.SkinSource)?.skin

    fun remove(id: String) {
        registry.remove(id)
        modules.refresh()
    }

    suspend fun catalog(): Result<List<CatalogModule>> = moduleCatalog.load()

    /** everything the module adds, tried with [track]: its song (with the license and a real decode), its lyrics, its song info */
    fun runTest(id: String, track: TrackQuery) {
        val any = registry.module(id) ?: return
        testJob?.cancel()
        _steps.value = emptyList()
        _testing.value = true
        testJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (ModuleFeature.Lyrics in any.adds && any is LyricsModule) testLyrics(any, track)
                if (ModuleFeature.Metadata in any.adds && any is MetadataModule) testMetadata(any, track)
                val module = modules.module(id)
                if (module == null) return@launch
                // the picks a song really plays with, so data saver's lighter stream is what gets tested
                val diagnosticJob = currentCoroutineContext()[Job]
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        module.diagnose(track, modules.playbackPicks(id, module)) { step ->
                            if (diagnosticJob?.isActive == true) report(step)
                        }
                    }
                        .getOrElse { e ->
                            currentCoroutineContext().ensureActive()
                            report(DiagnosticStep("Error", false, e.message ?: e.javaClass.simpleName))
                            null
                        }
                }
                val stream = (result as? ResolveResult.Found)?.stream
                if (stream != null && (!validPlaybackStream(module, stream) ||
                        !TrackMatcher.isCompatible(track, stream.matched))) {
                    report(DiagnosticStep("Play", false, "Invalid stream or mismatched recording"))
                    return@launch
                }
                val drm = stream?.drm as? StreamDrm.Widevine
                var licensed = stream != null && drm == null
                if (drm != null) {
                    report(DiagnosticStep("License", null, "Asking for a license on this phone…"))
                    val outcome = withContext(Dispatchers.IO) { runCatching { checkWidevine(drm) } }
                    licensed = outcome.isSuccess
                    report(
                        outcome.fold(
                            onSuccess = { DiagnosticStep("License", true, it) },
                            onFailure = { DiagnosticStep("License", false, it.message ?: it.javaClass.simpleName) },
                        )
                    )
                }
                // a license alone isn't proof: Apple's enhanced streams licensed fine and then
                // decrypted nothing, so the test ends by really decoding the start of the song
                if (stream != null && licensed) {
                    report(DiagnosticStep("Play", null, "Decoding the start of the song, muted…"))
                    val outcome = runCatching {
                        try {
                            checkPlayback(stream)
                        } catch (denied: AudioDenied) {
                            if (module !is WebModule || !module.rejectWebStream(stream.url)) throw denied
                            report(DiagnosticStep("Play", null, "HTTP ${denied.code} · Requesting a fresh stream…"))
                            val retry = withContext(Dispatchers.IO) {
                                modules.lookupForPlayback(module, track)
                            }
                            val alternate = (retry as? SourceModules.PlaybackLookup.Found)?.stream ?: throw denied
                            report(DiagnosticStep("Stream", true, alternate.qualityLabel))
                            checkPlayback(alternate)
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    report(
                        outcome.fold(
                            onSuccess = { DiagnosticStep("Play", true, it) },
                            onFailure = { DiagnosticStep("Play", false, it.message ?: it.javaClass.simpleName) },
                        )
                    )
                }
                modules.refresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                report(DiagnosticStep("Error", false, error.message ?: error.javaClass.simpleName))
            } finally {
                // A cancelled test must not clear the busy indicator of its replacement.
                if (testJob === currentCoroutineContext()[Job]) _testing.value = false
            }
        }
        testJob?.start()
    }

    private suspend fun testLyrics(module: LyricsModule, track: TrackQuery) {
        report(DiagnosticStep(StepLyrics, null, "Asking ${module.info.name} for the lyrics…"))
        val lyrics = withContext(Dispatchers.IO) { runCatching { module.lyrics(track) } }
        report(
            lyrics.fold(
                onSuccess = { text ->
                    val lines = text?.lines()?.map { it.replace(LrcTime, "").trim() }?.filter { it.isNotEmpty() }.orEmpty()
                    val timed = text?.let { LrcTime.containsMatchIn(it) } == true
                    if (lines.isEmpty()) DiagnosticStep(StepLyrics, false, "No lyrics for “${track.title}”")
                    else DiagnosticStep(StepLyrics, true, "${lines.size} ${if (timed) "timed" else "plain"} lines · “${lines.first()}”")
                },
                onFailure = { DiagnosticStep(StepLyrics, false, it.message ?: it.javaClass.simpleName) },
            )
        )
    }

    private suspend fun testMetadata(module: MetadataModule, track: TrackQuery) {
        report(DiagnosticStep(StepInfo, null, "Asking ${module.info.name} about the song…"))
        val found = withContext(Dispatchers.IO) { runCatching { module.metadata(track) } }
        report(
            found.fold(
                onSuccess = { info ->
                    if (info == null) return@fold DiagnosticStep(StepInfo, false, "Nothing about “${track.title}”")
                    val facts = listOfNotNull(
                        info.genres.firstOrNull(),
                        info.releaseDate,
                        info.album,
                        info.writers.takeIf { it.isNotEmpty() }?.let { "written by ${it.joinToString(", ")}" },
                        info.label,
                        info.about?.let { "says what it's about" },
                    )
                    DiagnosticStep(StepInfo, true, facts.joinToString(" · ").ifBlank { "An answer with nothing in it" })
                },
                onFailure = { DiagnosticStep(StepInfo, false, it.message ?: it.javaClass.simpleName) },
            )
        )
    }

    private fun report(step: DiagnosticStep) {
        // release builds drop Timber; this shows in `adb logcat -s ModuleTest`
        if (step.ok != null) android.util.Log.i("ModuleTest", "${if (step.ok == true) "OK" else "FAIL"} ${step.name}: ${step.detail}")
        val list = _steps.value.toMutableList()
        val at = list.indexOfFirst { it.name == step.name }
        if (at >= 0) list[at] = step else list += step
        _steps.value = list
    }

    private class AudioDenied(val code: Int) :
        java.io.IOException("Audio server denied playback (HTTP $code)")

    /**
     * Plays the stream in a throwaway, muted player until two seconds have been decoded: the
     * whole path playback takes (playlist, segments, DRM sessions, the decoder), nothing faked.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun checkPlayback(stream: com.mochyy.mochymusic.module.SourceStream): String {
        val drm = stream.drm as? StreamDrm.Widevine
        val origin = stream.url.toHttpUrlOrNull()
        val http = OkHttpClient.Builder().followAppProxy().addNetworkInterceptor { chain ->
            val request = chain.request()
            // Add provider headers only on the original origin, including on
            // manifest and segment requests. Redirects may point elsewhere.
            if (origin != null && request.url.scheme == origin.scheme &&
                request.url.host == origin.host && request.url.port == origin.port
            ) {
                val builder = request.newBuilder()
                stream.headers.forEach { (name, value) -> builder.header(name, value) }
                chain.proceed(builder.build())
            } else chain.proceed(request)
        }.build()
        val factory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(
                context, androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(http)
            )
        )
        if (drm != null) factory.setDrmSessionManagerProvider { WidevineDrm.sessionManager(drm.license) }
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(context).setMediaSourceFactory(factory).build()
        var error: androidx.media3.common.PlaybackException? = null
        try {
            player.volume = 0f
            var audioAdvanced = false
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                    audioAdvanced = true
                }
            })
            player.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
                    error = e
                }
            })
            val item = androidx.media3.common.MediaItem.Builder()
                .setUri(stream.url)
                .apply {
                    if (stream.format == StreamFormat.Hls) setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
                    if (stream.format == StreamFormat.Dash) setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD)
                    if (drm != null) setDrmConfiguration(
                        androidx.media3.common.MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID).setMultiSession(true).build()
                    )
                }
                .build()
            player.setMediaItem(item)
            player.prepare()
            player.play()
            val deadline = android.os.SystemClock.elapsedRealtime() + 20_000
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                error?.let { e ->
                    val causes = generateSequence<Throwable>(e) { it.cause }.take(16).toList()
                    val status = causes.filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()?.responseCode
                    if (status != null && (status == 401 || status == 403)) throw AudioDenied(status)
                    throw java.io.IOException(status?.let { "Audio server responded with HTTP $it" } ?: e.errorCodeName)
                }
                val ended = player.playbackState == androidx.media3.common.Player.STATE_ENDED
                if (audioAdvanced && player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) &&
                    (player.currentPosition >= 2_000 || ended)
                ) return "Audio output started (${stream.qualityLabel})"
                if (ended) throw java.io.IOException("Stream ended without audio output")
                kotlinx.coroutines.delay(200)
            }
            throw java.io.IOException("Didn't start playing within 20 s")
        } finally {
            player.release()
        }
    }

    /**
     * Opens a Widevine session on the device's own CDM and has every key of the stream licensed,
     * the same exchange playback makes, without playing anything.
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun checkWidevine(drm: StreamDrm.Widevine): String {
        val mediaDrm = MediaDrm(C.WIDEVINE_UUID)
        var session: ByteArray? = null
        try {
            val level = runCatching { mediaDrm.getPropertyString("securityLevel") }.getOrNull()
            session = try {
                mediaDrm.openSession()
            } catch (e: NotProvisionedException) {
                val request = mediaDrm.provisionRequest
                mediaDrm.provideProvisionResponse(WidevineDrm.provision(request.defaultUrl, request.data))
                mediaDrm.openSession()
            }
            drm.initData.forEach { pssh ->
                val request = mediaDrm.getKeyRequest(session, pssh, "audio/mp4", MediaDrm.KEY_TYPE_STREAMING, null)
                mediaDrm.provideKeyResponse(session, drm.license.acquire(request.data))
            }
            return "Licensed on this phone (Widevine ${level ?: "?"}, ${drm.initData.size} keys)"
        } finally {
            session?.let { runCatching { mediaDrm.closeSession(it) } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) mediaDrm.close() else @Suppress("DEPRECATION") mediaDrm.release()
        }
    }

    private companion object {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val downloadOrderWriter = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)
        const val AppleApi = "https://amp-api.music.apple.com/"
        const val StepLyrics = "Lyrics"
        const val StepInfo = "Song info"
        val LrcTime = Regex("""\[\d{1,2}:\d{2}(?:[.:]\d{1,3})?]""")
        // a zip for a module's list is read no further than this, the same ceiling the js modules put on one
        const val MaxItemsZipBytes = 25 * 1024 * 1024
    }
}
