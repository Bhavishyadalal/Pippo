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
import com.music.innertube.models.filterVideoSongs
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
    private val rawSongs = MutableStateFlow<List<SongItem>>(emptyList())
    val playlistSongs = combine(rawSongs, context.dataStore.data) { songs, settings ->
        songs.filterVideoSongs(settings[HideVideoSongsKey] ?: false)
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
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

    private var generation = 0
    private var loadJob: Job? = null
    private val visited = mutableSetOf<String>()
    private val songIds = mutableSetOf<String>()
    private var incomplete = false
    private var noProgress = 0
    private var loadingAll = false

    init {
        retry()
    }

    fun retry() {
        val owner = ++generation
        loadJob?.cancel()
        _isLoading.value = true
        _isLoadingMore.value = false
        _error.value = null
        _pageError.value = false
        _nextPage.value = null
        visited.clear()
        songIds.clear()
        incomplete = false
        noProgress = 0
        loadingAll = false
        rawSongs.value = emptyList()
        playlist.value = null
        relatedItems.value = emptyList()
        loadJob = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { YouTube.playlist(playlistId).getOrThrow() }
                if (owner != generation) return@launch
                playlist.value = page.playlist
                rawSongs.value = page.songs.filter { songIds.add(it.id) }
                relatedItems.value = page.related.orEmpty()
                _nextPage.value = page.songsContinuation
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

    fun playbackSongs(): List<SongItem> =
        rawSongs.value.filterVideoSongs(context.dataStore.get(HideVideoSongsKey, false))

    fun loadMoreSongs() {
        if (loadJob?.isActive == true || _nextPage.value == null) return
        val owner = generation
        loadJob = viewModelScope.launch { loadPages(owner, 1) }
    }

    fun withAllSongs(onReady: (List<SongItem>) -> Unit) {
        if (loadingAll) return
        loadingAll = true
        val owner = generation
        val previous = loadJob
        loadJob = viewModelScope.launch {
            try {
                previous?.join()
                if (owner != generation || playlist.value == null) return@launch
                if (_nextPage.value != null) loadPages(owner, 100)
                if (owner == generation && _nextPage.value == null && !incomplete) {
                    onReady(rawSongs.value.filterVideoSongs(context.dataStore.data.first()[HideVideoSongsKey] ?: false))
                } else if (owner == generation) {
                    _pageError.value = true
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
                    _nextPage.value = null
                    _pageError.value = true
                    return
                }
                val page = withContext(Dispatchers.IO) { YouTube.playlistContinuation(token).getOrThrow() }
                currentCoroutineContext().ensureActive()
                if (owner != generation) return
                visited.add(token)
                val added = page.songs.filter { songIds.add(it.id) }
                if (added.isNotEmpty()) rawSongs.value += added
                noProgress = if (added.isEmpty()) noProgress + 1 else 0
                val next = page.continuation
                if (next != null && (next in visited || noProgress >= 2)) {
                    incomplete = true
                    _nextPage.value = null
                    _pageError.value = true
                    return
                }
                _nextPage.value = next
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
