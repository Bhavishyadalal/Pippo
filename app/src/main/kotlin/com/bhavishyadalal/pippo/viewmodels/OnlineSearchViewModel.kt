// OnlineSearchViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.filterExplicit
import com.music.innertube.models.filterVideoSongs
import com.music.innertube.models.filterYoutubeShorts
import com.music.innertube.pages.SearchSummaryPage
import com.bhavishyadalal.pippo.constants.HideExplicitKey
import com.bhavishyadalal.pippo.constants.HideVideoSongsKey
import com.bhavishyadalal.pippo.constants.HideYoutubeShortsKey
import com.bhavishyadalal.pippo.models.ItemsPage
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.retryPreferenceReads
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnlineSearchViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    // navigation already decoded it, decoding again turned a typed + into a space
    val query = savedStateHandle.get<String>("query").orEmpty()
    val filter = MutableStateFlow<YouTube.SearchFilter?>(null)
    var summaryPage by mutableStateOf<SearchSummaryPage?>(null)
    val viewStateMap = mutableStateMapOf<String, ItemsPage?>()

    private val retryVersion = MutableStateFlow(0)
    private val firstPageErrors = mutableStateMapOf<String, Boolean>()
    private val nextPageErrors = mutableStateMapOf<String, Boolean>()
    private data class DisplayFilters(val explicit: Boolean, val videos: Boolean, val shorts: Boolean)

    private var activeFilters: DisplayFilters? = null
    private val loadingMore = mutableMapOf<String, Job>()
    private val visitedContinuations = mutableMapOf<String, MutableSet<String>>()

    fun firstPageFailed(filter: YouTube.SearchFilter?) = firstPageErrors[filter?.value.orEmpty()] == true
    fun nextPageFailed(filter: YouTube.SearchFilter?) = nextPageErrors[filter?.value.orEmpty()] == true

    fun retryFirstPage(selected: YouTube.SearchFilter?) {
        if (filter.value != selected) return
        firstPageErrors.remove(selected?.value.orEmpty())
        retryVersion.value++
    }

    init {
        viewModelScope.launch {
            val settings = context.dataStore.data.retryPreferenceReads().map {
                DisplayFilters(it[HideExplicitKey] ?: false, it[HideVideoSongsKey] ?: false, it[HideYoutubeShortsKey] ?: true)
            }.distinctUntilChanged()
            combine(filter, retryVersion, settings) { selected, _, policy -> selected to policy }
                .collectLatest { (selected, policy) ->
                    if (activeFilters != policy) {
                        activeFilters = policy
                        summaryPage = null
                        viewStateMap.clear()
                        firstPageErrors.clear()
                        nextPageErrors.clear()
                        visitedContinuations.clear()
                        val obsoleteJobs = loadingMore.values.toList()
                        loadingMore.clear()
                        obsoleteJobs.forEach { it.cancel() }
                    }
                    val key = selected?.value.orEmpty()
                    // A hidden tab's continuation cannot publish; don't keep downloading it.
                    val retired = loadingMore.keys.filter { it != key }
                    retired.forEach { loadingMore.remove(it)?.cancel() }
                    if (if (selected == null) summaryPage != null else viewStateMap[key] != null) return@collectLatest
                    firstPageErrors.remove(key)
                    try {
                        val (hideExplicit, hideVideoSongs, hideShorts) = policy
                        if (selected == null) {
                            val result = YouTube.searchSummary(query).getOrThrow()
                            currentCoroutineContext().ensureActive()
                            if (filter.value != selected) return@collectLatest
                            summaryPage = result.filterExplicit(hideExplicit)
                                .filterVideoSongs(hideVideoSongs)
                                .filterYoutubeShorts(hideShorts)
                                .withoutRepeats()
                        } else {
                            val result = YouTube.search(query, selected).getOrThrow()
                            currentCoroutineContext().ensureActive()
                            if (filter.value != selected) return@collectLatest
                            viewStateMap[key] = ItemsPage(
                                result.items.distinctBy { it.id }
                                    .filterExplicit(hideExplicit)
                                    .filterVideoSongs(hideVideoSongs)
                                    .filterYoutubeShorts(hideShorts),
                                result.continuation,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (filter.value == selected) firstPageErrors[key] = true
                        reportException(e)
                    }
                }
        }
    }

    // youtube sometimes lists the same song twice in one section, and two rows with one key closed the app
    private fun SearchSummaryPage.withoutRepeats() =
        copy(summaries = summaries.map { section -> section.copy(items = section.items.distinctBy { it.id }) })

    fun loadMore(selected: YouTube.SearchFilter?, retry: Boolean = false) {
        if (filter.value != selected) return
        val filter = selected?.value ?: return
        val viewState = viewStateMap[filter] ?: return
        val continuation = viewState.continuation ?: return
        if (!retry && nextPageErrors[filter] == true) return
        if (loadingMore[filter]?.isActive == true) return
        val settings = activeFilters ?: return
        nextPageErrors.remove(filter)
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val visited = visitedContinuations[filter]?.toMutableSet() ?: mutableSetOf()
                var cursor: String? = continuation
                var merged = viewState.items
                // Skip a bounded run of completely filtered or repeated pages in one request.
                repeat(8) {
                    val token = cursor ?: return@repeat
                    val result = YouTube.searchContinuation(token).getOrThrow()
                    currentCoroutineContext().ensureActive()
                    if (viewStateMap[filter] !== viewState || activeFilters != settings || this@OnlineSearchViewModel.filter.value != selected) return@launch
                    val newItems = result.items.filterExplicit(settings.explicit).filterVideoSongs(settings.videos).filterYoutubeShorts(settings.shorts)
                    visited.add(token)
                    merged = (merged + newItems).distinctBy { it.id }
                    cursor = result.continuation?.takeUnless { it in visited }
                    if (merged.size > viewState.items.size || cursor == null) {
                        visitedContinuations[filter] = visited
                        viewStateMap[filter] = ItemsPage(merged, cursor)
                        return@launch
                    }
                }
                visitedContinuations[filter] = visited
                        viewStateMap[filter] = ItemsPage(merged, cursor)
                if (cursor != null) nextPageErrors[filter] = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (viewStateMap[filter] === viewState && this@OnlineSearchViewModel.filter.value == selected) nextPageErrors[filter] = true
                reportException(e)
            } finally {
                if (loadingMore[filter] === currentCoroutineContext()[Job]) loadingMore.remove(filter)
            }
        }
        loadingMore[filter] = job
        job.start()
    }
}
