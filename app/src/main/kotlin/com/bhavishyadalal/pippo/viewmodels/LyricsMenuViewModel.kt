// LyricsMenuViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.LyricsEntity
import com.mochyy.mochymusic.db.entities.Song
import com.bhavishyadalal.pippo.lyrics.LyricsHelper
import com.bhavishyadalal.pippo.lyrics.LyricsProviderRegistry
import com.bhavishyadalal.pippo.lyrics.LyricsResult
import com.bhavishyadalal.pippo.lyrics.LyricsWithProvider
import com.mochyy.mochymusic.models.MediaMetadata
import com.bhavishyadalal.pippo.utils.NetworkConnectivityObserver
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import com.bhavishyadalal.pippo.utils.reportException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LyricsMenuViewModel
@Inject
constructor(
    private val lyricsHelper: LyricsHelper,
    val database: MusicDatabase,
    private val networkConnectivity: NetworkConnectivityObserver,
) : ViewModel() {
    private var job: Job? = null
    private val searchGeneration = java.util.concurrent.atomic.AtomicLong()
    val results = MutableStateFlow(emptyList<LyricsResult>())
    val isLoading = MutableStateFlow(false)

    private val _isNetworkAvailable = MutableStateFlow(false)
    val isNetworkAvailable: StateFlow<Boolean> = _isNetworkAvailable.asStateFlow()

    private val _currentSong = mutableStateOf<Song?>(null)
    val currentSong: State<Song?> = _currentSong

    init {
        viewModelScope.launch {
            networkConnectivity.networkStatus.collect { isConnected ->
                _isNetworkAvailable.value = isConnected
            }
        }

        _isNetworkAvailable.value = try {
            networkConnectivity.isCurrentlyConnected()
        } catch (e: Exception) {
            true
        }
    }

    fun setCurrentSong(song: Song) {
        _currentSong.value = song
    }

    fun search(
        mediaId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
    ) {
        val generation = searchGeneration.incrementAndGet()
        job?.cancel()
        isLoading.value = true
        results.value = emptyList()
        job =
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    lyricsHelper.getAllLyrics(mediaId, title, artist, duration, album) { result ->
                        results.update { if (searchGeneration.get() == generation) it + result else it }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    reportException(error)
                } finally {
                    if (searchGeneration.get() == generation) isLoading.value = false
                }
            }
    }

    fun cancelSearch() {
        searchGeneration.incrementAndGet()
        job?.cancel()
        job = null
        isLoading.value = false
    }

    private val refetchOwners = HashMap<String, Any>()

    fun refetchLyrics(
        mediaMetadata: MediaMetadata,
        lyricsEntity: LyricsEntity?,
    ) {
        // Off the main thread. This used to runBlocking a full provider lookup inside a database
        // transaction, and kept the old row deleted - no lyrics on screen - until it finished.
        val owner = Any()
        synchronized(refetchOwners) { refetchOwners[mediaMetadata.id] = owner }
        val request = viewModelScope.launch(Dispatchers.IO) {
            // forceRefresh, or the helper's in-memory cache hands back the exact result being
            // replaced and the refetch becomes a no-op.
            val lyricsWithProvider = lyricsHelper.getLyrics(mediaMetadata, forceRefresh = true)
            // offline, a refetch would replace the lyrics there are with "not found"
            if (lyricsWithProvider.provider == LyricsHelper.NoConnectionProvider ||
                (lyricsWithProvider.lyrics == LyricsEntity.LYRICS_NOT_FOUND && lyricsEntity != null)
            ) return@launch
            database.withTransaction {
                if (lyrics(mediaMetadata.id).first() == lyricsEntity &&
                    synchronized(refetchOwners) { refetchOwners[mediaMetadata.id] === owner }) {
                    upsert(LyricsEntity(mediaMetadata.id, lyricsWithProvider.lyrics, lyricsWithProvider.provider))
                }
            }
        }
        request.invokeOnCompletion {
            synchronized(refetchOwners) {
                if (refetchOwners[mediaMetadata.id] === owner) refetchOwners.remove(mediaMetadata.id)
            }
        }
    }

    /** What one lyrics source has for the current song, as shown in the source picker. */
    sealed interface SourceState {
        data object Checking : SourceState
        data object Off : SourceState
        data object Unavailable : SourceState
        data class Available(val candidate: LyricsHelper.ProviderCandidate) : SourceState
    }

    private val _sources = MutableStateFlow<Map<String, SourceState>>(emptyMap())
    val sources: StateFlow<Map<String, SourceState>> = _sources.asStateFlow()
    private var sourcesJob: Job? = null
    private var sourcesFor: String? = null
    private val sourceGeneration = java.util.concurrent.atomic.AtomicLong()

    /**
     * Asks every source for this song at once and reports each as it answers, so the picker can
     * say which ones have lyrics before the user taps one. Results are kept for the song, so a
     * pick applies the lyrics already fetched instead of searching again.
     */
    fun checkSources(mediaMetadata: MediaMetadata) {
        if (sourcesFor == mediaMetadata.id && _sources.value.isNotEmpty() &&
            _sources.value.values.none { it == SourceState.Checking } &&
            _sources.value.values.any { it is SourceState.Available }) return
        val generation = sourceGeneration.incrementAndGet()
        sourcesJob?.cancel()
        sourcesFor = mediaMetadata.id
        _sources.value = LyricsProviderRegistry.providerNames.associateWith { SourceState.Checking }
        sourcesJob = viewModelScope.launch(Dispatchers.IO) {
            val providers = lyricsHelper.orderedProviders()
            val listed = providers.map { it.name }.toSet()
            // Sources missing from a saved order (added after it was saved) are still checked.
            val all = providers + LyricsProviderRegistry.providerNames
                .filter { it !in listed }
                .mapNotNull { LyricsProviderRegistry.getProviderByName(it) }
            all.forEachIndexed { order, provider ->
                launch {
                    val state = try {
                        if (!lyricsHelper.isProviderEnabled(provider)) {
                            SourceState.Off
                        } else {
                            lyricsHelper.fetchCandidate(mediaMetadata, provider, order)
                                ?.let { SourceState.Available(it) }
                                ?: SourceState.Unavailable
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        reportException(error)
                        SourceState.Unavailable
                    }
                    _sources.update { if (sourceGeneration.get() == generation) it + (provider.name to state) else it }
                }
            }
        }
    }

    /** Applies a source's already-fetched lyrics to the song straight away. */
    fun useSource(mediaMetadata: MediaMetadata, candidate: LyricsHelper.ProviderCandidate) {
        val choice = LyricsWithProvider(candidate.lyrics, candidate.providerName)
        lyricsHelper.rememberChoice(mediaMetadata.id, choice)
        viewModelScope.launch(Dispatchers.IO) {
            database.query {
                upsert(LyricsEntity(mediaMetadata.id, choice.lyrics, choice.provider))
            }
        }
    }

    /**
     * Stores hand-edited lyrics for a song.
     *
     * Saved under the provider name [USER_EDITED] so the edit is recognisable later and so a
     * refetch does not silently overwrite something the user typed without them asking for it.
     */
    fun saveLyrics(songId: String, lyrics: String) {
        viewModelScope.launch(Dispatchers.IO) {
            database.query {
                upsert(LyricsEntity(id = songId, lyrics = lyrics, provider = USER_EDITED))
            }
        }
    }

    companion object {
        const val USER_EDITED = "UserEdited"
    }
}
