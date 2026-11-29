// ExploreViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.filterExplicit
import com.music.innertube.pages.ExplorePage
import com.bhavishyadalal.pippo.constants.HideExplicitKey
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get
import com.bhavishyadalal.pippo.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ExploreViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    val database: MusicDatabase,
) : ViewModel() {
    val explorePage = MutableStateFlow<ExplorePage?>(null)

    val loadFailed = MutableStateFlow(false)

    private suspend fun load() {
        val page = YouTube.explore().getOrThrow()
        val artists = database.allArtistsByPlayTime().first()
        val artistRanks = artists.mapIndexed { index, artist -> artist.id to index }.toMap()
        val favouriteRanks = artists.filter { it.artist.bookmarkedAt != null }
            .mapIndexed { index, artist -> artist.id to index }.toMap()
        explorePage.value = page.copy(
            newReleaseAlbums = page.newReleaseAlbums.sortedBy { album ->
                album.artists.orEmpty().firstNotNullOfOrNull { artist ->
                    artist.id?.let { favouriteRanks[it] ?: artistRanks[it] }
                } ?: Int.MAX_VALUE
            }.filterExplicit(context.dataStore.get(HideExplicitKey, false)),
        )
    }

    fun retry() {
        if (loadFailed.compareAndSet(true, false)) fetch()
    }

    private fun fetch() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                load()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                loadFailed.value = true
                reportException(error)
            }
        }
    }

    init {
        fetch()
    }
}
