// LibraryImportedScreen.kt
//
// "Imported from Spotify": every song one service brought in, in the same A-Z list as Songs, with the
// service's own icon where the Library home has the avatar.

package com.bhavishyadalal.pippo.ui.screens.library

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.bhavishyadalal.pippo.ui.theme.LocalPureBlack
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.ui.screens.search.AvatarSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.bhavishyadalal.pippo.LocalPlayerConnection
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.bhavishyadalal.pippo.playback.queues.ListQueue
import com.bhavishyadalal.pippo.ui.component.LocalMenuState
import com.bhavishyadalal.pippo.ui.component.SongSwipeBox
import com.bhavishyadalal.pippo.ui.component.librarySwipeAction
import com.bhavishyadalal.pippo.ui.component.queueSwipeAction
import com.bhavishyadalal.pippo.ui.component.removeImportSwipeAction
import com.bhavishyadalal.pippo.ui.menu.SongMenu
import com.bhavishyadalal.pippo.viewmodels.LibraryImportedViewModel

@Composable
fun LibraryImportedScreen(
    navController: NavController,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = LocalPureBlack.current,
) {
    val viewModel: LibraryImportedViewModel = hiltViewModel()
    val read by viewModel.songsRead.collectAsState()
    val songs = read.value.orEmpty()
    val playerConnection = LocalPlayerConnection.current ?: return
    val menuState = LocalMenuState.current
    val source = viewModel.source

    val label = source?.label ?: stringResource(R.string.lib_imported_unknown_source)
    val queueTitle = stringResource(R.string.lib_imported_queue_title, label)
    val sourceIcon: (@Composable () -> Unit)? = if (source != null) {
        { ImportSourceIcon(source, size = AvatarSize) }
    } else {
        null
    }

    LibraryEntityListScreen(
        title = source?.label ?: stringResource(R.string.library_tab_imported),
        subtitle = pluralStringResource(R.plurals.lib_imported_songs_subtitle, songs.size, songs.size, label),
        searchPlaceholder = stringResource(R.string.lib_imported_search, label),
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
                    title = queueTitle,
                    collectionId = "library:import:${source?.key.orEmpty()}",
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
        rowWrapper = { song, row ->
            SongSwipeBox(
                slab = false,
                library = { if (source != null) removeImportSwipeAction(song.song, source) else librarySwipeAction(song.song) },
                queue = { queueSwipeAction { song.toMediaItem() } },
            ) {
                row()
            }
        },
        trailing = sourceIcon,
    )
}
