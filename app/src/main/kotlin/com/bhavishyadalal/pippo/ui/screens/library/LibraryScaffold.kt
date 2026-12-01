// LibraryScaffold.kt
//
// The page frame every Library screen shares (collapsing title, search pill, the list below) and
// the search that runs inside it.

package com.bhavishyadalal.pippo.ui.screens.library

import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import com.bhavishyadalal.pippo.ui.component.RemoteFocus
import com.bhavishyadalal.pippo.ui.component.RoundedHighlight
import com.bhavishyadalal.pippo.ui.theme.PippoFilterColors

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.db.entities.Album
import com.bhavishyadalal.pippo.db.entities.Artist
import com.bhavishyadalal.pippo.db.entities.Playlist
import com.bhavishyadalal.pippo.db.entities.Song
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.bhavishyadalal.pippo.models.toMediaMetadata
import com.bhavishyadalal.pippo.playback.queues.ListQueue
import com.bhavishyadalal.pippo.playback.queues.YouTubeQueue
import com.bhavishyadalal.pippo.ui.component.GlassState
import com.bhavishyadalal.pippo.ui.component.glassRoot
import com.bhavishyadalal.pippo.ui.screens.search.SearchColors
import com.bhavishyadalal.pippo.ui.screens.search.SearchField
import com.bhavishyadalal.pippo.ui.screens.search.SearchGlassTopBar
import com.bhavishyadalal.pippo.ui.screens.search.SearchHorizontalPadding
import com.bhavishyadalal.pippo.ui.screens.search.searchTopBarHeight
import com.bhavishyadalal.pippo.viewmodels.ShelfAlbum
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.Artist as InnertubeArtist
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem

/**
 * Shared page frame for every Library screen: collapsing title/subtitle, a pinned search pill, and
 * the caller's content below.
 *
 * Every Library screen carries its own search that only covers that screen's contents, which is
 * why the field lives in the scaffold rather than in one global place.
 */
@Composable
fun LibraryScaffold(
    title: String,
    subtitle: String?,
    searchPlaceholder: String,
    query: TextFieldValue,
    onQueryChange: (TextFieldValue) -> Unit,
    listState: LazyListState,
    glassState: GlassState,
    collapseProvider: () -> Float,
    pureBlack: Boolean,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SearchColors.page(pureBlack)),
    ) {
        // Only the list is recorded. The top bar draws this recording as its glass, so recording
        // the bar too made the node draw itself: a native stack overflow the moment a scroll
        // settled with the title collapsed. The bar stays a sibling, as on Search.
        // Recorded while scrolling too: the bar's blur stays up through a scroll instead of
        // dropping out and coming back when the list settles.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .glassRoot(glassState, isActive = { collapseProvider() > 0.01f }),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = searchTopBarHeight(
                        withTitle = true,
                        titleBlockHeight = if (subtitle != null) LibraryTitleBlockHeight else 62.dp,
                    ),
                    bottom = bottomInset + 24.dp,
                ),
                content = content,
            )
        }

        SearchGlassTopBar(
            glassState = glassState,
            progressProvider = collapseProvider,
            pureBlack = pureBlack,
            title = title,
            subtitle = subtitle,
            titleBlockHeight = if (subtitle != null) LibraryTitleBlockHeight else 62.dp,
            trailing = trailing,
        ) {
            SearchField(
                value = query,
                onValueChange = onQueryChange,
                onSearch = { focusManager.clearFocus() },
                placeholder = searchPlaceholder,
                leading = {
                    Icon(painterResource(R.drawable.search_outline), contentDescription = null,
                        tint = PippoFilterColors.secondary, modifier = Modifier.size(20.dp))
                },
                trailing = if (query.text.isNotEmpty()) {
                    {
                        Box(
                            Modifier.size(48.dp).clip(CircleShape)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = RoundedHighlight(24.dp), role = Role.Button) {
                                    onQueryChange(TextFieldValue())
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.close), contentDescription = stringResource(R.string.pippo_library_clear_search),
                                tint = PippoFilterColors.secondary, modifier = Modifier.size(18.dp))
                        }
                    }
                } else null,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Search within the library
// ---------------------------------------------------------------------------------------------

internal fun androidx.compose.foundation.lazy.LazyListScope.librarySearchResults(
    results: List<YTItem>,
    query: String,
    onOpen: (YTItem) -> Unit,
) {
    if (results.isEmpty()) {
        item(key = "no_results") {
            LibraryEmptyState(
                title = stringResource(R.string.pippo_library_no_results),
                text = stringResource(R.string.lib_no_results, query),
                icon = R.drawable.search_off,
            )
        }
        return
    }
    items(results, key = { "${it.javaClass.name}:${it.id}" }) { item ->
        val subtitle = when (item) {
            is SongItem -> item.artists.joinToString { it.name }
            is AlbumItem -> stringResource(R.string.lib_album)
            is ArtistItem -> stringResource(R.string.lib_artist)
            is PlaylistItem -> stringResource(R.string.lib_playlist)
        }
        LibraryListRow(
            title = item.title,
            subtitle = subtitle,
            thumbnailUrl = item.thumbnail,
            onClick = { onOpen(item) },
            onLongClick = { onOpen(item) },
            round = item is ArtistItem,
            songId = (item as? SongItem)?.id,
            // albums and playlists open growing out of their cover, as from Home
            sharedElementKey = com.bhavishyadalal.pippo.ui.component.coverTransitionKey(item),
        )
    }
}

/**
 * Opens what a search result or pinned tile stands for. [librarySongs] is where a song result is
 * looked up first: a file imported from the device has no YouTube id to start a radio from, so it
 * plays from its file instead - starting a radio with it would fail on the spot.
 */
internal fun openLibraryItem(
    item: YTItem,
    navController: NavController,
    playerConnection: com.bhavishyadalal.pippo.playback.PlayerConnection?,
    librarySongs: List<Song> = emptyList(),
) {
    when (item) {
        is SongItem -> {
            val file = librarySongs.firstOrNull { it.id == item.id }?.takeIf { it.song.isLocal }
            if (file != null) {
                playerConnection?.playQueue(ListQueue(title = file.title, items = listOf(file.toMediaItem())))
            } else {
                playerConnection?.playQueue(YouTubeQueue.radio(item.toMediaMetadata()))
            }
        }
        is AlbumItem -> navController.navigate("album/${item.browseId}")
        is ArtistItem -> navController.navigate("artist/${item.id}")
        // the Library's own playlists have local ids; only YouTube ones open as online playlists
        is PlaylistItem -> navController.navigate(
            if (item.id.startsWith("LP")) "local_playlist/${item.id}" else "online_playlist/${item.id}"
        )
    }
}

internal fun searchLibrary(
    query: String,
    songs: List<Song>,
    artists: List<Artist>,
    albums: List<Album>,
    playlists: List<Playlist>,
): List<YTItem> {
    val results = ArrayList<YTItem>()
    songs.asSequence().filter { it.song.title.contains(query, ignoreCase = true) || it.artists.any { artist -> artist.name.contains(query, ignoreCase = true) } }.forEach {
        results += SongItem(
            id = it.id,
            title = it.title,
            artists = it.artists.map { a -> InnertubeArtist(name = a.name, id = a.id) },
            thumbnail = it.song.thumbnailUrl ?: "",
            explicit = it.song.explicit,
        )
    }
    artists.asSequence().filter { it.artist.name.contains(query, ignoreCase = true) }.forEach {
        results += ArtistItem(
            id = it.id,
            title = it.title,
            thumbnail = it.artist.thumbnailUrl,
            shuffleEndpoint = null,
            radioEndpoint = null,
        )
    }
    albums.asSequence().filter { it.album.title.contains(query, ignoreCase = true) }.forEach {
        results += AlbumItem(
            browseId = it.id,
            playlistId = it.album.playlistId ?: "",
            title = it.title,
            artists = it.artists.map { a -> InnertubeArtist(name = a.name, id = a.id) },
            thumbnail = it.album.thumbnailUrl ?: "",
            explicit = it.album.explicit,
        )
    }
    playlists.asSequence().filter { it.playlist.name.contains(query, ignoreCase = true) }.forEach {
        results += PlaylistItem(
            id = it.id,
            title = it.title,
            author = null,
            songCountText = null,
            thumbnail = it.thumbnails.firstOrNull(),
            playEndpoint = null,
            shuffleEndpoint = null,
            radioEndpoint = null,
        )
    }
    return results.distinctBy { it.javaClass.name to it.id }
}

/**
 * The library search, over one shelf's things only (the Local or Cached tab). An album whose only
 * trace is a file's tag has no page to open, so it isn't a result of its own - its songs are.
 */
internal fun searchShelf(
    query: String,
    songs: List<Song>,
    artists: List<Artist>,
    albums: List<ShelfAlbum>,
    playlists: List<Playlist>,
): List<YTItem> {
    val albumHits = albums.asSequence()
        .filter { it.albumId != null && it.title.contains(query, ignoreCase = true) }
        .map {
            AlbumItem(
                browseId = it.albumId!!,
                playlistId = "",
                title = it.title,
                artists = null,
                thumbnail = it.thumbnailUrl ?: "",
            )
        }
    // the same order as the Library's search: songs, artists, albums, playlists
    return (searchLibrary(query, songs, artists, emptyList(), emptyList()) +
        albumHits +
        searchLibrary(query, emptyList(), emptyList(), emptyList(), playlists)).distinctBy { it.javaClass.name to it.id }
}
