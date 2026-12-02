// OnlineSearchSuggestionViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.YTItem
import com.music.innertube.models.filterExplicit
import com.music.innertube.models.filterVideoSongs
import com.music.innertube.models.filterYoutubeShorts
import com.music.innertube.utils.YouTubeUrlParser
import com.bhavishyadalal.pippo.constants.HideExplicitKey
import com.bhavishyadalal.pippo.constants.HideVideoSongsKey
import com.bhavishyadalal.pippo.constants.HideYoutubeShortsKey
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.SearchHistory
import com.bhavishyadalal.pippo.utils.OfflineMode
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.distinctUntilChanged
import com.bhavishyadalal.pippo.utils.retryPreferenceReads
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class OnlineSearchSuggestionViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    database: MusicDatabase,
) : ViewModel() {
    val query = MutableStateFlow("")
    private val retryRevision = MutableStateFlow(0)
    fun retry() { retryRevision.value++ }
    private val _viewState = MutableStateFlow(SearchSuggestionViewState())
    val viewState = _viewState.asStateFlow()

    private data class Policy(val explicit: Boolean, val video: Boolean, val shorts: Boolean)

    init {
        viewModelScope.launch {
            val policy = context.dataStore.data.retryPreferenceReads().map {
                Policy(it[HideExplicitKey] ?: false, it[HideVideoSongsKey] ?: false, it[HideYoutubeShortsKey] ?: true)
            }.distinctUntilChanged()
            combine(query, OfflineMode.changes, retryRevision, policy) { text, offline, _, filters ->
                Triple(text, offline, filters)
            }.flatMapLatest { (query, offline, filters) ->
                flow {
                    emit(SearchSuggestionViewState(loading = true, requestQuery = query, offline = offline))
                    val resultFlow = when {
                        query.isEmpty() -> database.searchHistory().map { history ->
                            SearchSuggestionViewState(history = history)
                        }
                        offline -> combine(
                            database.searchHistory(query).map { it.take(3) },
                            database.searchSongs(query, OfflinePreviewSize),
                            database.searchAlbums(query, OfflinePreviewSize),
                            database.searchArtists(query, OfflinePreviewSize),
                            database.searchPlaylists(query, OfflinePreviewSize),
                        ) { history, songs, albums, artists, playlists ->
                            SearchSuggestionViewState(
                                history = history,
                                items = com.bhavishyadalal.pippo.ui.screens.library.searchLibrary(query, songs, artists, albums, playlists)
                                    .filterExplicit(filters.explicit).filterVideoSongs(filters.video).filterYoutubeShorts(filters.shorts)
                                    .distinctBy { it.id },
                            )
                        }
                        else -> {
                            val parsedUrl = YouTubeUrlParser.parse(query)
                            if (parsedUrl == null) delay(300L)
                            val parsedItem = if (parsedUrl != null) fetchParsedUrlItem(parsedUrl) else null
                            val response = if (parsedUrl != null) null else YouTube.searchSuggestions(query)
                            val result = response?.getOrNull()
                            currentCoroutineContext().ensureActive()
                            database.searchHistory(query).map { history ->
                                SearchSuggestionViewState(
                                    history = history.take(3),
                                    suggestions = result?.queries?.filter { suggestion -> history.take(3).none { it.query == suggestion } }?.distinct().orEmpty(),
                                    items = (listOfNotNull(parsedItem) + result?.recommendedItems.orEmpty())
                                        .distinctBy { it.id }.filterExplicit(filters.explicit)
                                        .filterVideoSongs(filters.video).filterYoutubeShorts(filters.shorts),
                                    isFromLink = parsedUrl != null,
                                    failed = response?.isFailure == true || (parsedUrl != null && parsedItem == null),
                                )
                            }
                        }
                    }
                    emitAll(resultFlow.map { it.copy(requestQuery = query, offline = offline) })
                }.catch { error ->
                    if (error is CancellationException || error !is Exception) throw error
                    android.util.Log.w("SearchSuggestions", "Suggestion request failed", error)
                    emit(SearchSuggestionViewState(failed = true, requestQuery = query, offline = offline))
                }
            }.buffer(0).collect {
                if (it.requestQuery == query.value && it.offline == OfflineMode.isOn) _viewState.value = it
            }
        }
    }

    private suspend fun fetchParsedUrlItem(parsedUrl: YouTubeUrlParser.ParsedUrl): YTItem? {
        return try {
            when (parsedUrl) {
                is YouTubeUrlParser.ParsedUrl.Video -> {
                    YouTube.queue(listOf(parsedUrl.id)).getOrNull()?.firstOrNull()
                }

                is YouTubeUrlParser.ParsedUrl.Artist -> {
                    YouTube.artist(parsedUrl.id).getOrNull()?.artist
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            android.util.Log.w("SearchSuggestions", "Couldn't load the linked item", e)
            null
        }
    }
}

data class SearchSuggestionViewState(
    val history: List<SearchHistory> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val items: List<YTItem> = emptyList(),
    val isFromLink: Boolean = false,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val requestQuery: String = "",
    val offline: Boolean = false,
)

/** how many of each kind offline search shows */
private const val OfflinePreviewSize = 8
