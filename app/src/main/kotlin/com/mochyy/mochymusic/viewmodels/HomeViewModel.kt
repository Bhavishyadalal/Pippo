// HomeViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.Artist
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import kotlinx.coroutines.flow.combine
import com.music.innertube.models.WatchEndpoint
import com.music.innertube.models.BrowseEndpoint
import com.music.innertube.models.YTItem
import com.music.innertube.models.filterExplicit
import com.music.innertube.models.filterVideoSongs
import com.music.innertube.models.filterYoutubeShorts
import com.music.innertube.models.filterAiGenerated
import com.music.innertube.models.isAiGeneratedText
import com.music.innertube.models.looksAiGenerated
import com.music.innertube.pages.ChartsPage
import com.music.innertube.pages.ExplorePage
import com.music.innertube.pages.HomePage
import com.music.innertube.pages.ArtistPage
import com.music.innertube.utils.completed
import com.mochyy.mochymusic.constants.DisableAiFilterKey
import com.mochyy.mochymusic.constants.HideExplicitKey
import com.mochyy.mochymusic.constants.HideVideoSongsKey
import com.mochyy.mochymusic.constants.HideYoutubeShortsKey
import com.mochyy.mochymusic.constants.OfflineModeKey
import com.mochyy.mochymusic.constants.InnerTubeCookieKey
import com.mochyy.mochymusic.constants.QuickPicks
import com.mochyy.mochymusic.constants.QuickPicksKey
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.Album
import com.mochyy.mochymusic.db.entities.LocalItem
import com.mochyy.mochymusic.db.entities.Playlist
import com.mochyy.mochymusic.db.entities.Song
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.db.entities.SpeedDialItem
import com.mochyy.mochymusic.extensions.filterVideoSongs
import com.mochyy.mochymusic.extensions.toEnum
import com.mochyy.mochymusic.models.ArtistGroup
import com.mochyy.mochymusic.models.SimilarRecommendation
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.PlayerConnection
import com.mochyy.mochymusic.utils.ArtistVideos
import com.mochyy.mochymusic.utils.FeedVideoKind
import com.mochyy.mochymusic.utils.HomeVideo
import com.mochyy.mochymusic.utils.NotRecommended
import com.mochyy.mochymusic.utils.SongVersions
import com.mochyy.mochymusic.utils.SyncUtils
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import com.mochyy.mochymusic.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import com.mochyy.mochymusic.constants.LastPlayedLikedSongsTimeKey
import com.mochyy.mochymusic.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import kotlin.random.Random

data class DailyDiscoverItem(
    val seed: Song,
    val recommendation: YTItem,
    val relatedEndpoint: BrowseEndpoint?
)

@kotlinx.serialization.Serializable
data class CommunityPlaylistItem(
    val playlist: PlaylistItem,
    val songs: List<SongItem>
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext val context: Context,
    val database: MusicDatabase,
    val syncUtils: SyncUtils,
    musicImportService: com.mochyy.mochymusic.importer.MusicImportService,
) : ViewModel() {
    private val homeFeedCache = HomeFeedCache(context)

    val isRefreshing = MutableStateFlow(false)
    val isLoading = MutableStateFlow(false)
    val homeLoadFailed = MutableStateFlow(false)
    val isRandomizing = MutableStateFlow(false)

    private val quickPicksEnum = context.dataStore.data.map {
        it[QuickPicksKey].toEnum(QuickPicks.QUICK_PICKS)
    }.distinctUntilChanged()

    val quickPicks = MutableStateFlow<List<LocalItem>?>(null)
    val dailyDiscover = MutableStateFlow<List<DailyDiscoverItem>?>(null)
    val forgottenFavorites = MutableStateFlow<List<Song>?>(null)
    val keepListening = MutableStateFlow<List<LocalItem>?>(null)
    val similarRecommendations = MutableStateFlow<List<SimilarRecommendation>?>(null)
    val accountPlaylists = MutableStateFlow<List<PlaylistItem>?>(null)
    val localPlaylists = MutableStateFlow<List<com.mochyy.mochymusic.db.entities.Playlist>?>(null)

    /**
     * A new install's hero: one song from each artist picked in onboarding, until there's history.
     * Null while it's still being asked for (the hero keeps its bones), empty when there's nothing
     * to ask (history already, offline) or the asking failed.
     */
    val starterSongs = MutableStateFlow<List<StarterSong>?>(null)

    /** Library artists (onboarding's picks on a new install), for the hero before there's any history. */
    val libraryArtists = database.artists(com.mochyy.mochymusic.constants.ArtistSortType.CREATE_DATE, true)
        .map { artists -> artists.filter { it.artist.isYouTubeArtist }.take(5) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Lazily, emptyList())
    val homePage = MutableStateFlow<HomePage?>(null)
    val explorePage = MutableStateFlow<ExplorePage?>(null)
    val communityPlaylists = MutableStateFlow<List<CommunityPlaylistItem>?>(null)
    val selectedChip = MutableStateFlow<HomePage.Chip?>(null)
    private val previousHomePage = MutableStateFlow<HomePage?>(null)

    val recentlyPlayed = MutableStateFlow<List<LocalItem>?>(null)

    val mostPlayedSongsForHome = MutableStateFlow<List<Song>?>(null)

    val recentHistorySongs = MutableStateFlow<List<Song>?>(null)

    val artistListItems = MutableStateFlow<List<ArtistGroup>?>(null)

    val allTimeHits = MutableStateFlow<List<YTItem>?>(null)

    val liveShows = MutableStateFlow<List<HomeVideo>?>(null)
    val musicVideos = MutableStateFlow<List<HomeVideo>?>(null)

    /** "Because you like", "More like", genre and new-release rows, in the order Home shows them */
    val homeCategories = MutableStateFlow<List<HomeCategory>?>(null)
    private val categoryParts = ConcurrentHashMap<HomeCategory.Kind, List<HomeCategory>>()

    /** YouTube's own all-video shelves in the feed, by section index */
    val feedVideoKinds: StateFlow<Map<Int, FeedVideoKind>> = homePage
        .map { page ->
            page?.sections.orEmpty()
                .mapIndexedNotNull { index, section ->
                    ArtistVideos.feedShelfKind(section.title, section.items)?.let { index to it }
                }
                .toMap()
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    // the feed's other all-video shelves, already turned into banners: cleaning each title builds a regex, which hitched the frame the row scrolled in
    val feedVideoRows: StateFlow<Map<Int, List<HomeVideo>>> = homePage
        .map { page ->
            page?.sections.orEmpty()
                .mapIndexedNotNull { index, section ->
                    if (ArtistVideos.feedShelfKind(section.title, section.items) != FeedVideoKind.Other) return@mapIndexedNotNull null
                    index to section.items.filterIsInstance<SongItem>().map(ArtistVideos::feedVideo)
                }
                .toMap()
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    // YouTube's "Live performances" and "Music videos for you" fold into Home's rows of the same
    // name, so each shows once
    val liveRow: StateFlow<List<HomeVideo>?> = combine(liveShows, homePage, feedVideoKinds) { own, page, kinds ->
        ArtistVideos.merge(own, feedVideos(page, kinds, FeedVideoKind.Live))
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val musicVideoRow: StateFlow<List<HomeVideo>?> = combine(musicVideos, homePage, feedVideoKinds) { own, page, kinds ->
        ArtistVideos.merge(own, feedVideos(page, kinds, FeedVideoKind.MusicVideos))
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun feedVideos(page: HomePage?, kinds: Map<Int, FeedVideoKind>, kind: FeedVideoKind): List<HomeVideo> =
        page?.sections.orEmpty().flatMapIndexed { index, section ->
            if (kinds[index] == kind) section.items.filterIsInstance<SongItem>().map(ArtistVideos::feedVideo) else emptyList()
        }

    // one fetch per artist page per load, shared by every row that reads one
    private val artistPages = ConcurrentHashMap<String, Deferred<ArtistPage?>>()
    @Volatile private var settingsGeneration = 0L
    private fun clearArtistPages() {
        artistPages.values.forEach { it.cancel() }
        artistPages.clear()
    }
    private fun settingsSnapshot() = listOf(
        context.dataStore.get(HideExplicitKey, false), context.dataStore.get(HideVideoSongsKey, false),
        context.dataStore.get(HideYoutubeShortsKey, true), hidesAi(),
        context.dataStore.get(OfflineModeKey, false), context.dataStore.get(InnerTubeCookieKey, ""),
        context.dataStore.get(com.mochyy.mochymusic.constants.ContentCountryKey, ""),
        context.dataStore.get(com.mochyy.mochymusic.constants.ContentLanguageKey, ""),
    )

    // Settings invalidation and visible state publication share the Main dispatcher.
    private suspend fun publishCurrent(generation: Long, settings: List<Any?>, publish: () -> Unit) {
        withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (generation == settingsGeneration && settings == settingsSnapshot()) publish()
        }
    }

    private suspend fun artistPage(id: String): ArtistPage? {
        val generation = settingsGeneration
        val snapshot = settingsSnapshot()
        val work = artistPages.computeIfAbsent(id) {
            viewModelScope.async(Dispatchers.IO) { YouTube.artist(id).getOrNull() }
        }
        val page = try {
            work.await()
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            artistPages.remove(id, work)
            return null
        } catch (error: Exception) {
            artistPages.remove(id, work)
            throw error
        }
        currentCoroutineContext().ensureActive()
        if (page == null) artistPages.remove(id, work)
        return page.takeIf { generation == settingsGeneration && snapshot == settingsSnapshot() }
    }

    private val recommender = HomeRecommender(database, ::artistPage)
    private val signals = ListeningSignals(context)

    val allLocalItems = MutableStateFlow<List<LocalItem>>(emptyList())
    val allYtItems = MutableStateFlow<List<YTItem>>(emptyList())

    val lastPlayedSong = database.recentEvents(1)
        .map { it.firstOrNull()?.song?.toMediaMetadata() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    val speedDialItems: StateFlow<List<YTItem>> =
        combine(
            database.speedDialDao.getAll(),
            keepListening,
            quickPicks
        ) { pinned, keepListening, quick ->
            val pinnedItems = pinned.map { it.toYTItem() }
            val filled = pinnedItems.toMutableList()
            val targetSize = 27

            if (filled.size < targetSize) {

                keepListening?.let { k ->
                    val needed = targetSize - filled.size
                    val available = k.filter { item ->
                        filled.none { p -> p.id == item.id }
                    }.mapNotNull { item ->
                        when (item) {
                            is Song -> SongItem(
                                id = item.id,
                                title = item.title,
                                artists = item.artists.map { Artist(name = it.name, id = it.id) },
                                thumbnail = item.thumbnailUrl ?: "",
                                explicit = false
                            )
                            is Album -> AlbumItem(
                                browseId = item.id,
                                playlistId = item.album.playlistId ?: "",
                                title = item.title,
                                artists = item.artists.map { Artist(name = it.name, id = it.id) },
                                year = item.album.year,
                                thumbnail = item.thumbnailUrl ?: ""
                            )
                            is com.mochyy.mochymusic.db.entities.Playlist -> com.music.innertube.models.PlaylistItem(
                                id = item.id,
                                title = item.title,
                                author = Artist(name = "Local Playlist", id = null),
                                songCountText = item.songCount.toString() + " songs",
                                thumbnail = item.thumbnails.firstOrNull() ?: "",
                                playEndpoint = null,
                                shuffleEndpoint = null,
                                radioEndpoint = null
                            )
                            else -> null
                        }
                    }
                    filled.addAll(available.take(needed))
                }
            }

            if (filled.size < targetSize) {

                quick?.let { q ->
                    val needed = targetSize - filled.size
                    val available = q.filter { item ->
                        filled.none { p -> p.id == item.id }
                    }.mapNotNull { item ->
                        when (item) {
                            is Song -> SongItem(
                                id = item.id,
                                title = item.title,
                                artists = item.artists.map { Artist(name = it.name, id = it.id) },
                                thumbnail = item.thumbnailUrl ?: "",
                                explicit = false
                            )
                            is com.mochyy.mochymusic.db.entities.Playlist -> com.music.innertube.models.PlaylistItem(
                                id = item.id,
                                title = item.title,
                                author = Artist(name = "Local Playlist", id = null),
                                songCountText = item.songCount.toString() + " songs",
                                thumbnail = item.thumbnails.firstOrNull() ?: "",
                                playEndpoint = null,
                                shuffleEndpoint = null,
                                radioEndpoint = null
                            )
                            else -> null
                        }
                    }
                    filled.addAll(available.take(needed))
                }
            }

            filled.take(targetSize)
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    suspend fun getRandomItem(): YTItem? {
        try {
            isRandomizing.value = true

            kotlinx.coroutines.delay(1000)

            val userSongs = mutableListOf<YTItem>()
            val otherSources = mutableListOf<YTItem>()

            quickPicks.value?.let { items ->
                items.forEach { item ->
                    when (item) {
                        is Song -> userSongs.add(SongItem(
                            id = item.id,
                            title = item.title,
                            artists = item.artists.map { Artist(name = it.name, id = it.id) },
                            thumbnail = item.thumbnailUrl ?: "",
                            explicit = false
                        ))
                        is com.mochyy.mochymusic.db.entities.Playlist -> otherSources.add(com.music.innertube.models.PlaylistItem(
                            id = item.id,
                            title = item.title,
                            author = Artist(name = "Local Playlist", id = null),
                            songCountText = item.songCount.toString() + " songs",
                            thumbnail = item.thumbnails.firstOrNull() ?: "",
                            playEndpoint = null,
                            shuffleEndpoint = null,
                            radioEndpoint = null
                        ))
                        else -> {}
                    }
                }
            }

            keepListening.value?.let { items ->
                items.forEach { item ->
                    when (item) {
                        is Song -> userSongs.add(SongItem(
                            id = item.id,
                            title = item.title,
                            artists = item.artists.map { Artist(name = it.name, id = it.id) },
                            thumbnail = item.thumbnailUrl ?: "",
                            explicit = false
                        ))
                        is Album -> otherSources.add(AlbumItem(
                            browseId = item.id,
                            playlistId = item.album.playlistId ?: "",
                            title = item.title,
                            artists = item.artists.map { Artist(name = it.name, id = it.id) },
                            year = item.album.year,
                            thumbnail = item.thumbnailUrl ?: ""
                        ))
                        else -> {}
                    }
                }
            }

            otherSources.addAll(allYtItems.value)

            val item = if (userSongs.isNotEmpty() && (otherSources.isEmpty() || Random.nextFloat() < 0.8f)) {
                userSongs.distinctBy { it.id }.shuffled().firstOrNull()
            } else {
                otherSources.distinctBy { it.id }.shuffled().firstOrNull()
            } ?: userSongs.firstOrNull() ?: otherSources.firstOrNull()

            return item
        } finally {
            isRandomizing.value = false
        }
    }

    val accountName = MutableStateFlow("Guest")
    val accountImageUrl = MutableStateFlow<String?>(null)

    fun togglePin(item: YTItem) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                database.toggleSpeedDial(SpeedDialItem.fromYTItem(item))
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                timber.log.Timber.w(error, "Pin change failed")
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    com.mochyy.mochymusic.ui.component.TopToaster.error(context.getString(R.string.lib_action_failed))
                }
            }
        }
    }

    private suspend fun getDailyDiscover() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)

        val playEvents = database.events().first()
        val likedSongs = database.likedSongsByCreateDateAsc().first()
        val recent = playEvents.map { it.song }.distinctBy { it.id }
        if (recent.isEmpty() && likedSongs.isEmpty()) return

        // seeds from three directions, so the cards don't all orbit one song: something you liked,
        // something you play all the time, something you played just now. one seed per artist.
        val playCounts = playEvents.groupingBy { it.song.id }.eachCount()
        val mostPlayed = recent.sortedByDescending { playCounts[it.id] ?: 0 }
        val hidden = NotRecommended.songs
        val seeds = buildList<Song> {
            fun takeFrom(songs: List<Song>, count: Int) {
                songs.shuffled()
                    .filter { song ->
                        song.id !in hidden &&
                            none { it.id == song.id } &&
                            none { it.artists.firstOrNull()?.id == song.artists.firstOrNull()?.id }
                    }
                    .take(count)
                    .forEach { add(it) }
            }
            takeFrom(likedSongs, 2)
            takeFrom(mostPlayed.take(20), 2)
            takeFrom(recent.take(15), 2)
            if (size < 5) takeFrom(recent, 5 - size)
        }

        // anything you've already heard isn't much of a discovery
        val heard = recent.mapTo(HashSet()) { it.id }
        val hideAi = hidesAi()
        val items = java.util.Collections.synchronizedList(mutableListOf<DailyDiscoverItem>())

        kotlinx.coroutines.coroutineScope {
            seeds.map { seed ->
                launch(Dispatchers.IO) {
                    val endpoint = YouTube.next(WatchEndpoint(videoId = seed.id)).getOrNull()?.relatedEndpoint
                    if (endpoint != null) {
                        YouTube.related(endpoint).onSuccess { page ->
                            val candidates = page.songs.filter { item ->
                                item.id != seed.id && item.id !in hidden &&
                                    !(hideVideoSongs && item.isVideoSong) &&
                                    !(hideExplicit && item.explicit) &&
                                    !(hideAi && item.looksAiGenerated())
                            }
                            val recommendation = candidates.filter { it.id !in heard }.shuffled().firstOrNull()
                                ?: candidates.shuffled().firstOrNull()

                            if (recommendation != null) {
                                items.add(
                                    DailyDiscoverItem(
                                        seed = seed,
                                        recommendation = recommendation,
                                        relatedEndpoint = endpoint
                                    )
                                )
                            }
                        }
                    }
                }
            }.forEach { it.join() }
        }

        // an empty result means the requests failed, not that there is nothing to show. one card
        // per artist, so a single act can't take over the hero.
        val found = items.toList()
            .distinctBy { it.recommendation.id }
            .distinctBy { (it.recommendation as? SongItem)?.artists?.firstOrNull()?.name ?: it.recommendation.id }
        publishCurrent(generation, settings) {
            if (found.isNotEmpty()) dailyDiscover.value = found.shuffled()
        }
    }

    private suspend fun getQuickPicks(generation: Long, settings: List<Any?>) {
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        when (quickPicksEnum.first()) {
            QuickPicks.QUICK_PICKS -> {
                val thirtyDaysAgo = System.currentTimeMillis() - 86400000L * 30L
                val topSongs = database.mostPlayedSongs(fromTimeStamp = thirtyDaysAgo, limit = 20)
                    .first()
                    .filterVideoSongs(hideVideoSongs)
                    .filterNot { it.id in NotRecommended }

                val fresh = topSongs.distinctBy { it.id }.take(20)
                publishCurrent(generation, settings) { quickPicks.value = fresh }
            }
            QuickPicks.LAST_LISTEN -> {
                val song = database.recentEvents(1).first().firstOrNull()?.song
                if (song != null && database.hasRelatedSongs(song.id)) {
                    val hideAi = hidesAi()
                    val fresh = database.getRelatedSongs(song.id).first().filterVideoSongs(hideVideoSongs)
                        .filterNot { it.id in NotRecommended || (hideAi && it.looksAiGenerated()) }.shuffled().take(20)
                    publishCurrent(generation, settings) { quickPicks.value = fresh }
                } else publishCurrent(generation, settings) { quickPicks.value = emptyList() }
            }
        }
    }

    private suspend fun getCommunityPlaylists() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        val fromTimeStamp = System.currentTimeMillis() - 86400000L * 7 * 4
        val artistSeeds = database.mostPlayedArtists(fromTimeStamp, limit = 10).first()
            .filter { it.artist.isYouTubeArtist }
            .shuffled().take(3)
        val songSeeds = database.mostPlayedSongs(fromTimeStamp, limit = 5).first()
            .shuffled().take(2)

        val candidatePlaylists = java.util.Collections.synchronizedList(mutableListOf<PlaylistItem>())

        kotlinx.coroutines.coroutineScope {
            artistSeeds.map { seed ->
                launch(Dispatchers.IO) {
                    artistPage(seed.id)?.let { page ->
                        page.sections.forEach { section ->
                            section.items.filterIsInstance<PlaylistItem>().forEach { playlist ->
                                if (playlist.author?.name != "YouTube Music" &&
                                    playlist.author?.name != "YouTube" &&
                                    playlist.author?.name != "Playlist" &&
                                    playlist.author?.name != seed.artist.name &&
                                    !playlist.id.startsWith("RD") &&
                                    !playlist.id.startsWith("OLAK")
                                ) {
                                    candidatePlaylists.add(playlist)
                                }
                            }
                        }
                    }
                }
            }

            songSeeds.map { seed ->
                launch(Dispatchers.IO) {
                    val endpoint = YouTube.next(WatchEndpoint(videoId = seed.id)).getOrNull()?.relatedEndpoint
                    if (endpoint != null) {
                        YouTube.related(endpoint).onSuccess { page ->
                            page.playlists.forEach { playlist ->
                                if (playlist.author?.name != "YouTube Music" &&
                                    playlist.author?.name != "YouTube" &&
                                    playlist.author?.name != "Playlist" &&
                                    !playlist.id.startsWith("RD") &&
                                    !playlist.id.startsWith("OLAK")
                                ) {
                                    candidatePlaylists.add(playlist)
                                }
                            }
                        }
                    }
                }
            }
        }

        val uniqueCandidates = candidatePlaylists.distinctBy { it.id }.shuffled().take(5)

        val playlists = java.util.Collections.synchronizedList(mutableListOf<CommunityPlaylistItem>())

        kotlinx.coroutines.coroutineScope {
            uniqueCandidates.map { playlist ->
                launch(Dispatchers.IO) {
                    YouTube.playlist(playlist.id).onSuccess { page ->
                        val songs = page.songs.take(10)
                        if (songs.isNotEmpty()) {

                            val songCountText = page.playlist.songCountText ?: playlist.songCountText
                            val updatedPlaylist = playlist.copy(songCountText = songCountText)
                            playlists.add(CommunityPlaylistItem(updatedPlaylist, songs))
                        }
                    }
                }
            }.forEach { it.join() }
        }

        // a failed fetch used to overwrite the cached section (and the cache itself) with nothing,
        // which is how "From the community" vanished until the next lucky refresh
        val hideAi = hidesAi()
        val kept = playlists.mapNotNull { item ->
            if (hideAi && item.playlist.looksAiGenerated()) return@mapNotNull null
            item.copy(songs = item.songs.filterAiGenerated(hideAi)).takeIf { it.songs.isNotEmpty() }
        }
        publishCurrent(generation, settings) {
            if (kept.isNotEmpty()) communityPlaylists.value = kept.shuffled()
        }
    }

    private suspend fun loadRecentlyPlayed(generation: Long, settings: List<Any?>) {
        val songs = database.recentlyPlayedSongs(limit = 8).first()
        val albums = database.recentlyPlayedAlbums(limit = 6).first()
        val playlists = database.recentlyPlayedPlaylists(limit = 6).first()

        val merged = mutableListOf<LocalItem>()
        val maxLen = maxOf(songs.size, albums.size, playlists.size)
        for (i in 0 until maxLen) {
            songs.getOrNull(i)?.let { merged.add(it) }
            albums.getOrNull(i)?.let { merged.add(it) }
            playlists.getOrNull(i)?.let { merged.add(it) }
        }

        val lastPlayedLikedSongs = context.dataStore.get(LastPlayedLikedSongsTimeKey, 0L)
        if (System.currentTimeMillis() - lastPlayedLikedSongs < 86400000L * 7) {
            val likedCount = database.likedSongsCount().first()
            val likedPlaylistEntity = com.mochyy.mochymusic.db.entities.Playlist(
                playlist = com.mochyy.mochymusic.db.entities.PlaylistEntity(id = "liked", name = context.getString(R.string.liked), thumbnailUrl = likedCoverImage()),
                songCount = likedCount,
                songThumbnails = listOf()
            )
            merged.removeAll { it.id == "liked" }
            merged.add(0, likedPlaylistEntity)
        }

        publishCurrent(generation, settings) { recentlyPlayed.value = merged.take(15) }
    }

    private suspend fun loadMostPlayedForHome(generation: Long, settings: List<Any?>) {
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        val thirtyDaysAgo = System.currentTimeMillis() - 86400000L * 30L
        val fresh = database.mostPlayedSongs(fromTimeStamp = thirtyDaysAgo, limit = 20)
            .first()
            .filterVideoSongs(hideVideoSongs)
            .distinctBy { it.id }
            .take(20)
        publishCurrent(generation, settings) { mostPlayedSongsForHome.value = fresh }
    }

    private suspend fun loadRecentHistory(generation: Long, settings: List<Any?>) {
        val fresh = database.recentEvents(15).first().map { it.song }
        publishCurrent(generation, settings) { recentHistorySongs.value = fresh }
    }

    private suspend fun loadAllTimeHits() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()

        var page = YouTube.getChartsPage().onFailure { reportException(it) }.getOrNull()
        var section = page?.sections?.firstOrNull { it.chartType == ChartsPage.ChartType.TOP }
            ?: page?.sections?.firstOrNull { it.items.isNotEmpty() }
        if (section == null) {
            delay(1500)
            page = YouTube.getChartsPage().onFailure { reportException(it) }.getOrNull()
            section = page?.sections?.firstOrNull { it.chartType == ChartsPage.ChartType.TOP }
                ?: page?.sections?.firstOrNull { it.items.isNotEmpty() }
        }
        // a chart is a list of songs here, even when YouTube ranks the videos
        val hits = section?.items?.distinctBy { it.id }?.filterAiGenerated(hidesAi())?.take(20)?.let { SongVersions.preferSongs(it) }
        publishCurrent(generation, settings) {
            if (!hits.isNullOrEmpty()) allTimeHits.value = hits
        }
    }

    /**
     * "Live Shows" and "Music Videos for You": the Videos and Live performances shelves off the pages
     * of the artists you've played most this month, a few each, dealt out one artist at a time
     */
    private suspend fun loadArtistVideos() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        // the same switch that keeps video versions out of every other list
        if (context.dataStore.get(HideVideoSongsKey, false)) {
            publishCurrent(generation, settings) {
                liveShows.value = null
                musicVideos.value = null
            }
            return
        }
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)

        val fromTimeStamp = System.currentTimeMillis() - 86400000L * 30
        val artists = database.mostPlayedArtists(fromTimeStamp, limit = 10).first()
            .filter { it.artist.isYouTubeArtist }
            .sortedByDescending { it.timeListened ?: 0 }
            .take(6)
        if (artists.isEmpty()) return

        val perArtist = coroutineScope {
            artists.map { artist ->
                async(Dispatchers.IO) {
                    val shelves = ArtistVideos.shelves(artistPage(artist.id)?.sections.orEmpty())
                    // a few of each artist's six most popular, so a refresh doesn't show the same three
                    fun pick(videos: List<SongItem>) = videos.filterExplicit(hideExplicit)
                        .take(6).shuffled().take(3)
                        .map { ArtistVideos.homeVideo(it, artist.artist.name) }
                    pick(shelves.liveShows) to pick(shelves.musicVideos)
                }
            }.awaitAll()
        }

        val live = ArtistVideos.interleave(perArtist.map { it.first }, limit = 12).distinctBy { it.item.id }
        val liveIds = live.mapTo(HashSet()) { it.item.id }
        val official = ArtistVideos.interleave(
            perArtist.map { (_, videos) -> videos.filterNot { it.item.id in liveIds } },
            limit = 12,
        ).distinctBy { it.item.id }

        // nothing back (offline mid-load, a hiccup) keeps what's already on screen
        publishCurrent(generation, settings) {
            if (live.isNotEmpty()) liveShows.value = live
            if (official.isNotEmpty()) musicVideos.value = official
        }
    }

    /** Home's recommendation rows. each kind shows as soon as it's ready rather than waiting on the slowest */
    private suspend fun loadCategories() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val profile = recommender.profile(signals)
        val artistSeeds = profile.topArtists.take(8).shuffled().take(3)

        supervisorScope {
            launchSafely {
                publishCategories(
                    HomeCategory.Kind.BecauseYouLike,
                    recommender.becauseYouLike(profile, profile.songSeeds.take(4), hideExplicit), generation, settings,
                )
            }
            launchSafely {
                publishCategories(
                    HomeCategory.Kind.MoreLikeArtist,
                    recommender.moreLike(profile, artistSeeds, hideExplicit), generation, settings,
                )
            }
            launchSafely {
                val genres = recommender.genres(profile, hideExplicit)
                publishCategories(HomeCategory.Kind.YourGenre, genres.copy(rows = genres.rows.filter { it.kind == HomeCategory.Kind.YourGenre }), generation, settings)
                publishCategories(HomeCategory.Kind.NewGenre, genres.copy(rows = genres.rows.filter { it.kind == HomeCategory.Kind.NewGenre }), generation, settings)
            }
            launchSafely {
                publishCategories(HomeCategory.Kind.NewFromArtists, recommender.newFromArtists(profile, hideExplicit), generation, settings)
            }
        }
    }

    // Only a complete successful response may clear a previously visible row.
    // Partial successes update the rows that were actually returned.
    private suspend fun publishCategories(kind: HomeCategory.Kind, found: CategoryBatch, generation: Long, settings: List<Any?>) {
        publishCurrent(generation, settings) {
            val hideAi = hidesAi()
            val rows = found.rows.mapNotNull { row -> row.copy(items = row.items.filterAiGenerated(hideAi)).takeIf { it.items.isNotEmpty() } }
            if (found.complete) {
                if (rows.isEmpty()) categoryParts.remove(kind) else categoryParts[kind] = rows
            } else if (found.rows.isNotEmpty()) {
                val returned = found.rows.mapTo(HashSet()) { it.id }
                val merged = categoryParts[kind].orEmpty().filterNot { it.id in returned } + rows
                if (merged.isEmpty()) categoryParts.remove(kind) else categoryParts[kind] = merged
            }
            homeCategories.value = HomeRecommender.arrange(categoryParts.toMap())
        }
    }

    private suspend fun loadLocalDataPhase() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)

        getQuickPicks(generation, settings)
        loadRecentlyPlayed(generation, settings)
        loadMostPlayedForHome(generation, settings)
        loadRecentHistory(generation, settings)

        val forgotten = database.forgottenFavorites().first().distinctBy { it.id }
            .filterVideoSongs(hideVideoSongs).shuffled().take(20)

        val fromTimeStamp = System.currentTimeMillis() - 86400000L * 7 * 2
        val keepListeningSongs = database.mostPlayedSongs(fromTimeStamp, limit = 15, offset = 5).first()
            .filterVideoSongs(hideVideoSongs).shuffled().take(10)
        val keepListeningAlbums = database.mostPlayedAlbums(fromTimeStamp, limit = 8, offset = 2).first()
            .filter { it.album.thumbnailUrl != null }.shuffled().take(5)
        val keepListeningArtists = database.mostPlayedArtists(fromTimeStamp).first()
            .filter { it.artist.isYouTubeArtist && it.artist.thumbnailUrl != null }.shuffled().take(5)

        val mostPlayedSongsIds = keepListeningSongs.map { it.id }
        val playlists = database.playlistsByUpdatedDateAsc().first()
        val matchingPlaylistIds = if (mostPlayedSongsIds.isNotEmpty()) {
            database.playlistIdsContainingSongs(mostPlayedSongsIds).toSet()
        } else emptySet()
        val keepListeningPlaylists = playlists
            .filter { it.id in matchingPlaylistIds }
            .shuffled().take(3)

        val listeningItems = (keepListeningSongs + keepListeningAlbums + keepListeningArtists + keepListeningPlaylists).shuffled().toMutableList()

        val lastPlayedLikedSongs = context.dataStore.get(LastPlayedLikedSongsTimeKey, 0L)
        if (System.currentTimeMillis() - lastPlayedLikedSongs < 86400000L * 7) {
            val likedCount = database.likedSongsCount().first()
            val likedPlaylistEntity = com.mochyy.mochymusic.db.entities.Playlist(
                playlist = com.mochyy.mochymusic.db.entities.PlaylistEntity(id = "liked", name = context.getString(R.string.liked), thumbnailUrl = likedCoverImage()),
                songCount = likedCount,
                songThumbnails = listOf()
            )
            listeningItems.removeAll { it.id == "liked" }
            listeningItems.add(0, likedPlaylistEntity)
        }

        publishCurrent(generation, settings) {
            forgottenFavorites.value = forgotten
            keepListening.value = listeningItems
            localPlaylists.value = playlists.distinctBy { it.id }
            allLocalItems.value = (quickPicks.value.orEmpty() + forgotten + listeningItems)
                .filter { it is Song || it is Album || it is com.mochyy.mochymusic.db.entities.Playlist }
        }
    }

    private suspend fun loadSimilarRecommendations() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        val fromTimeStamp = System.currentTimeMillis() - 86400000L * 7 * 2
        val hidden = NotRecommended.songs

        coroutineScope {
            val artistDeferreds = database.mostPlayedArtists(fromTimeStamp, limit = 15).first()
                .filter { it.artist.isYouTubeArtist }
                .shuffled().take(4)
                .map { artist ->
                    async(Dispatchers.IO) {
                        val items = mutableListOf<YTItem>()
                        artistPage(artist.id)?.let { page ->
                            page.sections.takeLast(3).forEach { section -> items += section.items }
                        }
                        SimilarRecommendation(
                            title = artist,
                            items = items
                                .distinctBy { item -> item.id }
                                .filterExplicit(hideExplicit)
                                .filterVideoSongs(hideVideoSongs)
                                .filterNot { it.id in hidden }
                                .shuffled()
                                .take(12)
                                .ifEmpty { return@async null }
                        )
                    }
                }

            val songDeferreds = database.mostPlayedSongs(fromTimeStamp, limit = 15).first()
                .filter { it.album != null }
                .shuffled().take(3)
                .map { song ->
                    async(Dispatchers.IO) {
                        val endpoint = YouTube.next(WatchEndpoint(videoId = song.id)).getOrNull()?.relatedEndpoint
                            ?: return@async null
                        val page = YouTube.related(endpoint).getOrNull() ?: return@async null
                        SimilarRecommendation(
                            title = song,
                            items = (page.songs.shuffled().take(10) +
                                    page.albums.shuffled().take(5) +
                                    page.artists.shuffled().take(3) +
                                    page.playlists.shuffled().take(3))
                                .distinctBy { it.id }
                                .filterExplicit(hideExplicit)
                                .filterVideoSongs(hideVideoSongs)
                                .filterNot { it.id in hidden }
                                .shuffled()
                                .ifEmpty { return@async null }
                        )
                    }
                }

            val albumDeferreds = database.mostPlayedAlbums(fromTimeStamp, limit = 10).first()
                .filter { it.album.thumbnailUrl != null }
                .shuffled().take(2)
                .map { album ->
                    async(Dispatchers.IO) {
                        val items = mutableListOf<YTItem>()
                        YouTube.album(album.id).onSuccess { page ->
                            page.otherVersions.let { items += it }
                        }
                        album.artists.firstOrNull()?.id?.let { artistId ->
                            artistPage(artistId)?.let { page ->
                                page.sections.lastOrNull()?.items?.let { items += it }
                            }
                        }
                        SimilarRecommendation(
                            title = album,
                            items = items
                                .distinctBy { it.id }
                                .filterExplicit(hideExplicit)
                                .filterVideoSongs(hideVideoSongs)
                                .filterNot { it.id in hidden }
                                .shuffled()
                                .take(10)
                                .ifEmpty { return@async null }
                        )
                    }
                }

            val results = (artistDeferreds + songDeferreds + albumDeferreds).awaitAll()
            val nonNullResults = results.filterNotNull()
            // nothing came back: keep what the artist list already shows
            if (nonNullResults.isEmpty()) return@coroutineScope
            val hideAi = hidesAi()
            val recommendations = nonNullResults
                .mapNotNull { row -> row.copy(items = row.items.filterAiGenerated(hideAi)).takeIf { it.items.isNotEmpty() } }
                .ifEmpty { return@coroutineScope }
                .shuffled()
            publishCurrent(generation, settings) { similarRecommendations.value = recommendations }

            data class GroupAccumulator(
                var artistId: String?,
                var artistName: String,
                var artistThumbnailUrl: String?,
                val items: MutableList<YTItem> = mutableListOf(),
            )

            val groups = linkedMapOf<String, GroupAccumulator>()
            fun addToGroup(key: String, name: String, thumbnailUrl: String?, id: String?, item: YTItem?) {
                val group = groups.getOrPut(key) { GroupAccumulator(id, name, thumbnailUrl) }
                if (thumbnailUrl != null && group.artistThumbnailUrl == null) group.artistThumbnailUrl = thumbnailUrl
                if (item != null && group.items.none { it.id == item.id }) group.items.add(item)
            }

            nonNullResults.forEach { rec ->
                val seed = rec.title
                rec.items.forEach { item ->
                    when {
                        item is ArtistItem -> addToGroup(item.id, item.title, item.thumbnail, item.id, null)
                        seed is com.mochyy.mochymusic.db.entities.Artist -> addToGroup(seed.id, seed.title, seed.thumbnailUrl, seed.id, item)
                        else -> {
                            val itemArtist = when (item) {
                                is SongItem -> item.artists.firstOrNull()
                                is AlbumItem -> item.artists?.firstOrNull()
                                else -> null
                            }
                            if (itemArtist?.name != null) {
                                addToGroup(itemArtist.id ?: itemArtist.name, itemArtist.name, null, itemArtist.id, item)
                            }
                        }
                    }
                }
            }

            val artistGroups = groups.values
                .filter { it.items.isNotEmpty() }
                .map {
                    ArtistGroup(
                        artistName = it.artistName,
                        artistId = it.artistId,
                        artistThumbnailUrl = it.artistThumbnailUrl,
                        items = it.items.take(5)
                    )
                }
                .shuffled()
                .take(15)
            publishCurrent(generation, settings) { artistListItems.value = artistGroups }
        }
    }

    private suspend fun loadStarterSongs() {
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        if (database.eventCount().first() > 0) {
            publishCurrent(generation, settings) { starterSongs.value = emptyList() }
            return
        }
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val picked = database.artists(com.mochyy.mochymusic.constants.ArtistSortType.CREATE_DATE, true).first()
            .filter { it.artist.isYouTubeArtist }
            .take(5)
        try {
            val fresh = coroutineScope {
                picked.map { artist ->
                    async {
                        // an artist page leads with its top songs; one of the first few, so a
                        // reinstall doesn't greet you with the very same card
                        val top = artistPage(artist.id)?.sections.orEmpty().firstNotNullOfOrNull { section ->
                            section.items.filterIsInstance<SongItem>().filterExplicit(hideExplicit).takeIf { it.isNotEmpty() }
                        } ?: return@async null
                        StarterSong(
                            song = top.take(3).random(),
                            artistName = artist.artist.name,
                            artistThumbnail = artist.artist.thumbnailUrl,
                        )
                    }
                }.awaitAll().filterNotNull()
            }
            publishCurrent(generation, settings) { starterSongs.value = fresh }
        } finally {
            publishCurrent(generation, settings) { if (starterSongs.value == null) starterSongs.value = emptyList() }
        }
    }

    // the setting stores the filter being switched off, so it's on until someone turns it off
    private fun hidesAi() = !context.dataStore.get(DisableAiFilterKey, false)

    // the same check for a song already in the database, which has names rather than a youtube item
    private fun Song.looksAiGenerated() =
        isAiGeneratedText(song.title) || isAiGeneratedText(song.albumName) || artists.any { isAiGeneratedText(it.name) }

    private fun isCommunityOrTrendingSection(title: String): Boolean {
        val titleLower = title.lowercase()
        return "trending" in titleLower || "community" in titleLower
    }

    private val secondaryHomeSlots = Semaphore(3)

    private suspend fun loadNetworkDataPhase(owner: Long) {
        val settings = settingsSnapshot()
        val generation = settingsGeneration
        val requestCookie = YouTube.cookie
        if (requestCookie.orEmpty() != context.dataStore.get(InnerTubeCookieKey, "")) return
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        val hideYoutubeShorts = context.dataStore.get(HideYoutubeShortsKey, true)
        val hideAi = hidesAi()
        val hidden = NotRecommended.songs

        // each source on its own: one failing request must not cancel the others (that took whole
        // sections down with it), and an unexpected throw shouldn't reach the crash handler
        supervisorScope {
            launchSecondary { loadStarterSongs() }
            launchSecondary { getDailyDiscover() }
            launchSecondary { getCommunityPlaylists() }
            launchSecondary { loadSimilarRecommendations() }
            launchSafely {
                YouTube.home().onSuccess { page ->
                    val filteredSections = page.sections.mapNotNull { section ->
                        if (isCommunityOrTrendingSection(section.title)) return@mapNotNull null
                        val filteredItems = section.items
                            .filterExplicit(hideExplicit)
                            .filterVideoSongs(hideVideoSongs)
                            .filterYoutubeShorts(hideYoutubeShorts)
                            .filterAiGenerated(hideAi).distinctBy { it.id }
                            .filterNot { it.id in hidden }
                        if (filteredItems.isEmpty()) null else section.copy(items = filteredItems)
                    }
                    if (generation == settingsGeneration && settings == settingsSnapshot())
                        publishDefaultFeed(page.copy(sections = filteredSections), owner, requestCookie, generation, settings)
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    reportException(error)
                    withContext(Dispatchers.Main.immediate) {
                        if (owner == pageGeneration && desiredChip == null &&
                            generation == settingsGeneration && settings == settingsSnapshot()) {
                            restoreContinuation()
                            homeLoadFailed.value = true
                        }
                    }
                }
            }
            launchSecondary {
                YouTube.explore().onSuccess { page ->
                    val filtered = page.copy(
                        newReleaseAlbums = page.newReleaseAlbums.filterExplicit(hideExplicit)
                    )
                    publishCurrent(generation, settings) { explorePage.value = filtered }
                }.onFailure { reportException(it) }
            }
            launchSecondary { loadAllTimeHits() }
            launchSecondary { loadArtistVideos() }
            launchSecondary { loadCategories() }
            if (YouTube.cookie != null) {
                launchSecondary { loadAccountPlaylists() }
            }
        }

        publishCurrent(generation, settings) {
            allYtItems.value = similarRecommendations.value?.flatMap { it.items }.orEmpty() +
                homePage.value?.sections?.flatMap { it.items }.orEmpty()
        }
    }

    private fun CoroutineScope.launchSecondary(block: suspend () -> Unit) =
        launchSafely { secondaryHomeSlots.withPermit { block() } }

    private fun CoroutineScope.launchSafely(block: suspend () -> Unit) = launch(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportException(e)
        }
    }

    private val refreshRequests = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val refreshLock = Any()
    private var pendingManualRefresh = false
    @Volatile private var loadingHome = false
    @Volatile private var activeHomePass: Job? = null

    private fun load(manual: Boolean = false) {
        synchronized(refreshLock) {
            if (manual) {
                pendingManualRefresh = true
                isRefreshing.value = true
            }
            refreshRequests.trySend(Unit)
        }
    }

    private fun startRefreshWorker() = viewModelScope.launch(Dispatchers.IO) {
        for (request in refreshRequests) {
            synchronized(refreshLock) { pendingManualRefresh = false }
            loadingHome = true
            val generation = settingsGeneration
            val settings = settingsSnapshot()
            try {
                listeningRefresh.lock()
                try {
                    supervisorScope {
                        val pass = async { loadOnce(generation, settings) }
                        activeHomePass = pass
                        try { pass.await() } finally { activeHomePass = null }
                    }
                } finally {
                    listeningRefresh.unlock()
                }
            } catch (error: CancellationException) {
                // A settings change may cancel just the pass, not the refresh worker.
                currentCoroutineContext().ensureActive()
            } catch (error: Exception) {
                publishCurrent(generation, settings) { homeLoadFailed.value = true }
                reportException(error)
            } finally {
                loadingHome = false
                // A cancelled older pass must not dismiss the next pass's skeleton.
                publishCurrent(generation, settings) {
                    keepListening.compareAndSet(null, emptyList())
                    starterSongs.compareAndSet(null, emptyList())
                    isLoading.value = false
                    synchronized(refreshLock) {
                        if (!pendingManualRefresh) isRefreshing.value = false
                    }
                }
            }
        }
    }

    private suspend fun loadOnce(generation: Long, settings: List<Any?>) {
        val owner = withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (generation != settingsGeneration || settings != settingsSnapshot()) return@withContext null
            homeLoadFailed.value = false
            isLoading.value = true
            signals.markRefreshed()
            clearArtistPages()
            if (desiredChip == null && selectedChip.value == null) {
                invalidatePage(resetTokens = false)
                // Keep the old page usable if refresh fails. Retire its history
                // only when we actually publish a new feed.
                deferContinuation(homePage.value)
            }
            pageGeneration
        } ?: return

        try {
            loadLocalDataPhase()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            publishCurrent(generation, settings) { homeLoadFailed.value = true }
            reportException(error)
        }
        // A local query failure must not suppress online Home or keep the skeleton forever.
        publishCurrent(generation, settings) { keepListening.compareAndSet(null, emptyList()) }

        val proceed = withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (generation != settingsGeneration || settings != settingsSnapshot()) false
            else {
                YouTube.cookie = context.dataStore.get(InnerTubeCookieKey, "").takeIf { it.isNotEmpty() }
                true
            }
        }
        if (!proceed) return
        if (!context.dataStore.get(OfflineModeKey, false)) {
            loadNetworkDataPhase(owner)
        } else publishCurrent(generation, settings) {
            starterSongs.compareAndSet(null, emptyList())
        }
        publishCurrent(generation, settings) { lastLoadAt = SystemClock.elapsedRealtime() }
    }

    private val _pagingFailed = MutableStateFlow(false)
    val pagingFailed: StateFlow<Boolean> = _pagingFailed

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore

    // Page admission and publication live on Main; slow optional work stays off-main.
    private var pageGeneration = 0L
    private var desiredChip: HomePage.Chip? = null
    private var chipJob: Job? = null
    private var pagingJob: Job? = null
    private val consumedTokens = mutableSetOf<String>()

    private var previousTokens = emptySet<String>()

    // A preview cannot be paged until enrichment finishes, but a different
    // filter may interrupt that work and then fail or restore this same page.
    private var deferredContinuation: String? = null

    private fun deferContinuation(page: HomePage?, token: String? = page?.continuation) {
        deferredContinuation = token
        homePage.value = if (page?.continuation == null) page else page.copy(continuation = null)
    }

    private fun restoreContinuation() {
        deferredContinuation?.let { token -> homePage.value = homePage.value?.copy(continuation = token) }
        deferredContinuation = null
    }

    private fun invalidatePage(resetTokens: Boolean = true) {
        if (resetTokens) deferredContinuation = null else restoreContinuation()
        pageGeneration++
        chipJob?.cancel()
        pagingJob?.cancel()
        chipJob = null
        pagingJob = null
        _isLoadingMore.value = false
        if (resetTokens) {
            consumedTokens.clear()
            previousTokens = emptySet()
        }
        _pagingFailed.value = false
    }

    private fun filteredHomeSections(sections: List<HomePage.Section>, defaultFeed: Boolean): List<HomePage.Section> {
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val hideVideo = context.dataStore.get(HideVideoSongsKey, false)
        val hideShorts = context.dataStore.get(HideYoutubeShortsKey, true)
        val hideAi = hidesAi()
        val hidden = NotRecommended.songs
        return sections.mapNotNull { section ->
            if (defaultFeed && isCommunityOrTrendingSection(section.title)) return@mapNotNull null
            val items = section.items.filterExplicit(hideExplicit).filterVideoSongs(hideVideo)
                .filterYoutubeShorts(hideShorts).filterAiGenerated(hideAi)
                .filterNot { it.id in hidden }.distinctBy { it.id }
            if (items.isEmpty()) null else section.copy(items = items)
        }
    }

    // Preserve already playable rows while optional video-to-song matching completes.
    private fun previewSections(sections: List<HomePage.Section>): List<HomePage.Section> =
        sections.mapNotNull { section ->
            val items = if (ArtistVideos.feedShelfKind(section.title, section.items) != null) section.items
                else SongVersions.cachedSongs(section.items)
            if (items.isEmpty()) null else section.copy(items = items)
        }

    private suspend fun publishDefaultFeed(source: HomePage, owner: Long, feedCookie: String?, generation: Long, settings: List<Any?>) {
        val preview = source.copy(sections = previewSections(source.sections), continuation = null)
        val displayed = withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (owner != pageGeneration || desiredChip != null || selectedChip.value != null ||
                generation != settingsGeneration || settings != settingsSnapshot() ||
                feedCookie != YouTube.cookie || feedCookie.orEmpty() != context.dataStore.get(InnerTubeCookieKey, "")) false
            else {
                consumedTokens.clear()
                deferContinuation(preview, source.continuation)
                isLoading.value = false
                true
            }
        }
        if (!displayed) return
        val enriched = try {
            source.copy(sections = songVersionsOf(source.sections))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            reportException(error)
            preview.copy(continuation = source.continuation)
        }
        val published = withContext(Dispatchers.Main.immediate) {
            currentCoroutineContext().ensureActive()
            if (pageGeneration == owner && homePage.value == preview && desiredChip == null &&
                generation == settingsGeneration && settings == settingsSnapshot() &&
                feedCookie == YouTube.cookie && feedCookie.orEmpty() == context.dataStore.get(InnerTubeCookieKey, "")) {
                deferredContinuation = null
                homePage.value = enriched
                true
            } else false
        }
        if (published && feedCookie.isNullOrEmpty() && context.dataStore.get(InnerTubeCookieKey, "").isEmpty()) {
            homeFeedCache.saveHomePage(enriched.copy(continuation = null))
        }
    }

    fun loadMoreYouTubeItems(continuation: String?) {
        val page = homePage.value ?: return
        if (continuation == null || continuation != page.continuation || _isLoadingMore.value ||
            desiredChip != selectedChip.value || continuation in consumedTokens ||
            context.dataStore.get(OfflineModeKey, false)) return
        val owner = pageGeneration
        val defaultFeed = selectedChip.value == null
        val feedCookie = YouTube.cookie
        if (feedCookie.orEmpty() != context.dataStore.get(InnerTubeCookieKey, "")) return
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        _pagingFailed.value = false
        _isLoadingMore.value = true
        pagingJob = viewModelScope.launch {
            try {
                var token = continuation
                val visited = linkedSetOf<String>()
                repeat(4) {
                    val requested = token ?: return@launch
                    if (!visited.add(requested)) return@launch
                    val next = withContext(Dispatchers.IO) { YouTube.home(requested).getOrThrow() }
                    val filtered = filteredHomeSections(next.sections, defaultFeed)
                    val resolved = try {
                        withContext(Dispatchers.IO) { songVersionsOf(filtered) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        reportException(error)
                        previewSections(filtered)
                    }
                    currentCoroutineContext().ensureActive()
                    if (owner != pageGeneration || homePage.value != page || feedCookie != YouTube.cookie ||
                        generation != settingsGeneration || settings != settingsSnapshot()) return@launch
                    token = next.continuation?.takeUnless { it in consumedTokens || it in visited }
                    if (resolved.isNotEmpty() || token == null || it == 3) {
                        consumedTokens += visited
                        homePage.value = next.copy(chips = page.chips, sections = page.sections + resolved, continuation = token)
                        return@launch
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reportException(error)
                if (owner == pageGeneration) _pagingFailed.value = true
            } finally {
                if (owner == pageGeneration) _isLoadingMore.value = false
            }
        }
    }

    fun toggleChip(chip: HomePage.Chip?) {
        val nextChip = chip?.takeUnless { it == desiredChip }
        // Reject an unavailable filter before cancelling the current feed or pagination.
        val feedCookie = YouTube.cookie
        if (nextChip != null && (context.dataStore.get(OfflineModeKey, false) ||
                feedCookie.orEmpty() != context.dataStore.get(InnerTubeCookieKey, ""))) return
        invalidatePage(resetTokens = false)
        desiredChip = nextChip
        val owner = pageGeneration
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        if (nextChip == null) {
            val previous = previousHomePage.value
            previous?.let {
                consumedTokens.clear()
                consumedTokens += previousTokens
                homePage.value = it
            }
            previousTokens = emptySet()
            previousHomePage.value = null
            selectedChip.value = null
            if (previous == null || previous.continuation == null) viewModelScope.launch(Dispatchers.IO) { load() }
            return
        }
        if (selectedChip.value == null && previousHomePage.value == null) {
            previousHomePage.value = homePage.value
            previousTokens = consumedTokens.toSet()
        }
        // Hold the visible feed's token while this filter is pending so the
        // scroll collector can request it again if the filter fails.
        deferContinuation(homePage.value)
        chipJob = viewModelScope.launch {
            try {
                val next = withContext(Dispatchers.IO) { YouTube.home(params = nextChip.endpoint?.params).getOrThrow() }
                currentCoroutineContext().ensureActive()
                if (owner != pageGeneration || feedCookie != YouTube.cookie ||
                    generation != settingsGeneration || settings != settingsSnapshot()) return@launch
                val filtered = filteredHomeSections(next.sections, false)
                val source = next.copy(chips = homePage.value?.chips, sections = filtered)
                val preview = source.copy(sections = previewSections(filtered), continuation = null)
                // A failed filter leaves the visible page and its continuation history intact.
                consumedTokens.clear()
                deferContinuation(preview, source.continuation)
                selectedChip.value = nextChip
                val enriched = try {
                    withContext(Dispatchers.IO) { source.copy(sections = songVersionsOf(filtered)) }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    reportException(error)
                    preview.copy(continuation = source.continuation)
                }
                currentCoroutineContext().ensureActive()
                if (owner == pageGeneration && homePage.value == preview && feedCookie == YouTube.cookie &&
                    generation == settingsGeneration && settings == settingsSnapshot()) {
                    deferredContinuation = null
                    homePage.value = enriched
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reportException(error)
                if (owner == pageGeneration) {
                    android.widget.Toast.makeText(context, R.string.pippo_home_category_failed, android.widget.Toast.LENGTH_SHORT).show()
                }
            } finally {
                if (owner == pageGeneration) {
                    desiredChip = selectedChip.value
                    restoreContinuation()
                    if (selectedChip.value == null) {
                        previousHomePage.value = null
                        previousTokens = emptySet()
                    }
                }
            }
        }
    }

    /** the feed's song rows get song versions (see [SongVersions]); its video rows stay videos */
    private suspend fun songVersionsOf(sections: List<HomePage.Section>): List<HomePage.Section> = coroutineScope {
        sections.map { section ->
            async {
                if (ArtistVideos.feedShelfKind(section.title, section.items) != null) {
                    section
                } else {
                    section.copy(items = SongVersions.preferSongs(section.items))
                }
            }
        }.awaitAll()
    }

    @Volatile private var lastLoadAt = 0L
    private val listeningRefresh = Mutex()

    /**
     * Home has no pull to refresh; it refreshes itself when your listening says it's worth it. this
     * runs when the player is closed and when Home comes back into view. two skips or four songs
     * played through rebuild the rows grown from your listening; after half an hour away the whole
     * page reloads. never more than once a minute, and never on top of a load already running.
     */
    fun onListeningBreak() {
        val sinceLoad = SystemClock.elapsedRealtime() - lastLoadAt
        if (lastLoadAt == 0L || sinceLoad < 60_000L || loadingHome || listeningRefresh.isLocked) return
        val stale = sinceLoad > 30 * 60_000L
        val tasteMoved = signals.skipsSinceRefresh >= 2 || signals.playsSinceRefresh >= 4
        if (!stale && !tasteMoved) return
        viewModelScope.launch(Dispatchers.IO) {
            if (stale) load() else refreshFromListening()
        }
    }

    // only what grows from your listening: your own rows, the hero's picks, the recommendation and
    // video rows. YouTube's feed and the charts don't change with a skip, so they're left alone.
    private suspend fun refreshFromListening() {
        if (!listeningRefresh.tryLock()) return
        try {
            if (loadingHome) return
            signals.markRefreshed()
            lastLoadAt = SystemClock.elapsedRealtime()
            clearArtistPages()
            loadLocalDataPhase()
            if (context.dataStore.get(OfflineModeKey, false)) return
            supervisorScope {
                launchSafely { getDailyDiscover() }
                launchSafely { loadCategories() }
                launchSafely { loadArtistVideos() }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            homeLoadFailed.value = true
            reportException(error)
        } finally {
            listeningRefresh.unlock()
        }
    }

    private var listening: Job? = null
    private var listeningTo: PlayerConnection? = null

    /** follows the player to tell skips from songs played through; see [ListeningSignals] */
    fun attachPlayer(connection: PlayerConnection) {
        if (listeningTo === connection) return
        listeningTo = connection
        listening?.cancel()
        listening = viewModelScope.launch {
            var current: MediaMetadata? = null
            var playedMs = 0L
            var playingSince = -1L
            combine(connection.mediaMetadata, connection.isEffectivelyPlaying) { metadata, playing -> metadata to playing }
                .collect { (metadata, playing) ->
                    val now = SystemClock.elapsedRealtime()
                    if (playingSince >= 0) {
                        playedMs += now - playingSince
                        playingSince = -1L
                    }
                    if (metadata?.id != current?.id) {
                        current?.let { signals.onTrackLeft(it, playedMs) }
                        current = metadata
                        playedMs = 0L
                    }
                    if (playing && metadata != null) playingSince = now
                }
        }
    }

    private suspend fun loadAccountPlaylists() {
        val cookie = context.dataStore.get(InnerTubeCookieKey, "").takeIf { it.isNotEmpty() } ?: return
        if (YouTube.cookie != cookie) return
        val generation = settingsGeneration
        val settings = settingsSnapshot()
        val hideYoutubeShorts = context.dataStore.get(HideYoutubeShortsKey, true)
        YouTube.library("FEmusic_liked_playlists").completed().onSuccess {
            val playlists = it.items.filterIsInstance<PlaylistItem>().distinctBy { it.id }
                .filterNot { it.id == "SE" }
                .filterYoutubeShorts(hideYoutubeShorts).distinctBy { it.id }
            publishCurrent(generation, settings) {
                if (YouTube.cookie == cookie && context.dataStore.get(InnerTubeCookieKey, "") == cookie)
                    accountPlaylists.value = playlists
            }
        }.onFailure {
            reportException(it)
        }
    }

    fun refresh() {
        if (isRefreshing.value) return
        load(manual = true)

        viewModelScope.launch(Dispatchers.IO) {
            syncUtils.tryAutoSync()
        }
    }

    init {
        startRefreshWorker()
        viewModelScope.launch {
            var first = true
            context.dataStore.data.map {
                listOf(it[HideExplicitKey], it[HideVideoSongsKey], it[HideYoutubeShortsKey],
                    it[DisableAiFilterKey], it[OfflineModeKey], it[InnerTubeCookieKey],
                    it[com.mochyy.mochymusic.constants.ContentCountryKey],
                    it[com.mochyy.mochymusic.constants.ContentLanguageKey])
            }.distinctUntilChanged().collect {
                if (first) first = false
                else {
                    settingsGeneration++
                    isLoading.value = true
                    homeLoadFailed.value = false
                    activeHomePass?.cancel()
                    clearArtistPages()
                    invalidatePage()
                    desiredChip = null
                    selectedChip.value = null
                    previousHomePage.value = null
                    // Never keep an account-specific or differently filtered result on screen.
                    homePage.value = null
                    dailyDiscover.value = null
                    similarRecommendations.value = null
                    artistListItems.value = null
                    communityPlaylists.value = null
                    explorePage.value = null
                    allTimeHits.value = null
                    liveShows.value = null
                    musicVideos.value = null
                    starterSongs.value = null
                    allYtItems.value = emptyList()
                    // Drop filtered local rows too; the new pass repopulates them.
                    quickPicks.value = null
                    forgottenFavorites.value = null
                    keepListening.value = null
                    mostPlayedSongsForHome.value = null
                    allLocalItems.value = emptyList()
                    accountPlaylists.value = null
                    categoryParts.clear()
                    homeCategories.value = null
                    // Queue a follow-up pass even if a refresh is already running.
                    viewModelScope.launch(Dispatchers.IO) { load() }
                }
            }
        }

        // every finished import brings new songs, playlists and likes: rebuild Home around them
        viewModelScope.launch {
            musicImportService.progress
                .map { it.isDone && it.matchedTracks > 0 }
                .distinctUntilChanged()
                .collect { finishedWithSongs -> if (finishedWithSongs) refresh() }
        }

        viewModelScope.launch(Dispatchers.IO) {
            val generation = settingsGeneration
            val settings = settingsSnapshot()
            // Old secondary caches have no settings/account identity; use only the
            // public feed cache and reapply the current filters.
            homeFeedCache.loadHomePage()?.let { cached ->
                withContext(Dispatchers.Main.immediate) {
                    if (generation == settingsGeneration && settings == settingsSnapshot() && context.dataStore.get(InnerTubeCookieKey, "").isEmpty() && homePage.value == null && desiredChip == null && selectedChip.value == null) homePage.value = cached.copy(sections = filteredHomeSections(cached.sections, true), continuation = null)
                }
            }

        }

        viewModelScope.launch(Dispatchers.IO) {
            context.dataStore.data
                .map { it[InnerTubeCookieKey] }
                .distinctUntilChanged()
                .first()

            load()
        }

        viewModelScope.launch(Dispatchers.IO) {
            // its database writes ripple through every Home row; not while the launch intro plays
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            syncUtils.tryAutoSync()
        }

        // distinct, so any other preference write no longer re-fetches the account. collectLatest,
        // so a cookie change mid-fetch wins instead of being dropped like it was before.
        viewModelScope.launch(Dispatchers.IO) {
            var isFirstCookie = true
            context.dataStore.data
                .map { it[InnerTubeCookieKey] }
                .distinctUntilChanged()
                .collectLatest { cookie ->
                    val signedInLater = !isFirstCookie
                    isFirstCookie = false

                    // Clear the old profile on a cookie change, before the remote fetch.
                    val current = withContext(Dispatchers.Main.immediate) {
                        currentCoroutineContext().ensureActive()
                        if (context.dataStore.get(InnerTubeCookieKey, "") != cookie.orEmpty()) false
                        else {
                            accountName.value = "Guest"
                            accountImageUrl.value = null
                            if (signedInLater || cookie.isNullOrEmpty()) accountPlaylists.value = null
                            YouTube.cookie = cookie?.takeIf { it.isNotEmpty() }
                            true
                        }
                    }
                    if (!current) return@collectLatest
                    if (!cookie.isNullOrEmpty()) {
                        YouTube.accountInfo().onSuccess { info ->
                            withContext(Dispatchers.Main.immediate) {
                                currentCoroutineContext().ensureActive()
                                if (YouTube.cookie == cookie && context.dataStore.get(InnerTubeCookieKey, "") == cookie) {
                                    accountName.value = info.name
                                    accountImageUrl.value = info.thumbnailUrl
                                }
                            }
                        }.onFailure {
                            if (it is CancellationException) throw it
                            reportException(it)
                        }
                        // The first load fetches playlists; a later sign-in must fetch them here.
                        if (signedInLater) loadAccountPlaylists()
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO) {
            context.dataStore.data
                .map { it[HideYoutubeShortsKey] ?: true }
                .distinctUntilChanged()
                .collect {
                    if (YouTube.cookie != null && accountPlaylists.value != null) {
                        loadAccountPlaylists()
                    }
                }
        }
    }

    // liked songs' cover as a picture, so home's cards, their colours and the see-all list show it like any playlist's
    private suspend fun likedCoverImage(): String? = try {
        com.mochyy.mochymusic.ui.component.LikedCoverImage.url(context, database.likedCovers().first())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/** a song by one of the artists picked in onboarding, put forward on a new install's hero */
data class StarterSong(
    val song: SongItem,
    val artistName: String,
    val artistThumbnail: String?,
)
