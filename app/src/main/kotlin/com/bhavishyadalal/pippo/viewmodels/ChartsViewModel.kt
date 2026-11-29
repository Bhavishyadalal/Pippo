// ChartsViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.pages.ChartsPage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChartsViewModel @Inject constructor() : ViewModel() {
    private val _chartsPage = MutableStateFlow<ChartsPage?>(null)
    val chartsPage = _chartsPage.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun loadCharts() {
        if (!_isLoading.compareAndSet(false, true)) return
        viewModelScope.launch {
            _error.value = null

            YouTube.getChartsPage()
                .onSuccess { page ->
                    _chartsPage.value = page
                }
                .onFailure { e ->
                    _error.value = "Failed to load charts: ${e.message}"
                }

            _isLoading.value = false
        }
    }

    fun loadMore() {
        val page = _chartsPage.value ?: return
        val continuation = page.continuation ?: return
        if (!_isLoading.compareAndSet(false, true)) return
        viewModelScope.launch {
            _error.value = null
            YouTube.getChartsPage(continuation)
                .onSuccess { newPage ->
                    _chartsPage.value = page.copy(
                        sections = page.sections + newPage.sections,
                        continuation = newPage.continuation?.takeUnless { it == continuation },
                    )
                }
                .onFailure { e ->
                    _error.value = "Failed to load more: ${e.message}"
                }
            _isLoading.value = false
        }
    }
}
