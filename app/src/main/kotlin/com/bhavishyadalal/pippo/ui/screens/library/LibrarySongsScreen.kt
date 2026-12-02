// LibrarySongsScreen.kt

package com.bhavishyadalal.pippo.ui.screens.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.bhavishyadalal.pippo.ui.theme.LocalPureBlack
import com.bhavishyadalal.pippo.LocalPlayerConnection
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.bhavishyadalal.pippo.playback.queues.ListQueue
import com.bhavishyadalal.pippo.ui.component.LocalMenuState
import com.bhavishyadalal.pippo.ui.component.SongSwipeBox
import com.bhavishyadalal.pippo.ui.component.librarySwipeAction
import com.bhavishyadalal.pippo.ui.component.queueSwipeAction
import com.bhavishyadalal.pippo.ui.menu.SongMenu
import com.bhavishyadalal.pippo.viewmodels.LibraryHomeViewModel

@Composable
fun LibrarySongsScreen(
    navController: NavController,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = LocalPureBlack.current,
) {
    val viewModel: LibraryHomeViewModel = hiltViewModel()
    val read by viewModel.songsRead.collectAsState()
    val songs = read.value.orEmpty()
    val playerConnection = LocalPlayerConnection.current ?: return
    val menuState = LocalMenuState.current
    val songsTitle = stringResource(R.string.songs)

    LibraryEntityListScreen(
        title = songsTitle,
        subtitle = stringResource(R.string.lib_songs_subtitle),
        searchPlaceholder = stringResource(R.string.lib_songs_search),
        items = songs,
        readLoading = read.value == null,
        readFailed = read.failed,
        idOf = { it.id },
        nameOf = { it.song.title },
        subtitleOf = { it.artists.joinToString { a -> a.name }.ifBlank { null } },
        thumbnailOf = { it.song.thumbnailUrl },
        playingIdOf = { it.id },
        onClick = {},
        onVisibleItemClick = { song, ordered ->
            val start = ordered.indexOfFirst { it.id == song.id }
            if (start < 0) return@LibraryEntityListScreen
            playerConnection.playQueue(
                ListQueue(
                    title = songsTitle,
                    collectionId = "library:songs",
                    items = ordered.map { it.toMediaItem() },
                    startIndex = start,
                ),
            )
        },
        onLongClick = { song ->
            menuState.show {
                SongMenu(
                    originalSong = song,
                    navController = navController,
                    onDismiss = menuState::dismiss,
                )
            }
        },
        modifier = modifier,
        pureBlack = pureBlack,
        // left queues the song, right takes it out of the library (it's already in it)
        rowWrapper = { song, row ->
            SongSwipeBox(
                slab = false,
                library = { librarySwipeAction(song.song) },
                queue = { queueSwipeAction { song.toMediaItem() } },
            ) {
                row()
            }
        },
    )
}
