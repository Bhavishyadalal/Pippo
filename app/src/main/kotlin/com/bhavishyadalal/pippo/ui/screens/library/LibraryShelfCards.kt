// LibraryShelfCards.kt
//
// What the Local and Cached tabs have in common: the songs they count, and the cards built from
// them - Songs, Playlist, Albums, Artist, then Recently added and Liked. Each tab adds its own
// pieces around these: Local its import cards, Cached the list of every cached song.

package com.bhavishyadalal.pippo.ui.screens.library

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.db.entities.Artist
import com.bhavishyadalal.pippo.db.entities.Playlist
import com.bhavishyadalal.pippo.db.entities.Song
import com.bhavishyadalal.pippo.ui.component.LikedCover
import com.bhavishyadalal.pippo.ui.screens.search.SearchHorizontalPadding
import com.bhavishyadalal.pippo.viewmodels.LibraryHomeViewModel
import com.bhavishyadalal.pippo.viewmodels.LibraryShelfKind
import com.bhavishyadalal.pippo.viewmodels.ShelfAlbum

/** What a Local or Cached tab counts. Only collected while the tab is open: the album grouping isn't free. */
@Immutable
class ShelfTabData(
    val kind: LibraryShelfKind,
    val songs: List<Song>,
    val liked: List<Song>,
    val albums: List<ShelfAlbum>,
    val artists: List<Artist>,
    val playlists: List<Playlist>,
) {
    /** The files imported from the phone, as opposed to downloads. Only the Local tab has any. */
    val files: List<Song> = songs.filter { it.song.isLocal }
}

/**
 * Null until the shelf's songs have been read once, so the tab waits a moment instead of flashing
 * its empty state. Collected with the lifecycle: watching the cache means looking at it every
 * couple of seconds, which has no business going on while the app is in the background.
 */
@Composable
fun collectShelfTabData(viewModel: LibraryHomeViewModel, kind: LibraryShelfKind): ShelfTabData? =
    collectShelfTabRead(viewModel, kind).data

internal data class ShelfTabRead(val data: ShelfTabData?, val failed: Boolean)

@Composable
internal fun collectShelfTabRead(viewModel: LibraryHomeViewModel, kind: LibraryShelfKind): ShelfTabRead {
    val shelf = viewModel.shelf(kind)
    val songsRead by shelf.songsRead.collectAsStateWithLifecycle()
    val albumsRead by shelf.albumsRead.collectAsStateWithLifecycle()
    val artistsRead by shelf.artistsRead.collectAsStateWithLifecycle()
    val playlistsRead by shelf.playlistsRead.collectAsStateWithLifecycle()
    return remember(kind, songsRead, albumsRead, artistsRead, playlistsRead) {
        val songs = songsRead.value
        val albums = albumsRead.value
        val artists = artistsRead.value
        val playlists = playlistsRead.value
        val failed = songsRead.failed || albumsRead.failed || artistsRead.failed || playlistsRead.failed
        val data = if (songs != null && albums != null && artists != null && playlists != null) {
            ShelfTabData(kind, songs, songs.filter { it.song.liked }, albums, artists, playlists)
        } else null
        ShelfTabRead(data, failed)
    }
}

/**
 * The four category cards, Recently added and Liked, each counting only the shelf's songs and
 * opening that shelf's own page. [spaceAbove] keeps the gap under whatever the tab puts first.
 */
internal fun LazyListScope.libraryShelfCards(
    data: ShelfTabData,
    navController: NavController,
    spaceAbove: Dp,
) {
    val key = data.kind.key

    item(key = "${key}_categories") {
        Spacer(modifier = Modifier.height(spaceAbove))
        LibraryCardGrid(
            listOf(
                LibraryCardEntry(stringResource(R.string.songs), data.songs.size, data.songs.take(4).map { it.song.thumbnailUrl }, {
                    navController.navigate("auto_playlist/$key")
                }),
                LibraryCardEntry(stringResource(R.string.lib_playlist), data.playlists.size, data.playlists.take(2).flatMap { it.thumbnails }, {
                    navController.navigate("library/$key/playlists")
                }),
                LibraryCardEntry(stringResource(R.string.albums), data.albums.size, data.albums.take(4).map { it.thumbnailUrl }, {
                    navController.navigate("library/$key/albums")
                }),
                LibraryCardEntry(
                    stringResource(R.string.lib_artist),
                    data.artists.size,
                    data.artists.take(4).map { it.artist.thumbnailUrl },
                    { navController.navigate("library/$key/artists") },
                    roundCovers = true,
                ),
            ),
        )
        Spacer(modifier = Modifier.height(10.dp))
    }

    item(key = "${key}_recently_added") {
        LibraryWideCard(
            title = stringResource(R.string.library_recently_added),
            count = data.songs.size,
            covers = data.songs.take(4).map { it.song.thumbnailUrl },
            onClick = { navController.navigate("library/$key/added") },
            modifier = Modifier.padding(horizontal = SearchHorizontalPadding),
        )
        Spacer(modifier = Modifier.height(10.dp))
    }

    // only the liked songs on this shelf; every liked song is on the All tab
    if (data.liked.isNotEmpty()) {
        item(key = "${key}_liked") {
            LibraryWideCard(
                title = stringResource(R.string.liked),
                count = data.liked.size,
                covers = data.liked.take(4).map { it.song.thumbnailUrl },
                onClick = { navController.navigate("auto_playlist/${key}_liked") },
                sharedElementKey = "playlist-${key}_liked",
                art = { LikedCover(it) },
                modifier = Modifier.padding(horizontal = SearchHorizontalPadding),
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}
