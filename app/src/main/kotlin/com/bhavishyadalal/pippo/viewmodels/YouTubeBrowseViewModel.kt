// YouTubeBrowseViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.pages.BrowseResult
import com.bhavishyadalal.pippo.constants.HideExplicitKey
import com.bhavishyadalal.pippo.constants.HideVideoSongsKey
import com.bhavishyadalal.pippo.constants.HideYoutubeShortsKey
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class YouTubeBrowseViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val browseId = savedStateHandle.get<String>("browseId")!!
    private val params = savedStateHandle.get<String>("params")

    val result = MutableStateFlow<BrowseResult?>(null)
    val failed = MutableStateFlow(false)
    private var loadJob: kotlinx.coroutines.Job? = null

    init { retry() }

    fun retry() {
        loadJob?.cancel()
        failed.value = false
        loadJob = viewModelScope.launch {
            val hideExplicit = context.dataStore.get(HideExplicitKey, false)
            val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
            val hideYoutubeShorts = context.dataStore.get(HideYoutubeShortsKey, true)
            YouTube
                .browse(browseId, params)
                .onSuccess {
                    if (!kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) return@onSuccess
                    result.value = it
                        .filterExplicit(hideExplicit)
                        .filterVideoSongs(hideVideoSongs)
                        .filterYoutubeShorts(hideYoutubeShorts)
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (!kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) return@onFailure
                    failed.value = true
                    reportException(it)
                }
        }
    }
}
