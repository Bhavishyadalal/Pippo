// LibraryHomeScreen.kt
//
// The Library tab's landing page: collapsing title + search, then All / Local / Cached / Imported.
// All has the import banner, Pinned, the four category cards, Recently added and Liked; the others
// are in LibraryLocalTab.kt, LibraryCachedTab.kt and LibraryImportedTab.kt. While songs download or
// files come in from the phone, a progress card sits at the top of All and Local.

package com.bhavishyadalal.pippo.ui.screens.library

import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import com.bhavishyadalal.pippo.viewmodels.LibraryRead
import com.bhavishyadalal.pippo.viewmodels.groupShelfAlbums
import com.mochyy.mochymusic.db.entities.Artist
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation.NavController
import com.bhavishyadalal.pippo.ui.theme.LocalPureBlack
import com.bhavishyadalal.pippo.ui.menu.rememberResyncAll
import com.bhavishyadalal.pippo.LocalPlayerAwareWindowInsets
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.LocalPlayerConnection
import com.bhavishyadalal.pippo.constants.HideLibraryImportBannerKey
import com.bhavishyadalal.pippo.constants.ProfilePicUriKey
import com.mochyy.mochymusic.db.entities.Song
import com.bhavishyadalal.pippo.extensions.toMediaItem
import com.bhavishyadalal.pippo.models.TransferBatch
import com.bhavishyadalal.pippo.playback.queues.ListQueue
import com.bhavishyadalal.pippo.ui.component.GlassState
import com.bhavishyadalal.pippo.ui.component.LikedCover
import com.bhavishyadalal.pippo.ui.component.LocalMenuState
import com.bhavishyadalal.pippo.ui.component.navigateToTab
import com.bhavishyadalal.pippo.ui.menu.SongMenu
import com.bhavishyadalal.pippo.ui.screens.search.SearchAvatar
import com.bhavishyadalal.pippo.ui.screens.search.SearchHorizontalPadding
import com.bhavishyadalal.pippo.ui.screens.search.rememberCollapseProgress
import com.bhavishyadalal.pippo.ui.screens.settings.importsync.ImportProgressRoute
import com.bhavishyadalal.pippo.utils.rememberPreference
import com.bhavishyadalal.pippo.viewmodels.LibraryHomeViewModel
import com.bhavishyadalal.pippo.viewmodels.LibraryImportViewModel
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem

@Composable
fun LibraryHomeScreen(
    navController: NavController,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = LocalPureBlack.current,
) {
    val viewModel: LibraryHomeViewModel = hiltViewModel()
    val importViewModel: LibraryImportViewModel = hiltViewModel()
    val playerConnection = LocalPlayerConnection.current
    val menuState = LocalMenuState.current

    val pinnedItemsRead by viewModel.pinnedItemsRead.collectAsStateWithLifecycle()
    val pinnedItems = pinnedItemsRead.value.orEmpty()
    val songsRead by viewModel.songsRead.collectAsStateWithLifecycle()
    val songs = songsRead.value.orEmpty()
    val artistsRead by viewModel.artistsRead.collectAsStateWithLifecycle()
    val artists = artistsRead.value.orEmpty()
    val albumsRead by viewModel.albumsRead.collectAsStateWithLifecycle()
    val albums = albumsRead.value.orEmpty()
    val playlistsRead by viewModel.playlistsRead.collectAsStateWithLifecycle()
    val playlists = playlistsRead.value.orEmpty()
    val likedSongsRead by viewModel.likedSongsRead.collectAsStateWithLifecycle()
    val likedSongs = likedSongsRead.value.orEmpty()
    val importProgress by viewModel.importProgress.collectAsState()
    val downloads by importViewModel.downloads.collectAsState()
    val localImports by importViewModel.localImports.collectAsState()

    var tab by rememberSaveable { mutableStateOf(LibraryTab.All) }
    // only the open tab's shelf is collected; null while it is first read
    val shelfRead = tab.shelf?.let { collectShelfTabRead(viewModel, it) }
    val shelfData = shelfRead?.data
    val localActions = rememberLocalImportActions(importViewModel)

    // read inside the Cached tab's rows only, so playback changes don't recompose this screen
    val nowPlaying = playerConnection?.mediaMetadata?.collectAsState()
    val isPlaying = playerConnection?.isEffectivelyPlaying?.collectAsState()

    val profilePicStr by rememberPreference(ProfilePicUriKey, defaultValue = "")
    val (hideImportBanner, onHideImportBannerChange) = rememberPreference(HideLibraryImportBannerKey, defaultValue = false)

    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val importedSourcesRead = if (tab == LibraryTab.Imported) viewModel.importedSourcesRead.collectAsStateWithLifecycle().value else null
    val playlistSourcesRead = if (tab == LibraryTab.Imported) viewModel.playlistSourcesRead.collectAsStateWithLifecycle().value else null
    val importedAlbumsRead = if (tab == LibraryTab.Imported) viewModel.importedAlbumsRead.collectAsStateWithLifecycle().value else null
    val importedSearchRead = if (tab == LibraryTab.Imported && query.text.isNotBlank()) viewModel.importedSearchSongsRead.collectAsStateWithLifecycle().value else null
    val importedSongs = importedSearchRead?.value.orEmpty()
    val playlistSources = playlistSourcesRead?.value.orEmpty()
    val requiredReads: List<LibraryRead<*>> = when (tab) {
        LibraryTab.All -> listOf(pinnedItemsRead, songsRead, artistsRead, albumsRead, playlistsRead, likedSongsRead)
        LibraryTab.Imported -> if (query.text.isNotBlank()) {
            listOfNotNull(importedSearchRead, playlistSourcesRead, playlistsRead)
        } else listOfNotNull(importedSourcesRead, playlistSourcesRead, importedAlbumsRead, playlistsRead)
        else -> emptyList()
    }
    val readFailed = requiredReads.any { it.failed } || shelfRead?.failed == true
    val reading = requiredReads.any { it.value == null } || (tab.shelf != null && shelfData == null)
    // Use an identity token so previous query results cannot be shown under a new query.
    val searchRequest = remember(query.text, songs, artists, albums, playlists, tab, shelfData, importedSongs, playlistSources, reading, readFailed) { Any() }
    val searchResponse by produceState<Pair<Any, List<YTItem>>?>(null, searchRequest) {
        if (query.text.isBlank() || reading) return@produceState
        val q = query.text.trim()
        val activeTab = tab
        delay(100)
        val found = withContext(Dispatchers.Default) {
            when {
                activeTab.shelf != null -> shelfData?.let { searchShelf(q, it.songs, it.artists, it.albums, it.playlists) }.orEmpty()
                activeTab == LibraryTab.Imported -> {
                    val importedArtists = importedSongs.flatMap { it.artists }
                        .filter { it.isYouTubeArtist || it.isLocal }
                        .groupBy { it.id }
                        .map { (_, entries) -> Artist(artist = entries.first(), songCount = entries.size) }
                    searchShelf(q, importedSongs, importedArtists, groupShelfAlbums(importedSongs),
                        playlists.filter { playlistSources[it.id]?.isListed == true })
                }
                else -> searchLibrary(q, songs, artists, albums, playlists)
            }
        }
        value = searchRequest to found
    }
    val results = searchResponse?.takeIf { it.first === searchRequest }?.second
    val services = if (tab == LibraryTab.Imported && query.text.isBlank() && !reading) {
        val importedSources = importedSourcesRead?.value.orEmpty()
        val importedAlbums = importedAlbumsRead?.value.orEmpty()
        remember(importedSources, playlists, playlistSources, importedAlbums) {
            importedServices(importedSources, playlists, playlistSources, importedAlbums)
        }
    } else emptyList()

    val listState = rememberLazyListState()
    val glassState = remember { GlassState() }
    val collapse = rememberCollapseProgress(listState)
    val bottomInset = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()

    val openImportSheet = { menuState.showLibraryImportSheet() }
    val openImportProgress = { navController.navigate(ImportProgressRoute) }
    val resyncAll = rememberResyncAll(navController)
    val openTransfer = { kind: TransferKind -> menuState.showTransferSheet(kind, importViewModel) }

    Box(modifier = modifier.fillMaxSize()) {
        LibraryScaffold(
            title = stringResource(R.string.filter_library),
            subtitle = null,
            searchPlaceholder = when (tab) {
                LibraryTab.Local -> stringResource(R.string.library_local_search)
                LibraryTab.Cached -> stringResource(R.string.library_cached_search)
                LibraryTab.Imported -> stringResource(R.string.pippo_library_imported_search)
                else -> stringResource(R.string.library_all_search)
            },
            query = query,
            onQueryChange = { query = it },
            listState = listState,
            glassState = glassState,
            collapseProvider = { collapse.value },
            pureBlack = pureBlack,
            trailing = {
                SearchAvatar(
                    imageUrl = profilePicStr.ifBlank { null },
                    onClick = { navController.navigateToTab("settings") },
                )
            },
            bottomInset = bottomInset,
        ) {
            item(key = "tabs") {
                LibraryTabChips(
                    selected = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.padding(horizontal = SearchHorizontalPadding),
                )
                Spacer(modifier = Modifier.height(16.dp))
            }

            if (reading) {
                if (tab == LibraryTab.All || tab == LibraryTab.Local) {
                    libraryProgressCards(downloads, localImports, openTransfer)
                }
                item(key = "library_loading") {
                    if (readFailed) LibraryEmptyState(text = stringResource(R.string.pippo_library_read_failed))
                    else LibraryLoadingState()
                }
                return@LibraryScaffold
            }

            if (readFailed) item(key = "library_stale_warning") { LibraryEmptyState(text = stringResource(R.string.pippo_library_read_failed)) }
            if (query.text.isNotBlank()) {
                if (results == null) {
                    item(key = "search_loading") { LibraryLoadingState() }
                    return@LibraryScaffold
                }
                librarySearchResults(
                    results = results,
                    query = query.text,
                    onOpen = { item ->
                        if (shelfData != null) {
                            openShelfResult(item, shelfData, navController, playerConnection)
                        } else {
                            openLibraryItem(item, navController, playerConnection, if (tab == LibraryTab.Imported) importedSongs else songs)
                        }
                    },
                )
                return@LibraryScaffold
            }

            when (tab) {
                LibraryTab.All -> {
                    libraryProgressCards(downloads, localImports, openTransfer)
                    libraryAllTab(
                        pinnedItems = pinnedItems,
                        songs = songs,
                        artists = artists.size,
                        artistCovers = artists.take(4).map { it.artist.thumbnailUrl },
                        albums = albums.size,
                        albumCovers = albums.take(4).map { it.album.thumbnailUrl },
                        playlists = playlists.size,
                        playlistCovers = playlists.take(2).flatMap { it.thumbnails },
                        likedSongs = likedSongs,
                        importBanner = if (!hideImportBanner || importProgress.isRunning) {
                            {
                                LibraryImportBanner(
                                    progress = importProgress,
                                    onOpenSheet = openImportSheet,
                                    onOpenProgress = openImportProgress,
                                    onDismiss = { onHideImportBannerChange(true) },
                                    modifier = Modifier.padding(horizontal = SearchHorizontalPadding),
                                )
                            }
                        } else {
                            null
                        },
                        onAddMusic = openImportSheet,
                        onOpen = { item -> openLibraryItem(item, navController, playerConnection, songs) },
                        onUnpin = viewModel::unpin,
                        navController = navController,
                    )
                }

                LibraryTab.Local -> {
                    val local = shelfData ?: return@LibraryScaffold
                    libraryProgressCards(downloads, localImports, openTransfer)
                    libraryLocalTab(
                        data = local,
                        hasStorageAccess = localActions.hasStorageAccess,
                        onImport = localActions::importFromPhone,
                        onScan = localActions::scanPhone,
                        onManage = {
                            menuState.showManageLocalSheet(
                                viewModel = importViewModel,
                                onRescan = localActions::rescan,
                                onAddFolder = localActions::pickFolder,
                                onRemoveFromList = { menuState.showRemoveLocalSheet(local.files, importViewModel) },
                            )
                        },
                        navController = navController,
                    )
                }

                LibraryTab.Cached -> {
                    val cached = shelfData ?: return@LibraryScaffold
                    libraryCachedTab(
                        data = cached,
                        nowPlayingId = { nowPlaying?.value?.id },
                        isPlaying = { isPlaying?.value == true },
                        onPlay = { song -> playShelf(cached, cached.songs.indexOf(song), playerConnection) },
                        onMenu = { song ->
                            menuState.show {
                                SongMenu(originalSong = song, navController = navController, onDismiss = menuState::dismiss)
                            }
                        },
                        onManage = {
                            menuState.showManageCachedSheet(
                                cachedSongs = cached.songs,
                                onClearCache = viewModel::clearCache,
                                onRemove = viewModel::removeFromCache,
                            )
                        },
                        navController = navController,
                    )
                }

                LibraryTab.Imported -> libraryImportedTab(
                    importProgress = importProgress,
                    services = services,
                    onOpenImportSheet = openImportSheet,
                    onOpenImportProgress = openImportProgress,
                    onOpenSongs = { navController.navigate("library/imported/${it.key}") },
                    onOpenPlaylists = { navController.navigate("library/imported/${it.key}/playlists") },
                    onOpenAlbums = { navController.navigate("library/imported/${it.key}/albums") },
                    onManage = {
                        menuState.showManageImportsSheet(
                            sources = services.filterNot { it.isEmpty }.map { it.source },
                            viewModel = importViewModel,
                            onResyncAll = resyncAll,
                        )
                    },
                )
            }
        }
    }
}

/** The download and local import cards; each only shows while its job runs. */
private fun LazyListScope.libraryProgressCards(
    downloads: TransferBatch,
    localImports: TransferBatch,
    onOpen: (TransferKind) -> Unit,
) {
    item(key = "progress_cards") {
        Column(modifier = Modifier.padding(horizontal = SearchHorizontalPadding)) {
            LibraryProgressCard(stringResource(TransferKind.Downloads.title), downloads, onClick = { onOpen(TransferKind.Downloads) })
            LibraryProgressCard(stringResource(TransferKind.LocalImport.title), localImports, onClick = { onOpen(TransferKind.LocalImport) })
        }
    }
}

private fun LazyListScope.libraryAllTab(
    pinnedItems: List<YTItem>,
    songs: List<Song>,
    artists: Int,
    artistCovers: List<String?>,
    albums: Int,
    albumCovers: List<String?>,
    playlists: Int,
    playlistCovers: List<String?>,
    likedSongs: List<Song>,
    importBanner: (@Composable () -> Unit)?,
    onAddMusic: () -> Unit,
    onOpen: (YTItem) -> Unit,
    onUnpin: (String) -> Unit,
    navController: NavController,
) {
    // Even in a library with nothing in it - that is when it matters most. Opens the import sheet,
    // and is the import's progress bar while one runs.
    if (importBanner != null) {
        item(key = "import_banner") {
            importBanner()
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    // A completely empty library gets one honest message instead of four zero-count cards.
    if (songs.isEmpty() && albums == 0 && artists == 0 && playlists == 0 && pinnedItems.isEmpty() && likedSongs.isEmpty()) {
        item(key = "empty") {
            LibraryEmptyState(
                title = stringResource(R.string.pippo_library_empty_title),
                text = stringResource(R.string.pippo_library_empty_detail),
                actionLabel = stringResource(R.string.lib_picker_add_music),
                onAction = onAddMusic,
            )
        }
        return
    }

    // Pinned disappears entirely when nothing is pinned rather than showing an empty 3x3 of
    // placeholders, which on a fresh install would be the first thing on the screen.
    if (pinnedItems.isNotEmpty()) {
        item(key = "pinned_header") {
            LibrarySectionTitle(stringResource(R.string.library_pinned))
            Spacer(modifier = Modifier.height(12.dp))
            LibraryRule()
            Spacer(modifier = Modifier.height(16.dp))
        }
        item(key = "pinned_grid") {
            // Chunked rows rather than a nested lazy grid: a scrolling grid inside a scrolling
            // column has no bounded height, and nine items never needs its own scroller.
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = SearchHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                pinnedItems.take(9).chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        row.forEach { item ->
                            LibraryPinnedTile(
                                thumbnailUrl = item.thumbnail,
                                sharedElementKey = com.bhavishyadalal.pippo.ui.component.coverTransitionKey(item),
                                onClick = { onOpen(item) },
                                onLongClick = { onUnpin(item.id) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // Keeps the last row's tiles the same size as a full row's.
                        repeat(3 - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            LibraryRule()
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    item(key = "categories") {
        LibraryCardGrid(
            listOf(
                LibraryCardEntry(stringResource(R.string.songs), songs.size, songs.take(4).map { it.song.thumbnailUrl }, {
                    navController.navigate("library/songs")
                }),
                LibraryCardEntry(stringResource(R.string.playlists), playlists, playlistCovers, { navController.navigate("library/playlists") }),
                LibraryCardEntry(stringResource(R.string.albums), albums, albumCovers, { navController.navigate("library/albums") }),
                LibraryCardEntry(stringResource(R.string.artists), artists, artistCovers, { navController.navigate("library/artists") }, roundCovers = true),
            ),
        )
        Spacer(modifier = Modifier.height(10.dp))
    }

    if (songs.isNotEmpty()) {
        item(key = "recently_added") {
            LibraryWideCard(
                title = stringResource(R.string.library_recently_added),
                count = songs.size,
                covers = songs.take(4).map { it.song.thumbnailUrl },
                onClick = { navController.navigate("library/added") },
                modifier = Modifier.padding(horizontal = SearchHorizontalPadding),
            )
            Spacer(modifier = Modifier.height(10.dp))
        }
    }

    if (likedSongs.isNotEmpty()) {
        item(key = "liked_songs") {
            LibraryWideCard(
                title = stringResource(R.string.liked),
                count = likedSongs.size,
                covers = likedSongs.take(4).map { it.song.thumbnailUrl },
                onClick = { navController.navigate("auto_playlist/liked") },
                sharedElementKey = "playlist-liked",
                art = { LikedCover(it) },
                modifier = Modifier.padding(horizontal = SearchHorizontalPadding),
            )
        }
    }
}

/**
 * A song found on the Local or Cached tab plays among that tab's songs, from what is on this phone,
 * rather than as a radio that needs a connection.
 */
private fun openShelfResult(
    item: YTItem,
    shelf: ShelfTabData,
    navController: NavController,
    playerConnection: com.bhavishyadalal.pippo.playback.PlayerConnection?,
) {
    val index = if (item is SongItem) shelf.songs.indexOfFirst { it.id == item.id } else -1
    if (index < 0) {
        openLibraryItem(item, navController, playerConnection, shelf.songs)
        return
    }
    playShelf(shelf, index, playerConnection)
}

/** The shelf's songs as one queue, in the order the tab shows them, starting at [startIndex]. */
private fun playShelf(
    shelf: ShelfTabData,
    startIndex: Int,
    playerConnection: com.bhavishyadalal.pippo.playback.PlayerConnection?,
) {
    if (startIndex !in shelf.songs.indices) return
    playerConnection?.playQueue(
        ListQueue(
            title = shelf.kind.label,
            collectionId = "library_shelf:${shelf.kind.key}",
            items = shelf.songs.map { it.toMediaItem() },
            startIndex = startIndex,
        ),
    )
}
