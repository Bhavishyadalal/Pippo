// AlbumViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.AlbumItem
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.bhavishyadalal.pippo.utils.reportException
import com.bhavishyadalal.pippo.utils.ArtistImageResolver
import com.bhavishyadalal.pippo.utils.ArtistPageCache
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import com.bhavishyadalal.pippo.utils.OfflineMode
import com.bhavishyadalal.pippo.utils.Wikipedia
import com.bhavishyadalal.pippo.utils.AppleMusicAboutAlbum
import javax.inject.Inject

@HiltViewModel
class AlbumViewModel
@Inject
constructor(
    private val database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val albumId = savedStateHandle.get<String>("albumId")!!
    val playlistId = MutableStateFlow("")
    val albumWithSongs =
        database
            .albumWithSongs(albumId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    var otherVersions = MutableStateFlow<List<AlbumItem>>(emptyList())
    var releasesForYou = MutableStateFlow<List<AlbumItem>>(emptyList())
    var description = MutableStateFlow<String?>(null)
    var descriptionRuns = MutableStateFlow<List<com.music.innertube.models.Run>?>(null)

    /** the main artist's other albums and singles, newest first, without this one */
    val moreByArtist = MutableStateFlow<List<AlbumItem>>(emptyList())

    /** YouTube couldn't be reached and nothing was saved to show instead: the page offers a retry */
    val loadFailed = MutableStateFlow(false)
    val loading = MutableStateFlow(true)

    private var loadJob: Job? = null
    private var relatedJob: Job? = null
    private var moreByArtistFor: String? = null
    @Volatile private var generation = 0L

    init {
        load()
    }

    fun retry() {
        loadFailed.value = false
        load()
    }

    private fun load() {
        val owner = ++generation
        loading.value = true
        loadJob?.cancel()
        relatedJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
            val album = database.album(albumId).first()
            // a local album only lives on this phone, youtube would answer not found and the album would get deleted below
            if (album?.album?.isLocal == true) return@launch
            if (album?.description != null) {
                description.value = album.description
            }
            // a saved album can start its automix before YouTube has answered
            album?.album?.playlistId?.let { if (playlistId.value.isEmpty()) playlistId.value = it }
            if (OfflineMode.isOn) {
                loadFailed.value = album == null
                return@launch
            }
            album?.artists?.firstOrNull()?.id?.let { loadMoreByArtist(it, owner) }
            YouTube
                .album(albumId)
                .onSuccess {
                    currentCoroutineContext().ensureActive()
                    if (owner != generation) return@onSuccess
                    loadFailed.value = false
                    playlistId.value = it.album.playlistId
                    if (moreByArtist.value.isEmpty()) {
                        it.album.artists?.firstOrNull()?.id?.let { artistId -> loadMoreByArtist(artistId, owner) }
                    }
                    otherVersions.value = it.otherVersions
                    releasesForYou.value = it.releasesForYou
                    if (it.description != null) {
                        description.value = it.description
                    }
                    descriptionRuns.value = it.descriptionRuns
                    database.withTransaction {
                        currentCoroutineContext().ensureActive()
                        if (owner != generation) return@withTransaction
                        val current = database.album(albumId).first()
                        if (current == null) insert(it)
                        else update(current.album, it, current.artists)
                    }

                    val albumArtists = it.album.artists
                    if (albumArtists?.size == 1) {
                        albumArtists.firstOrNull()?.id?.let { artistId ->
                            launch(Dispatchers.IO) {
                                val artistEntity = database.getArtistById(artistId)
                                if (artistEntity != null && artistEntity.thumbnailUrl == null) {
                                    val preferredThumbnailUrl = ArtistImageResolver.resolveThumbnail(artistEntity)
                                    YouTube.artist(artistId).onSuccess { artistPage ->
                                        database.withTransaction {
                                        if (owner != generation) return@withTransaction
                                            getArtistById(artistId)?.let { currentArtist ->
                                                update(currentArtist, artistPage, preferredThumbnailUrl)
                                            }
                                        }
                                    }.onFailure {
                                        if (preferredThumbnailUrl != null) {
                                            database.withTransaction {
                                        if (owner != generation) return@withTransaction
                                                getArtistById(artistId)?.let { currentArtist ->
                                                    update(currentArtist.copy(thumbnailUrl = preferredThumbnailUrl))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (description.value == null && descriptionRuns.value == null) {
                        launch(Dispatchers.IO) {
                            val artistName = album?.artists?.firstOrNull()?.name
                                ?: database.albumWithSongs(albumId).first()?.artists?.firstOrNull()?.name
                            val wikiDescription = Wikipedia.fetchAlbumInfo(it.album.title, artistName)
                            if (wikiDescription != null) {
                                currentCoroutineContext().ensureActive()
                                if (owner != generation) return@launch
                                description.value = wikiDescription
                                val currentAlbum = database.album(albumId).first()
                                if (currentAlbum != null) {
                                    database.withTransaction {
                                        if (owner != generation) return@withTransaction
                                        update(currentAlbum.album.copy(description = wikiDescription))
                                    }
                                }
                            } else {
                                val appleDescription = AppleMusicAboutAlbum.fetchAlbumDescription(it.album.title, artistName)
                                if (appleDescription != null) {
                                    currentCoroutineContext().ensureActive()
                                    if (owner != generation) return@launch
                                    description.value = appleDescription
                                    val currentAlbum = database.album(albumId).first()
                                    if (currentAlbum != null) {
                                        database.withTransaction {
                                        if (owner != generation) return@withTransaction
                                            update(currentAlbum.album.copy(description = appleDescription))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }.onFailure {
                    if (it is CancellationException) throw it
                    currentCoroutineContext().ensureActive()
                    if (owner != generation) return@onFailure
                    reportException(it)
                    if (album == null || database.albumWithSongs(albumId).first()?.songs.isNullOrEmpty()) {
                        loadFailed.value = true
                    }
                    // A remote refresh failure is not a user-authorized deletion.
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (owner == generation) loadFailed.value = true
                reportException(error)
            } finally {
                if (owner == generation) loading.value = false
            }
        }
    }

    private fun loadMoreByArtist(artistId: String, owner: Long) {
        if (moreByArtistFor == artistId && moreByArtist.value.isNotEmpty()) return
        if (relatedJob?.isActive == true && moreByArtistFor == artistId) return
        relatedJob?.cancel()
        moreByArtistFor = artistId
        relatedJob = viewModelScope.launch(Dispatchers.IO) {
            if (OfflineMode.isOn) return@launch
            val page = ArtistPageCache.page(artistId)
                ?: YouTube.artist(artistId).getOrNull()?.also { ArtistPageCache.putPage(artistId, it) }
                ?: return@launch
            currentCoroutineContext().ensureActive()
            if (owner != generation) return@launch
            moreByArtist.value = page.sections
                .filter { it.items.firstOrNull() is AlbumItem }
                .flatMap { section -> section.items.filterIsInstance<AlbumItem>() }
                .filter { it.browseId != albumId }
                .distinctBy { it.browseId }
                .sortedByDescending { it.year ?: 0 }
                .take(16)
        }
    }
}
