// GenreViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.PlaylistItem
import com.music.innertube.pages.BrowseResult
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class GenreViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val browseId = savedStateHandle.get<String>("browseId")!!
    private val params = savedStateHandle.get<String>("params")?.takeIf { it != "null" }

    val result = MutableStateFlow<BrowseResult?>(null)
    val failed = MutableStateFlow(false)
    private var loadJob: kotlinx.coroutines.Job? = null

    val communityPlaylists = MutableStateFlow<List<CommunityPlaylistItem>?>(null)

    init { retry() }

    fun retry() {
        loadJob?.cancel()
        failed.value = false
        loadJob = viewModelScope.launch {
            YouTube.browse(browseId, params)
                .onSuccess { page ->
                    if (!kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) return@onSuccess
                    result.value = page
                    loadCommunity(page)
                }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (!kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) return@onFailure
                    failed.value = true
                    reportException(it)
                }
        }
    }

    private suspend fun loadCommunity(page: BrowseResult) {
        val candidates = page.items
            .asSequence()
            .flatMap { it.items.asSequence() }
            .filterIsInstance<PlaylistItem>()
            .distinctBy { it.id }
            .take(3)
            .toList()

        if (candidates.isEmpty()) {
            communityPlaylists.value = emptyList()
            return
        }

        val resolved = java.util.Collections.synchronizedList(mutableListOf<CommunityPlaylistItem>())
        coroutineScope {
            candidates.map { playlist ->
                launch(Dispatchers.IO) {
                    YouTube.playlist(playlist.id).onSuccess { detail ->
                        val songs = detail.songs.take(6)
                        if (songs.isNotEmpty()) {
                            resolved.add(
                                CommunityPlaylistItem(
                                    playlist.copy(
                                        songCountText = detail.playlist.songCountText
                                            ?: playlist.songCountText
                                    ),
                                    songs,
                                )
                            )
                        }
                    }
                }
            }.forEach { it.join() }
        }
        communityPlaylists.value = resolved.sortedBy { item -> candidates.indexOfFirst { it.id == item.playlist.id } }
    }
}
