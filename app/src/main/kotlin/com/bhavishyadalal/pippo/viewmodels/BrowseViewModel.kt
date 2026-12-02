// BrowseViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.YTItem
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BrowseViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val browseId: String? = savedStateHandle.get<String>("browseId")

    val items = MutableStateFlow<List<YTItem>?>(null)
    val failed = MutableStateFlow(false)
    private var loadJob: kotlinx.coroutines.Job? = null
    val title = MutableStateFlow<String?>("")

    init { retry() }

    fun retry() {
        loadJob?.cancel()
        failed.value = false
        loadJob = viewModelScope.launch {
            browseId?.let {
                YouTube.browse(browseId, null).onSuccess { result ->

                    kotlinx.coroutines.currentCoroutineContext().let { if (!it[kotlinx.coroutines.Job]!!.isActive) return@onSuccess }
                    title.value = result.title

                    val allItems = result.items.flatMap { it.items }
                    items.value = allItems
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    if (!kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) return@onFailure
                    failed.value = true
                    reportException(it)
                }
            } ?: run { failed.value = true }
        }
    }
}
