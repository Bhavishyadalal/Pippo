// App.kt

package com.bhavishyadalal.pippo

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.datastore.preferences.core.edit
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.svg.SvgDecoder
import coil3.request.allowHardware
import coil3.request.crossfade
import com.music.innertube.YouTube
import com.music.innertube.models.IpVersion
import com.music.innertube.models.YouTubeLocale
import com.music.kugou.KuGou
import com.bhavishyadalal.pippo.constants.*
import com.bhavishyadalal.pippo.di.ApplicationScope
import com.bhavishyadalal.pippo.i18n.AppLanguage
import com.bhavishyadalal.pippo.extensions.toEnum
import com.bhavishyadalal.pippo.utils.CrashHandler
import com.bhavishyadalal.pippo.utils.PreferencesCache
import com.bhavishyadalal.pippo.utils.cipher.CipherDeobfuscator
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.editRemovingSecrets
import com.bhavishyadalal.pippo.utils.SecretStorageException
import com.bhavishyadalal.pippo.utils.AppProxy
import com.bhavishyadalal.pippo.utils.BotDetectionMitigator
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectIndexed
import com.bhavishyadalal.pippo.utils.retryPreferenceReads
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import timber.log.Timber
import javax.inject.Inject
import com.bhavishyadalal.pippo.link.isTelevision

// how long after the launch intro the PoToken WebView may boot (Home's reveal runs ~1s)
private const val PoTokenAfterIntroMillis = 2_500L

// one character from each system fallback font titles commonly reach for: japanese, chinese, korean, emoji
private const val FallbackFontWarmup = "あ漢한😀"

@HiltAndroidApp
class App : Application(), SingletonImageLoader.Factory {

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var searchBrowseArtwork: com.bhavishyadalal.pippo.viewmodels.SearchBrowseArtwork

    @Inject
    lateinit var musicDatabase: com.bhavishyadalal.pippo.db.MusicDatabase

    // only built once a tv is paired, it pulls in the downloads
    @Inject
    lateinit var phoneLink: dagger.Lazy<com.bhavishyadalal.pippo.link.phone.PhoneLinkHost>

    override fun onCreate() {
        // before super, because that's where hilt builds the database and the player caches
        com.bhavishyadalal.pippo.importer.transfer.TransferRestore.applyPending(this)
        // the folders a move to another drive left behind, cleared once nothing has them open
        if (com.bhavishyadalal.pippo.importer.transfer.TransferRestore.isMainProcess(this)) {
            if (com.bhavishyadalal.pippo.playback.DownloadMoveJournal(this).recover()) {
                com.bhavishyadalal.pippo.playback.StoragePlaces.cleanUpLeftovers(this)
            }
        }
        super.onCreate()

        AppLanguage.initialize(this)
        CrashHandler.install(this)

        CipherDeobfuscator.initialize(this)

        if (BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "fast") {
            Timber.plant(Timber.DebugTree())
        }

        PreferencesCache.start(this, applicationScope)
        applicationScope.launch(Dispatchers.IO) {
            com.bhavishyadalal.pippo.ui.launch.LaunchGate.awaitIntro()
            kotlinx.coroutines.delay(1_250)
            try {
                searchBrowseArtwork.warmDiskCache()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                reportException(error)
            }
        }
        // tokens saved before the vault existed are sealed on the first start after the update
        applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) { (dataStore as? com.bhavishyadalal.pippo.utils.SecretPreferences)?.sealLeftovers() }
        com.bhavishyadalal.pippo.utils.NotRecommended.init(this)

        applicationScope.launch(Dispatchers.IO) {
            try {
                musicDatabase.query { purgeTimestampArtists() }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        applicationScope.launch(Dispatchers.IO) {
            // the plain 5 s crossfade used to be the default and onboarding's pick, and it never mixed a thing: anyone left on it moves to crossmix once
            try {
                if (dataStore.data.first()[CrossmixDefaultMovedKey] != true) {
                    dataStore.edit { prefs ->
                        if (prefs[CrossmixModeKey] == CrossmixMode.AUTO_CROSSFADE.name) prefs[CrossmixModeKey] = CrossmixMode.CROSSMIX.name
                        prefs[CrossmixDefaultMovedKey] = true
                    }
                }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        applicationScope.launch(Dispatchers.IO) {
            // lyrics saved by older versions are cleared once, the first time 7.1.0 runs, so every
            // song fetches them fresh. only the lyrics table is touched (songs, playlists, the
            // library and the profile stay), and lyrics someone typed in or edited by hand are kept.
            try {
                if ((dataStore.data.first()[LyricsCacheWipeKey] ?: 0) < LyricsCacheWipeGeneration) {
                    musicDatabase.clearFetchedLyrics(
                        keepProviders = listOf(
                            com.bhavishyadalal.pippo.viewmodels.LyricsMenuViewModel.USER_EDITED,
                            "Manual",
                        ),
                    )
                    dataStore.edit { it[LyricsCacheWipeKey] = LyricsCacheWipeGeneration }
                }
            } catch (e: Exception) {
                reportException(e)
            }
        }

        applicationScope.launch {
            initializeSettings()
            observeSettingsChanges()
        }

        applicationScope.launch(Dispatchers.IO) {
            // Boot BotGuard once a session id exists. Without a PoToken YouTube serves only a
            // ~32 second preview window, and paying the engine's cold start inside the playback
            // resolver stalls the first track instead.
            val ready = kotlinx.coroutines.withTimeoutOrNull(60_000) {
                while (YouTube.visitorData == null && YouTube.dataSyncId == null) {
                    kotlinx.coroutines.delay(500)
                }
                true
            }
            if (ready == true) {
                // its WebView boots on the main thread; let the launch intro and Home's reveal
                // play out first. VISIONOS streams need no token, so nothing waits on this
                com.bhavishyadalal.pippo.ui.launch.LaunchGate.awaitIntro()
                kotlinx.coroutines.delay(PoTokenAfterIntroMillis)
                com.bhavishyadalal.pippo.utils.YTPlayerUtils.preWarmPoToken()
                // the player script compiles now, so the first song doesn't wait for it
                com.bhavishyadalal.pippo.utils.YTPlayerUtils.preWarmInnerTubeX()
            }
        }

        applicationScope.launch(Dispatchers.IO) {
            // a paired device can reach this phone again as soon as mochy is up, after the intro has had the main thread
            if (isTelevision() || !com.bhavishyadalal.pippo.link.phone.PhoneLinkHost.hasPairedDevices(this@App)) return@launch
            com.bhavishyadalal.pippo.ui.launch.LaunchGate.awaitIntro()
            phoneLink.get().refresh()
            com.bhavishyadalal.pippo.link.phone.PhoneLinkService.start(this@App)
        }

        applicationScope.launch(Dispatchers.IO) {
            // Local songs whose cover file was cleared away get it back from the song's own file.
            // After the intro, so it doesn't share the disk with the first frames.
            com.bhavishyadalal.pippo.ui.launch.LaunchGate.awaitIntro()
            runCatching { com.bhavishyadalal.pippo.importer.LocalArtwork.repair(this@App, musicDatabase) }
                .onFailure { Timber.w(it, "Repairing local covers failed") }
        }

        applicationScope.launch(Dispatchers.Default) {
            // the first japanese, korean or emoji title loaded its system font inside a scroll frame (6 ms on the avd); here it loads once, off the main thread
            com.bhavishyadalal.pippo.ui.launch.LaunchGate.awaitIntro()
            runCatching { android.graphics.Paint().measureText(FallbackFontWarmup) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLanguage.refreshApplicationResources(this)
    }

    private suspend fun initializeSettings() {
        val settings = dataStore.data.retryPreferenceReads().first()
        com.bhavishyadalal.pippo.utils.OfflineMode.set(settings[OfflineModeKey] ?: false)
        com.bhavishyadalal.pippo.utils.DataSaver.attach(this)
        val locale = AppLanguage.systemLocale(this)
        val languageTag = locale.language

        YouTube.locale = YouTubeLocale(
            gl = settings[ContentCountryKey]?.takeIf { it != SYSTEM_DEFAULT }
                ?: locale.country.takeIf { it in CountryCodeToName }
                ?: "US",
            hl = settings[ContentLanguageKey]?.takeIf { it != SYSTEM_DEFAULT }
                ?: locale.language.takeIf { it in LanguageCodeToName }
                ?: languageTag.takeIf { it in LanguageCodeToName }
                ?: "en"
        )

        if (languageTag == "zh-TW") {
            KuGou.useTraditionalChinese = true
        }

        // before anything asks youtube, so the first requests already go through the proxy
        AppProxy.apply(AppProxy.configFrom(settings))

        YouTube.useLoginForBrowse = settings[UseLoginForBrowse] ?: true
        YouTube.ipVersion = settings[IpVersionKey]?.toEnum(defaultValue = IpVersion.AUTO) ?: IpVersion.AUTO
        com.bhavishyadalal.pippo.utils.YTPlayerUtils.backend =
            settings[StreamBackendKey]?.toEnum(defaultValue = StreamBackend.INNERTUBEX) ?: StreamBackend.INNERTUBEX

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "updates",
                getString(R.string.update_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.update_channel_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun observeSettingsChanges() {
        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[OfflineModeKey] ?: false }
                .distinctUntilChanged()
                .collect { com.bhavishyadalal.pippo.utils.OfflineMode.set(it) }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[VisitorDataKey] to it[InnerTubeCookieKey] }
                .distinctUntilChanged()
                .collect { (visitorData, cookie) ->
                    val revision = accountRevision.get()
                    val known = visitorData?.takeIf { it != "null" }
                    if (known != null) {
                        if (revision == accountRevision.get()) YouTube.visitorData = known
                    } else {
                        val fresh = YouTube.visitorData().getOrNull()
                        if (fresh != null) try {
                            val saved = dataStore.edit { settings ->
                                if (revision == accountRevision.get() && settings[VisitorDataKey] == visitorData && settings[InnerTubeCookieKey] == cookie) settings[VisitorDataKey] = fresh
                            }
                            if (revision == accountRevision.get() && saved[InnerTubeCookieKey] == cookie) YouTube.visitorData = saved[VisitorDataKey]
                        } catch (_: SecretStorageException) {
                            Timber.w("Couldn't securely persist the visitor session")
                        }
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[DataSyncIdKey] }
                .distinctUntilChanged()
                .collect { dataSyncId ->
                    YouTube.dataSyncId = dataSyncId?.let {
                        it.takeIf { !it.contains("||") }
                            ?: it.takeIf { it.endsWith("||") }?.substringBefore("||")
                            ?: it.substringAfter("||")
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[InnerTubeCookieKey] }
                .distinctUntilChanged()
                .collect { cookie ->
                    try {
                        YouTube.cookie = cookie
                    } catch (e: Exception) {
                        Timber.e(e, "Could not parse cookie. Clearing existing cookie.")
                        val revision = accountRevision.get()
                        forgetAccount(this@App, revision = revision, onlyIfCookie = cookie)
                    }
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[ContentCountryKey] to it[ContentLanguageKey] }
                .distinctUntilChanged()
                .collect { (contentCountry, contentLanguage) ->
                    // UI language must not silently change content preferences.
                    val systemLocale = AppLanguage.systemLocale(this@App)
                    YouTube.locale = YouTubeLocale(
                        gl = contentCountry?.takeIf { it != SYSTEM_DEFAULT }
                            ?: systemLocale.country.takeIf { it in CountryCodeToName }
                            ?: "US",
                        hl = contentLanguage?.takeIf { it != SYSTEM_DEFAULT }
                            ?: systemLocale.toLanguageTag().takeIf { it in LanguageCodeToName }
                            ?: systemLocale.language.takeIf { it in LanguageCodeToName }
                            ?: "en"
                    )
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { AppProxy.configFrom(it) }
                .distinctUntilChanged()
                .collect { config ->
                    // a new way out gets a fresh guest session too, the old one may be what youtube flagged
                    if (AppProxy.apply(config) && YouTube.cookie == null) BotDetectionMitigator.rotateGuestSession()
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[IpVersionKey] }
                .distinctUntilChanged()
                .collect { ipVersion ->
                    YouTube.ipVersion = ipVersion?.toEnum(defaultValue = IpVersion.AUTO) ?: IpVersion.AUTO
                }
        }

        applicationScope.launch(Dispatchers.IO) {
            dataStore.data.retryPreferenceReads()
                .map { it[StreamBackendKey]?.toEnum(defaultValue = StreamBackend.INNERTUBEX) ?: StreamBackend.INNERTUBEX }
                .distinctUntilChanged()
                .collectIndexed { index, backend ->
                    com.bhavishyadalal.pippo.utils.YTPlayerUtils.backend = backend
                    // a switch mid-session warms it straight away; at launch that waits for the intro, further up
                    if (index > 0) com.bhavishyadalal.pippo.utils.YTPlayerUtils.preWarmInnerTubeX()
                }
        }
    }

    @Volatile private var appImageLoader: ImageLoader? = null

    // the screen went to the background: covers decoded for it were the most the app held while music played on, so most of them go; the latest stay for coming back
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            appImageLoader?.memoryCache?.let { cache -> cache.trimToSize(cache.size / 4) }
        }
    }

    @Inject
    lateinit var downloadRequests: dagger.Lazy<com.bhavishyadalal.pippo.playback.DownloadUtil>

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val imageNetwork = com.bhavishyadalal.pippo.utils.imageHttpClient()
        return ImageLoader.Builder(this).apply {
            components {
                add(SvgDecoder.Factory())
                add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(imageNetwork))
                add(com.bhavishyadalal.pippo.utils.ArtworkCacheSettings)
                add(com.bhavishyadalal.pippo.utils.ImageRetry)
            }
            // covers ease in as they arrive; coil skips the fade for ones already in memory, so scrolling back never flickers
            crossfade(300)
            allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)

            memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            diskCache {
                val cacheSize = (com.bhavishyadalal.pippo.utils.PreferencesCache.loaded()?.get(MaxImageCacheSizeKey) ?: 512)
                    .takeIf { it > 0 } ?: 512
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil"))
                    .maxSizeBytes(cacheSize * 1024 * 1024L)
                    .build()
            }
        }.build().also { appImageLoader = it }
    }

    companion object {
        private val accountRevision = java.util.concurrent.atomic.AtomicLong()
        private val accountMutation = Mutex()
        internal fun beginAccountChange(): Long = accountRevision.incrementAndGet()
        internal fun currentAccountRevision(): Long = accountRevision.get()
        internal fun ownsAccountChange(revision: Long): Boolean = accountRevision.get() == revision
        internal suspend fun commitAccountChange(revision: Long, block: suspend () -> Unit): Boolean = accountMutation.withLock {
            if (!ownsAccountChange(revision)) return@withLock false
            block()
            ownsAccountChange(revision)
        }
        suspend fun forgetAccount(context: Context, revision: Long = beginAccountChange(), onlyIfCookie: String? = null, beforeClear: suspend () -> Unit = {}): Boolean = accountMutation.withLock {
            if (!ownsAccountChange(revision)) return@withLock false
            if (onlyIfCookie != null && context.dataStore.data.first()[InnerTubeCookieKey] != onlyIfCookie) return@withLock false
            beforeClear()
            Timber.d("forgetAccount: Starting logout process")

            Timber.d("forgetAccount: Clearing DataStore preferences")
            context.dataStore.editRemovingSecrets(InnerTubeCookieKey, VisitorDataKey, DataSyncIdKey) { settings ->
                settings.remove(InnerTubeCookieKey)
                settings.remove(VisitorDataKey)
                settings.remove(DataSyncIdKey)
                settings.remove(AccountNameKey)
                settings.remove(AccountEmailKey)
                settings.remove(AccountChannelHandleKey)
            }
            Timber.d("forgetAccount: DataStore preferences cleared")

            Timber.d("forgetAccount: Clearing YouTube object auth state")
            Timber.d("forgetAccount: Clearing cached authentication values")
            YouTube.cookie = null
            YouTube.visitorData = null
            YouTube.dataSyncId = null
            Timber.d("forgetAccount: Cached authentication values cleared")

            Timber.d("forgetAccount: Clearing WebView CookieManager")
            withContext(Dispatchers.Main) {
                android.webkit.CookieManager.getInstance().apply {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        suspendCancellableCoroutine<Unit> { continuation ->
                            removeAllCookies { if (continuation.isActive) continuation.resume(Unit) }
                        }
                        flush()
                    }
                }
            }
            Timber.d("forgetAccount: Logout process complete")
            ownsAccountChange(revision)
        }
    }
}
