// OnlinePlaylistViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem
import com.bhavishyadalal.pippo.constants.HideVideoSongsKey
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.DataSaver
import com.bhavishyadalal.pippo.utils.OfflineMode
import com.bhavishyadalal.pippo.utils.get
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnlinePlaylistViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle,
    database: MusicDatabase
) : ViewModel() {
    val playlistId = savedStateHandle.get<String>("playlistId")!!

    val playlist = MutableStateFlow<PlaylistItem?>(null)
    internal data class Occurrence(val key: String, val song: SongItem)

    internal data class PlaybackPage(
        val occurrences: List<Occurrence>,
        val continuation: String?,
        val consumed: Set<String> = emptySet(),
        val hideVideos: Boolean = false,
    ) {
        val songs: List<SongItem> get() = occurrences.map { it.song }
    }
    private val page = MutableStateFlow(PlaybackPage(emptyList(), null))
    internal val visibleOccurrences = combine(page, context.dataStore.data) { snapshot, settings ->
        snapshot.visible(settings[HideVideoSongsKey] ?: false)
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private fun PlaybackPage.visible(hideVideos: Boolean): List<Occurrence> =
        if (!hideVideos) occurrences else occurrences.filterNot { it.song.isVideoSong }
    val relatedItems = MutableStateFlow<List<YTItem>>(emptyList())

    private val _isLoading = MutableStateFlow(true)
    val isLoading = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore = _isLoadingMore.asStateFlow()

    val dbPlaylist = database.playlistByBrowseId(playlistId)
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    private val _nextPage = MutableStateFlow<String?>(null)
    val nextPage = _nextPage.asStateFlow()
    private val _pageError = MutableStateFlow(false)
    val pageError = _pageError.asStateFlow()

    private val occurrenceSession = java.util.UUID.randomUUID().toString()
    private var generation = 0
    private var loadJob: Job? = null
    private var completeJob: Job? = null
    private val visited = mutableSetOf<String>()
    private val remoteOccurrences = mutableSetOf<Pair<String, String>>()
    private var incomplete = false
    private var noProgress = 0
    private var loadingAll = false

    init {
        retry()
    }

    fun retry() {
        val owner = ++generation
        loadJob?.cancel()
        completeJob?.cancel()
        _isLoading.value = true
        _isLoadingMore.value = false
        _error.value = null
        _pageError.value = false
        _nextPage.value = null
        visited.clear()
        remoteOccurrences.clear()
        incomplete = false
        noProgress = 0
        loadingAll = false
        page.value = PlaybackPage(emptyList(), null)
        playlist.value = null
        relatedItems.value = emptyList()
        loadJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { YouTube.playlist(playlistId).getOrThrow() }
                if (owner != generation) return@launch
                playlist.value = result.playlist
                relatedItems.value = result.related.orEmpty()
                publishPage(result.songs.filter(::acceptOccurrence), result.songsContinuation)
                _isLoading.value = false
                if (!OfflineMode.isOn && !DataSaver.isActive(context)) loadPages(owner, 2)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owner == generation) {
                    _error.value = error.message ?: "Failed to load playlist"
                    reportException(error)
                }
            } finally {
                if (owner == generation) _isLoading.value = false
            }
        }
    }

    internal fun playbackPage(): PlaybackPage {
        val snapshot = page.value
        val hideVideos = context.dataStore.get(HideVideoSongsKey, false)
        return snapshot.copy(occurrences = snapshot.visible(hideVideos), hideVideos = hideVideos)
    }

    private fun acceptOccurrence(song: SongItem): Boolean {
        val occurrence = song.setVideoId?.takeIf(String::isNotBlank) ?: return true
        return remoteOccurrences.add(song.id to occurrence)
    }

    private fun publishPage(songs: List<SongItem>, next: String?) {
        val previous = page.value.occurrences
        val rows =
            previous + (previous.size until songs.size).map { index ->
                val song = songs[index]
                val key = song.setVideoId?.takeIf(String::isNotBlank)?.let { "remote:${song.id}:$it" } ?: "row:$occurrenceSession:$generation:$index"
                Occurrence(key, song)
            }
        page.value = PlaybackPage(rows, next, visited.toSet())
        _nextPage.value = next
    }

    fun loadMoreSongs() {
        if (loadJob?.isActive == true || loadingAll || _nextPage.value == null) return
        val owner = generation
        loadJob = viewModelScope.launch { loadPages(owner, 1) }
    }

    fun withAllSongs(onReady: (List<SongItem>) -> Unit) {
        if (loadingAll) return
        loadingAll = true
        val owner = generation
        val previous = loadJob
        completeJob = viewModelScope.launch {
            try {
                previous?.join()
                if (owner != generation || playlist.value == null) return@launch
                if (_nextPage.value != null) loadPages(owner, 100)
                if (owner == generation && _nextPage.value == null && !incomplete) {
                    val hideVideos = context.dataStore.data.first()[HideVideoSongsKey] ?: false
                    currentCoroutineContext().ensureActive()
                    if (owner == generation) onReady(page.value.visible(hideVideos).map { it.song })
                } else if (owner == generation) {
                    _pageError.value = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owner == generation) {
                    _pageError.value = true
                    reportException(error)
                }
            } finally {
                if (owner == generation) loadingAll = false
            }
        }
    }

    private suspend fun loadPages(owner: Int, limit: Int) {
        if (_nextPage.value == null) return
        _isLoadingMore.value = true
        _pageError.value = false
        try {
            repeat(limit) {
                val token = _nextPage.value ?: return
                if (token in visited) {
                    incomplete = true
                    publishPage(page.value.songs, null)
                    _pageError.value = true
                    return
                }
                val result = withContext(Dispatchers.IO) { YouTube.playlistContinuation(token).getOrThrow() }
                currentCoroutineContext().ensureActive()
                if (owner != generation) return
                visited.add(token)
                val added = result.songs.filter(::acceptOccurrence)
                val songs = if (added.isEmpty()) page.value.songs else page.value.songs + added
                noProgress = if (added.isEmpty()) noProgress + 1 else 0
                val next = result.continuation
                if (next != null && (next in visited || noProgress >= 2)) {
                    incomplete = true
                    publishPage(songs, null)
                    _pageError.value = true
                    return
                }
                publishPage(songs, next)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (owner == generation) {
                _pageError.value = true
                reportException(error)
            }
        } finally {
            if (owner == generation) _isLoadingMore.value = false
        }
    }
}
