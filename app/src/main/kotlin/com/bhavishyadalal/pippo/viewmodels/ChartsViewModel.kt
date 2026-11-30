// ChartsViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.pages.ChartsPage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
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

    fun loadCharts() = load {
        YouTube.getChartsPage().getOrThrow()
    }

    fun loadMore() {
        val page = _chartsPage.value ?: return
        val continuation = page.continuation ?: return
        load {
            val nextPage = YouTube.getChartsPage(continuation).getOrThrow()
            page.copy(
                sections = page.sections + nextPage.sections,
                continuation = nextPage.continuation?.takeUnless { it == continuation },
            )
        }
    }

    private fun load(request: suspend () -> ChartsPage) {
        if (!_isLoading.compareAndSet(false, true)) return
        viewModelScope.launch {
            _error.value = null
            try {
                _chartsPage.value = request()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _error.value = "Failed to load charts: ${error.message}"
            } finally {
                _isLoading.value = false
            }
        }
    }
}
