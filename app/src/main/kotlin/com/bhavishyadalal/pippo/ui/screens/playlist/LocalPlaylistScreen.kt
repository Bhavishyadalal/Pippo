// LocalPlaylistScreen.kt

package com.bhavishyadalal.pippo.ui.screens.playlist

import com.bhavishyadalal.pippo.playback.enqueueSongDownloads
import android.annotation.SuppressLint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastForEachReversed
import androidx.compose.ui.util.fastSumBy
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadService
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.bhavishyadalal.pippo.LocalDatabase
import com.bhavishyadalal.pippo.LocalDownloadUtil
import com.bhavishyadalal.pippo.LocalPlayerAwareWindowInsets
import com.bhavishyadalal.pippo.LocalPlayerConnection
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.constants.AccountNameKey
import com.bhavishyadalal.pippo.constants.PlaylistEditLockKey
import com.bhavishyadalal.pippo.constants.PlaylistSongSortDescendingKey
import com.bhavishyadalal.pippo.constants.PlaylistSongSortType
import com.bhavishyadalal.pippo.constants.PlaylistSongSortTypeKey
import com.bhavishyadalal.pippo.constants.PlaylistSortType
import com.bhavishyadalal.pippo.constants.ProfilePicUriKey
import com.mochyy.mochymusic.db.entities.PlaylistEvent
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import com.bhavishyadalal.pippo.utils.PlaylistMutationGate
import com.bhavishyadalal.pippo.utils.SyncUtils.PlaylistSyncResult
import com.bhavishyadalal.pippo.extensions.move
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.bhavishyadalal.pippo.playback.ExoDownloadService
import com.bhavishyadalal.pippo.playback.queues.ListQueue
import com.bhavishyadalal.pippo.ui.component.HomeCardHighlight
import com.bhavishyadalal.pippo.ui.component.BoneColor
import com.bhavishyadalal.pippo.ui.component.DefaultDialog
import com.bhavishyadalal.pippo.ui.component.DraggableScrollbar
import com.bhavishyadalal.pippo.ui.component.EmptyPlaceholder
import com.bhavishyadalal.pippo.playlistcover.PlaylistCoverStore
import com.bhavishyadalal.pippo.ui.component.LocalMenuState
import com.bhavishyadalal.pippo.ui.component.showEditPlaylistSheet
import com.bhavishyadalal.pippo.ui.component.SongSwipeBox
import com.bhavishyadalal.pippo.ui.component.TextFieldDialog
import com.bhavishyadalal.pippo.ui.component.librarySwipeAction
import com.bhavishyadalal.pippo.ui.component.queueSwipeAction
import com.bhavishyadalal.pippo.ui.component.removeFromPlaylistSwipeAction
import com.bhavishyadalal.pippo.ui.component.detail.CreatorUi
import com.bhavishyadalal.pippo.ui.component.detail.featuredArtistsOf
import com.bhavishyadalal.pippo.ui.component.detail.FeaturedArtistsRow
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistDetailScaffold
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistEndOfLine
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistHeader
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistSearchBar
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistModeBar
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistSectionTitle
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistSelectTick
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistSortControl
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistTrackBones
import com.bhavishyadalal.pippo.ui.component.detail.PlaylistTrackRow
import com.bhavishyadalal.pippo.ui.component.detail.playlistCoverHeight
import com.bhavishyadalal.pippo.ui.component.rememberRevealSeenState
import com.bhavishyadalal.pippo.ui.component.revealOnAppear
import com.bhavishyadalal.pippo.ui.menu.LocalPlaylistMenu
import com.bhavishyadalal.pippo.ui.menu.SelectionSongMenu
import com.bhavishyadalal.pippo.ui.menu.SongMenu
import com.bhavishyadalal.pippo.ui.utils.backToMain
import com.bhavishyadalal.pippo.utils.makeTimeString
import com.bhavishyadalal.pippo.utils.rememberEnumPreference
import com.bhavishyadalal.pippo.utils.rememberPreference
import com.bhavishyadalal.pippo.viewmodels.LocalPlaylistViewModel
import com.music.innertube.YouTube
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.time.LocalDateTime

private data class PlaylistMove(val movedId: Int, val anchorId: Int, val after: Boolean)

@SuppressLint("RememberReturnType")
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun LocalPlaylistScreen(
    navController: NavController,
    scrollBehavior: TopAppBarScrollBehavior,
    viewModel: LocalPlaylistViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val menuState = LocalMenuState.current
    val database = LocalDatabase.current
    val haptic = LocalHapticFeedback.current
    val playerConnection = LocalPlayerConnection.current ?: return
    val isPlaying by playerConnection.isEffectivelyPlaying.collectAsState()
    val mediaMetadata by playerConnection.mediaMetadata.collectAsState()
    val queueCollectionId by playerConnection.service.queueCollectionId.collectAsState()

    val playlist by viewModel.playlist.collectAsState()
    val songs by viewModel.playlistSongs.collectAsState()
    val mutableSongs = remember { mutableStateListOf<com.mochyy.mochymusic.db.entities.PlaylistSong>() }
    val playlistLength = remember(songs) { songs.fastSumBy { it.song.song.duration } }
    val occurrenceCounts = remember(songs) { songs.groupingBy { it.song.id }.eachCount() }
    val (sortType, onSortTypeChange) = rememberEnumPreference(PlaylistSongSortTypeKey, PlaylistSongSortType.CUSTOM)
    val (sortDescending, onSortDescendingChange) = rememberPreference(PlaylistSongSortDescendingKey, true)
    var locked by rememberPreference(PlaylistEditLockKey, defaultValue = true)
    var showSortDialog by remember { mutableStateOf(false) }
    val (accountName) = rememberPreference(AccountNameKey, "")
    val (profilePicUri) = rememberPreference(ProfilePicUriKey, "")

    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val pendingRemovals = remember { mutableSetOf<Int>() }
    val revealSeen = rememberRevealSeenState()

    var isSearching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }

    val filteredSongs = remember(songs, query) {
        if (query.text.isEmpty()) {
            songs
        } else {
            songs.filter { song ->
                song.song.song.title.contains(query.text, ignoreCase = true) ||
                    song.song.artists.fastAny { it.name.contains(query.text, ignoreCase = true) }
            }
        }
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(isSearching) {
        if (isSearching) focusRequester.requestFocus()
    }

    var inSelectMode by rememberSaveable { mutableStateOf(false) }
    val selection = rememberSaveable(
        saver = listSaver<MutableList<Int>, Int>(
            save = { it.toList() },
            restore = { it.toMutableStateList() }
        )
    ) { mutableStateListOf() }
    val onExitSelectionMode = {
        inSelectMode = false
        selection.clear()
    }

    val downloadUtil = LocalDownloadUtil.current
    var downloadState by remember { mutableIntStateOf(Download.STATE_STOPPED) }

    var syncJob by remember { mutableStateOf<Job?>(null) }
    var reorderPending by remember { mutableStateOf(false) }
    var deletePending by remember { mutableStateOf(false) }
    val editable: Boolean = playlist?.playlist?.isEditable == true
    // unlocking from the menu turns the rows into drag handles; the bar's tick locks them again
    val isEditingOrder = sortType == PlaylistSongSortType.CUSTOM && !locked && !isSearching && editable && !inSelectMode

    if (isSearching) {
        BackHandler {
            isSearching = false
            query = TextFieldValue()
        }
    } else if (inSelectMode) {
        BackHandler(onBack = onExitSelectionMode)
    } else if (isEditingOrder) {
        BackHandler { locked = true }
    }

    LaunchedEffect(songs) {
        selection.fastForEachReversed { mapId ->
            if (songs.find { it.map.id == mapId } == null) {
                selection.remove(Integer.valueOf(mapId))
            }
        }
    }

    LaunchedEffect(songs) {
        mutableSongs.apply {
            clear()
            addAll(songs)
        }
        if (songs.isEmpty()) {
            downloadState = Download.STATE_STOPPED
            return@LaunchedEffect
        }
        downloadUtil.aggregateDownloadState(songs.map { it.song.id }).collect { downloadState = it }
    }

    var showRemoveDownloadDialog by remember { mutableStateOf(false) }
    if (showRemoveDownloadDialog) {
        DefaultDialog(
            onDismiss = { showRemoveDownloadDialog = false },
            content = {
                Text(
                    text = stringResource(R.string.remove_download_playlist_confirm, playlist?.playlist?.name.orEmpty()),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 18.dp),
                )
            },
            buttons = {
                TextButton(onClick = { showRemoveDownloadDialog = false }) {
                    Text(text = stringResource(android.R.string.cancel))
                }
                TextButton(
                    onClick = {
                        showRemoveDownloadDialog = false
                        songs.forEach { song ->
                            DownloadService.sendRemoveDownload(context, ExoDownloadService::class.java, song.song.id, false)
                        }
                    }
                ) {
                    Text(text = stringResource(android.R.string.ok))
                }
            },
        )
    }

    var showDeletePlaylistDialog by remember { mutableStateOf(false) }
    if (showDeletePlaylistDialog) {
        DefaultDialog(
            onDismiss = { showDeletePlaylistDialog = false },
            content = {
                Text(
                    text = stringResource(R.string.delete_playlist_confirm, playlist?.playlist?.name.orEmpty()),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 18.dp)
                )
            },
            buttons = {
                TextButton(onClick = { showDeletePlaylistDialog = false }) {
                    Text(text = stringResource(android.R.string.cancel))
                }
                TextButton(
                    enabled = !deletePending && !reorderPending && syncJob?.isActive != true,
                    onClick = {
                        showDeletePlaylistDialog = false
                        val selected = playlist?.playlist ?: return@TextButton
                        val entry = navController.currentBackStackEntry
                        deletePending = true
                        (context.applicationContext as com.bhavishyadalal.pippo.App).applicationScope.launch(Dispatchers.Main.immediate) {
                            try {
                                withContext(Dispatchers.IO) {
                                    PlaylistMutationGate.run(selected.id) {
                                        val current = database.playlist(selected.id).first()?.playlist ?: return@run
                                        current.browseId?.let {
                                            val response = YouTube.deletePlaylist(it).getOrThrow()
                                            check(response.status.value in 200..299)
                                        }
                                        database.withTransaction { delete(current) }
                                        PlaylistCoverStore.deleteStale(context.applicationContext, selected.id, null)
                                    }
                                }
                                if (navController.currentBackStackEntry === entry) navController.popBackStack()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                com.bhavishyadalal.pippo.utils.reportException(error)
                                snackbarHostState.showSnackbar(context.getString(R.string.playlist_sync_failed))
                            } finally { deletePending = false }
                        }
                    }
                ) {
                    Text(text = stringResource(android.R.string.ok))
                }
            }
        )
    }

    val headerItems = when {
        isSearching -> 0
        songs.isEmpty() -> 1
        else -> 2
    }
    val lazyListState = rememberLazyListState()
    // each new search shows its matches from the first, not from wherever the last one was scrolled (#128)
    LaunchedEffect(query.text) {
        if (isSearching) lazyListState.scrollToItem(0)
    }
    var dragInfo by remember { mutableStateOf<PlaylistMove?>(null) }
    val canReorder by rememberUpdatedState(isEditingOrder && !deletePending)
    val reorderableState = rememberReorderableLazyListState(
        lazyListState = lazyListState,
        scrollThresholdPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    ) { fromItem, toItem ->
        if (canReorder && !reorderPending && syncJob?.isActive != true) {
            val from = mutableSongs.indexOfFirst { it.map.id == fromItem.key }
            val to = mutableSongs.indexOfFirst { it.map.id == toItem.key }
            if (from >= 0 && to >= 0 && from != to) {
                dragInfo = PlaylistMove(mutableSongs[from].map.id, mutableSongs[to].map.id, after = from < to)
                mutableSongs.move(from, to)
            }
        }
    }

    LaunchedEffect(reorderableState.isAnyItemDragging) {
        if (reorderableState.isAnyItemDragging) return@LaunchedEffect
        val pending = dragInfo ?: return@LaunchedEffect
        dragInfo = null
        reorderPending = true

        (context.applicationContext as com.bhavishyadalal.pippo.App).applicationScope.launch(Dispatchers.Main.immediate) {
            try {
                PlaylistMutationGate.run(viewModel.playlistId) {
                    var remoteMove: Triple<String, String, String?>? = null
                    var expectedOrder: List<Int>? = null
                    database.withTransaction {
                        val browseId = this.playlist(viewModel.playlistId).first()?.playlist?.browseId
                        val rows = playlistSongMaps(viewModel.playlistId, Int.MIN_VALUE)
                        val from = rows.indexOfFirst { it.id == pending.movedId }
                        val anchor = rows.indexOfFirst { it.id == pending.anchorId }
                        check(from >= 0 && anchor >= 0) { "Playlist changed while reordering" }
                        val to = anchor + (if (pending.after) 1 else 0) - (if (from < anchor) 1 else 0)
                        if (from == to) return@withTransaction

                        expectedOrder = rows.map { it.id }
                        val setVideoId = rows[from].setVideoId
                        if (browseId != null && setVideoId != null) {
                            val updated = rows.toMutableList().apply { move(from, to) }
                            val successor = updated.asSequence().drop(to + 1).firstNotNullOfOrNull { it.setVideoId }
                            remoteMove = Triple(browseId, setVideoId, successor)
                        }
                    }
                    remoteMove?.let { (browseId, id, successor) ->
                        withContext(Dispatchers.IO) {
                            val response = YouTube.moveSongPlaylist(browseId, id, successor).getOrThrow()
                            check(response.status.value in 200..299)
                        }
                    }
                    expectedOrder?.let { expected ->
                        database.withTransaction {
                            val rows = playlistSongMaps(viewModel.playlistId, Int.MIN_VALUE)
                            check(rows.map { it.id } == expected) { "Playlist changed during remote update" }
                            val from = rows.indexOfFirst { it.id == pending.movedId }
                            val anchor = rows.indexOfFirst { it.id == pending.anchorId }
                            check(from >= 0 && anchor >= 0)
                            val to = anchor + (if (pending.after) 1 else 0) - (if (from < anchor) 1 else 0)
                            if (from != to) move(viewModel.playlistId, rows[from].position, rows[to].position)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                com.bhavishyadalal.pippo.utils.reportException(error)
                if (!reorderableState.isAnyItemDragging) {
                    mutableSongs.clear()
                    mutableSongs.addAll(viewModel.playlistSongs.value)
                }
                snackbarHostState.showSnackbar(context.getString(R.string.playlist_move_failed))
            } finally {
                reorderPending = false
            }
        }
    }

    val coverUrl = remember(playlist, songs) {
        playlist?.thumbnails?.firstOrNull()
            ?: songs.firstOrNull { !it.song.song.thumbnailUrl.isNullOrEmpty() }?.song?.song?.thumbnailUrl
    }
    val featuredArtists = remember(songs) {
        featuredArtistsOf(songs.flatMap { it.song.artists }, id = { it.id }, name = { it.name })
    }
    val creatorAvatar = profilePicUri.takeIf { it.isNotBlank() }?.let { if (it.contains("://")) it else "file://$it" }

    fun play(
        items: List<com.mochyy.mochymusic.db.entities.PlaylistSong>,
        startIndex: Int = 0,
        filtered: Boolean = false,
    ) {
        val current = playlist ?: return
        if (startIndex !in items.indices) return
        playerConnection.playQueue(
            ListQueue(
                title = current.playlist.name,
                collectionId = "local_playlist:${current.id}" + (if (filtered) ":filtered" else ""),
                items = items.map { it.song.toMediaItem() },
                startIndex = startIndex,
            )
        )
        database.query { insert(PlaylistEvent(playlistId = current.id, timestamp = LocalDateTime.now())) }
    }

    val openPlaylistMenu: (() -> Unit)? = playlist?.let { currentPlaylist ->
        {
            menuState.show {
                LocalPlaylistMenu(
                    playlist = currentPlaylist,
                    songs = songs,
                    context = context,
                    downloadState = downloadState,
                    // Over the menu, not instead of it: Done comes back to it.
                    onEdit = {
                        val top = songs.minWithOrNull(compareBy({ it.map.position }, { it.map.id }))?.song
                        menuState.showEditPlaylistSheet(
                            playlist = currentPlaylist.playlist,
                            database = database,
                            context = context,
                            topSongId = top?.id,
                            topSongArtworkUrl = top?.song?.thumbnailUrl,
                        )
                    },
                    onSync = {
                        val browseId = currentPlaylist.playlist.browseId
                        if (browseId != null && !deletePending && !reorderPending && !reorderableState.isAnyItemDragging && syncJob?.isActive != true) {
                            syncJob = coroutineScope.launch {
                                val message = when (viewModel.syncNow(browseId)) {
                                    PlaylistSyncResult.Applied -> R.string.playlist_synced
                                    PlaylistSyncResult.Deferred, PlaylistSyncResult.Superseded -> R.string.playlist_sync_deferred
                                    PlaylistSyncResult.Failed -> R.string.playlist_sync_failed
                                }
                                snackbarHostState.showSnackbar(context.getString(message))
                            }
                        }
                    },
                    onDelete = { if (!deletePending && !reorderPending) showDeletePlaylistDialog = true },
                    onDownload = {
                        when (downloadState) {
                            Download.STATE_COMPLETED -> showRemoveDownloadDialog = true
                            Download.STATE_DOWNLOADING -> downloadUtil.stopUnfinished(songs.map { it.song.id })
                            else -> {
                                enqueueSongDownloads(context, songs.map { song -> song.song.id to song.song.song.title })
                            }
                        }
                    },
                    onQueue = {
                        playerConnection.addToQueue(items = songs.map { it.song.toMediaItem() })
                    },
                    onDismiss = { menuState.dismiss() },
                    locked = locked,
                    onToggleLock = {
                        locked = !locked
                        // dragging only means something in your own order
                        if (!locked) onSortTypeChange(PlaylistSongSortType.CUSTOM)
                    },
                    onShowSortDialog = { showSortDialog = true },
                    onSearch = { isSearching = true },
                    onPlayNext = {
                        playerConnection.playNext(songs.map { it.song.toMediaItem() })
                    },
                    navController = navController,
                )
            }
        }
    }

    PlaylistDetailScaffold(
        sharedElementKey = "playlist-${viewModel.playlistId}",
        coverUrl = coverUrl,
        lazyListState = lazyListState,
        onBackClick = { navController.navigateUp() },
        onBackLongClick = { navController.backToMain() },
        contentPadding = LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom)
            .union(WindowInsets.ime).asPaddingValues(),
        onMoreClick = openPlaylistMenu,
        topBarOverride = if (isSearching) {
            {
                PlaylistSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.search_in_playlist),
                    focusRequester = focusRequester,
                    onClose = {
                        isSearching = false
                        query = TextFieldValue()
                    },
                )
            }
        } else null,
        modeBar = when {
            inSelectMode -> PlaylistModeBar.Select(
                count = selection.size,
                allSelected = selection.size == songs.size && selection.isNotEmpty(),
                onToggleAll = {
                    val selectAll = selection.size != songs.size
                    selection.clear()
                    if (selectAll) selection.addAll(songs.map { it.map.id })
                },
                onMore = {
                    menuState.show {
                        SelectionSongMenu(
                            songSelection = selection.mapNotNull { mapId -> songs.find { it.map.id == mapId }?.song },
                            songPosition = selection.mapNotNull { mapId -> songs.find { it.map.id == mapId }?.map },
                            onDismiss = menuState::dismiss,
                            clearAction = onExitSelectionMode
                        )
                    }
                },
                onClose = onExitSelectionMode,
            )
            isEditingOrder -> PlaylistModeBar.EditOrder(
                onMore = openPlaylistMenu,
                onDone = { locked = true },
            )
            else -> null
        },
        overlay = {
            DraggableScrollbar(
                modifier = Modifier
                    .padding(LocalPlayerAwareWindowInsets.current.union(WindowInsets.ime).asPaddingValues())
                    .align(Alignment.CenterEnd),
                scrollState = lazyListState,
                headerItems = headerItems
            )
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .windowInsetsPadding(LocalPlayerAwareWindowInsets.current.union(WindowInsets.ime))
                    .align(Alignment.BottomCenter),
            )
        },
    ) {
        val currentPlaylist = playlist
        if (currentPlaylist == null) {
            item(key = "loading_header") {
                Spacer(Modifier.height(playlistCoverHeight() * 0.975f))
            }
            item(key = "loading_tracks") {
                PlaylistTrackBones()
            }
            return@PlaylistDetailScaffold
        }

        if (songs.isEmpty() && currentPlaylist.playlist.remoteSongCount == 0) {
            item(key = "empty_placeholder") {
                EmptyPlaceholder(
                    icon = R.drawable.music_note,
                    text = stringResource(R.string.playlist_is_empty),
                    modifier = Modifier.animateItem()
                )
            }
        } else if (!isSearching) {
            item(key = "playlist_header") {
                val isThisQueue = queueCollectionId == "local_playlist:${currentPlaylist.id}"
                val savedRemote = currentPlaylist.playlist.browseId != null && !currentPlaylist.playlist.isEditable
                PlaylistHeader(
                    onSearchClick = { isSearching = true },
                    title = currentPlaylist.playlist.name,
                    creators = if (accountName.isNotBlank()) listOf(CreatorUi(name = accountName, avatarUrl = creatorAvatar)) else emptyList(),
                    stats = playlistStats(
                        context.resources.getQuantityString(R.plurals.n_song, songs.size, songs.size),
                        playlistLength,
                    ),
                    isPlaying = isThisQueue && isPlaying,
                    onPlayClick = {
                        if (isThisQueue) playerConnection.togglePlayPause() else play(songs)
                    },
                    onShuffleClick = { play(songs.shuffled()) },
                    isSaved = if (savedRemote) currentPlaylist.playlist.bookmarkedAt != null else null,
                    onSaveClick = {
                        database.query { update(currentPlaylist.playlist.toggleLike()) }
                    },
                    sortControl = {
                        PlaylistSortControl(
                            current = sortType,
                            descending = sortDescending,
                            options = PlaylistSongSortType.entries,
                            label = { stringResource(playlistSortLabel(it)) },
                            onSelect = onSortTypeChange,
                            onToggleDirection = { onSortDescendingChange(!sortDescending) },
                            showDirection = { it != PlaylistSongSortType.CUSTOM },
                        )
                    },
                )
            }
        }

        if (!isSearching && songs.isNotEmpty()) {
            item(key = "repair_downloads") {
                PlaylistRepair(songs.map { it.song }, downloadUtil)
            }
        }

        itemsIndexed(
            items = if (isSearching) filteredSongs else mutableSongs,
            key = { _, song -> song.map.id },
            contentType = { _, _ -> "track" },
        ) { index, song ->
            ReorderableItem(
                state = reorderableState,
                key = song.map.id,
            ) {
                val currentItem by rememberUpdatedState(song)

                fun removeWithUndo() {
                    val removed = currentItem
                    if (!pendingRemovals.add(removed.map.id)) return
                    (context.applicationContext as com.bhavishyadalal.pippo.App).applicationScope.launch(Dispatchers.Main.immediate) {
                        try {
                            val (row, browseId, remoteId) = PlaylistMutationGate.run(removed.map.playlistId) {
                                val current = withContext(Dispatchers.IO) {
                                    database.playlistSongMaps(removed.map.playlistId, Int.MIN_VALUE)
                                        .firstOrNull { it.id == removed.map.id }
                                } ?: return@run null
                                val browseId = withContext(Dispatchers.IO) {
                                    database.playlistEntity(current.playlistId)?.browseId
                                }
                                val remoteId = current.setVideoId
                                if (browseId != null && remoteId != null) {
                                    withContext(Dispatchers.IO) {
                                        val response = YouTube.removeFromPlaylist(browseId, current.songId, remoteId).getOrThrow()
                                        check(response.status.value in 200..299)
                                    }
                                }
                                var removedMap: PlaylistSongMap? = null
                                database.withTransaction {
                                    if (playlistEntity(current.playlistId)?.browseId != browseId) return@withTransaction
                                    val row = playlistSongMaps(current.playlistId, Int.MIN_VALUE).firstOrNull { it.id == current.id }
                                        ?: return@withTransaction
                                    if (row.songId != current.songId || row.setVideoId != remoteId) return@withTransaction
                                    delete(row)
                                    removedMap = row
                                }
                                removedMap?.let { Triple(it, browseId, remoteId) }
                            } ?: throw IllegalStateException("Playlist changed during removal")
                            val undoClaimed = java.util.concurrent.atomic.AtomicBoolean(false)
                            com.bhavishyadalal.pippo.ui.component.TopToaster.show(
                                text = context.getString(
                                    R.string.playlist_removed_song_from,
                                    removed.song.song.title,
                                    playlist?.playlist?.name ?: context.getString(R.string.playlist_fallback_name),
                                ),
                                thumbnail = removed.song.song.thumbnailUrl,
                                iconRes = R.drawable.playlist_add,
                                actionLabel = context.getString(R.string.undo),
                                onAction = undo@{
                                    if (!undoClaimed.compareAndSet(false, true)) return@undo
                                    (context.applicationContext as com.bhavishyadalal.pippo.App).applicationScope.launch(Dispatchers.Main.immediate) {
                                        try {
                                            PlaylistMutationGate.run(row.playlistId) {
                                                val newRemoteId = if (browseId != null && remoteId != null) {
                                                    withContext(Dispatchers.IO) {
                                                        check(database.playlistEntity(row.playlistId)?.browseId == browseId)
                                                        com.bhavishyadalal.pippo.utils.addRemotePlaylistOccurrence(browseId, row.songId)
                                                            .also { check(it != remoteId) }
                                                    }
                                                } else null
                                                database.withTransaction {
                                                    if (playlistEntity(row.playlistId)?.browseId != browseId) return@withTransaction
                                                    val entries = playlistSongMaps(row.playlistId, Int.MIN_VALUE)
                                                    if (newRemoteId != null && entries.any { it.setVideoId == newRemoteId }) return@withTransaction
                                                    if (newRemoteId != null) {
                                                        // The remote service appends a restored occurrence.
                                                        insert(row.copy(id = 0, setVideoId = newRemoteId, position = nextPlaylistPosition(row.playlistId)))
                                                    } else if (entries.none { it.id == row.id }) {
                                                        insert(row.copy(position = Int.MAX_VALUE))
                                                        move(row.playlistId, Int.MAX_VALUE, row.position)
                                                    }
                                                }
                                            }
                                        } catch (error: kotlinx.coroutines.CancellationException) {
                                            throw error
                                        } catch (_: Exception) {
                                            coroutineScope.launch { snackbarHostState.showSnackbar(context.getString(R.string.playlist_sync_failed)) }
                                        }
                                    }
                                },
                            )
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            coroutineScope.launch { snackbarHostState.showSnackbar(context.getString(R.string.playlist_sync_failed)) }
                        } finally {
                            pendingRemovals.remove(removed.map.id)
                        }
                    }
                }

                val onCheckedChange: (Boolean) -> Unit = {
                    if (it) selection.add(song.map.id) else selection.remove(Integer.valueOf(song.map.id))
                }

                val content: @Composable () -> Unit = {
                    val playlistQueueId = "local_playlist:${currentPlaylist.id}"
                    val usingFilteredQueue = isSearching && query.text.isNotEmpty()
                    val active = song.song.id == mediaMetadata?.id &&
                        occurrenceCounts[song.song.id] == 1 &&
                        queueCollectionId == (playlistQueueId + (if (usingFilteredQueue) ":filtered" else ""))
                    PlaylistTrackRow(
                        thumbnailUrl = song.song.song.thumbnailUrl,
                        songId = song.song.id,
                        title = song.song.song.title,
                        subtitle = "${song.song.artists.joinToString { it.name }} • ${makeTimeString(song.song.song.duration * 1000L)}",
                        isActive = active,
                        isPlaying = active && isPlaying,
                        modifier = Modifier.revealOnAppear(
                            key = "track_${song.map.id}",
                            seenState = revealSeen,
                            delayMillis = minOf(index, 8) * 28,
                        ),
                        onClick = {
                            if (inSelectMode) {
                                onCheckedChange(!selection.contains(song.map.id))
                            } else if (active && !usingFilteredQueue) {
                                playerConnection.togglePlayPause()
                            } else {
                                // Match the exact row, not its media ID. A filtered list is its own queue.
                                val visible = if (isSearching) filteredSongs else songs
                                play(visible, startIndex = visible.indexOfFirst { it.map.id == song.map.id }, filtered = usingFilteredQueue)
                            }
                        },
                        onLongClick = {
                            if (!inSelectMode) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                inSelectMode = true
                                onCheckedChange(true)
                            }
                        },
                        onMenuClick = {
                            menuState.show {
                                SongMenu(
                                    originalSong = song.song,
                                    playlistSong = song,
                                    playlistBrowseId = playlist?.playlist?.browseId,
                                    navController = navController,
                                    onDismiss = menuState::dismiss,
                                )
                            }
                        },
                        selected = inSelectMode && selection.contains(song.map.id),
                        trailing = when {
                            inSelectMode -> {
                                { PlaylistSelectTick(checked = selection.contains(song.map.id)) }
                            }
                            // only the handle while reordering, so a tap can't open a menu mid-drag
                            isEditingOrder -> {
                                {
                                    IconButton(
                                        onClick = { },
                                        modifier = Modifier.draggableHandle(),
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.drag_handle),
                                            contentDescription = stringResource(R.string.playlist_drag_to_move),
                                            tint = Color.White.copy(alpha = 0.78f),
                                        )
                                    }
                                }
                            }
                            else -> null
                        },
                    )
                }

                SongSwipeBox(
                    modifier = Modifier.animateItem(),
                    enabled = !inSelectMode,
                    // in your own playlist the library action takes the song out; a saved one you
                    // can't edit adds it to your library instead. Settings > Gesture sets the side.
                    library = {
                        if (editable) {
                            removeFromPlaylistSwipeAction { removeWithUndo() }
                        } else {
                            librarySwipeAction(song.song.song)
                        }
                    },
                    queue = { queueSwipeAction { song.song.toMediaItem() } },
                ) {
                    content()
                }
            }
        }

        if (!isSearching && editable) {
            item(key = "add_music_row") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(onClick = {
                            menuState.showAddMusicSheet(
                                playlistId = viewModel.playlistId,
                                startInLibrary = songs.isEmpty(),
                            )
                        })
                        .padding(start = 36.dp, end = 24.dp, top = 9.dp, bottom = 9.dp)
                        .animateItem(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(39.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(BoneColor),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.add),
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.add_music),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.padding(horizontal = 11.dp),
                    )
                }
            }
        }

        if (!isSearching && songs.isNotEmpty()) {
            item(key = "end_of_line") {
                PlaylistEndOfLine(songCount = songs.size, totalSeconds = playlistLength)
            }
            if (featuredArtists.isNotEmpty()) {
                item(key = "featured_artists") {
                    FeaturedArtistsRow(
                        artists = featuredArtists,
                        onArtistClick = { navController.navigate("artist/${it.id}") },
                        modifier = Modifier.padding(top = 25.dp),
                    )
                }
            }
        }

        if (!isSearching) {
            item(key = "related_playlists") {
                val allPlaylists by remember(database) { database.playlists(PlaylistSortType.CREATE_DATE, true) }.collectAsState(initial = emptyList())
                val relatedPlaylists = remember(allPlaylists, playlist) {
                    allPlaylists.filter { it.id != playlist?.id }.shuffled().take(5)
                }

                if (relatedPlaylists.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 28.dp)
                    ) {
                        PlaylistSectionTitle(title = stringResource(R.string.playlist_related))
                        Spacer(Modifier.height(9.dp))
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 36.dp),
                            horizontalArrangement = Arrangement.spacedBy(15.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(relatedPlaylists, key = { it.id }) { related ->
                                // no clip on the whole card: its rounded corner cut into the song count
                                // under the cover. The press shows Home's highlight around it instead.
                                Column(
                                    modifier = Modifier
                                        .width(137.dp)
                                        .clickable(interactionSource = null, indication = HomeCardHighlight) {
                                            navController.navigate("local_playlist/${related.id}")
                                        }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(BoneColor)
                                    ) {
                                        val thumbUrl = related.playlist.thumbnailUrl ?: related.thumbnails.firstOrNull()
                                        if (thumbUrl != null) {
                                            AsyncImage(
                                                model = thumbUrl,
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Icon(
                                                painter = painterResource(R.drawable.music_note),
                                                contentDescription = null,
                                                tint = Color.White.copy(alpha = 0.6f),
                                                modifier = Modifier
                                                    .size(44.dp)
                                                    .align(Alignment.Center)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = related.playlist.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White.copy(alpha = 0.92f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = pluralStringResource(R.plurals.n_song, related.songCount, related.songCount),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.5f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item(key = "bottom_spacer") {
            Spacer(Modifier.height(50.dp))
        }
    }

    if (showSortDialog) {
        AlertDialog(
            onDismissRequest = { showSortDialog = false },
            title = { Text(stringResource(R.string.playlist_sort_order)) },
            text = {
                Column {
                    PlaylistSongSortType.entries.forEach { type ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (sortType == type) onSortDescendingChange(!sortDescending) else onSortTypeChange(type)
                                    showSortDialog = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = sortType == type,
                                onClick = {
                                    if (sortType == type) onSortDescendingChange(!sortDescending) else onSortTypeChange(type)
                                    showSortDialog = false
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(playlistSortLabel(type)) +
                                    if (sortType == type) (if (sortDescending) stringResource(
                                                        R.string.playlist_sort_desc,
                                                    ) else stringResource(R.string.playlist_sort_asc)) else "",
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSortDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

private fun playlistSortLabel(type: PlaylistSongSortType): Int = when (type) {
    PlaylistSongSortType.CUSTOM -> R.string.sort_by_custom
    PlaylistSongSortType.CREATE_DATE -> R.string.sort_by_create_date
    PlaylistSongSortType.NAME -> R.string.sort_by_name
    PlaylistSongSortType.ARTIST -> R.string.sort_by_artist
    PlaylistSongSortType.PLAY_TIME -> R.string.sort_by_play_time
}
