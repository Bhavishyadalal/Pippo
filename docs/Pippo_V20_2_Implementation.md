# V20.2 follow-up — diagnostics, visible-list playback, and operation ownership

Parent: a56e8ecd59997c13e9f23403536a1a9cf02b8ebd. Authorized target: beta-0.1.8 only. Version, application identity and signing unchanged.

## Source changes
- Sample observed platform output type for a resumed diagnostics page; distinguish configured/expected routes, observed route, estimated routes, casting, exclusive output, offload policy, USB mixer configuration, and validated/metered network. No device names, addresses or handles added. This is diagnostic reporting, not certification of hardware output.
- Make log append atomic; omit track IDs, provider exception messages and raw playability reasons from copyable playback logs.
- Preserve visible, filtered song order in selected Library/Playlist/Section screens. Guard invalid or disappeared selections. Reject invalid ListQueue start indices and check the latest queue intent before applying delayed results.
- Add fallback preview for a disabled module, retire obsolete studio animations, stabilize the live-position frame collector, and route style transport through central controls.
- Add queue accessibility custom actions, localized reorder labels, 48dp handle; group section rows once. Guard disabled or disappeared swipe actions.
- Atomic Home speed-dial toggle within Room; add an acknowledged transaction API and migrate playlist creation. Report failed pin mutations.
- Acknowledge cache deletion outcomes; serialize cache deletion operations and ensure storage busy state clears. Does not prevent every concurrent playback-cache write.
- Guard double taps and exceptions in video selection and playlist sheets; release owned locks on completion/cancellation, and keep sheet state updates on main. Existing sheet handles already covered these callers; generic caller migration remains open.

## Limits
Only source and Git publication reviewed. No build, tests, scripts, workflow, APK or device validation. The full audit remains incomplete. Device-dependent items, full playback snapshot architecture, import recovery, provider transaction/ownership, cache-versus-active-playback coordination, generic sheet callers, comprehensive accessibility/adaptive/motion coverage remain. Do not close them merely to reach a target count.

## Changed Kotlin files
- ui/screens/artist/ArtistItemsScreen.kt
- ui/screens/SectionDetailScreen.kt
- ui/screens/library/LibraryHomeScreen.kt
- ui/screens/playlist/TopPlaylistScreen.kt
- ui/screens/playlist/CachePlaylistScreen.kt
- ui/screens/library/LibraryEntityListScreen.kt
- ui/screens/library/LibrarySongsScreen.kt
- ui/screens/library/LibraryImportedScreen.kt
- ui/player/studio/PlayerSelector.kt
- ui/player/studio/PlayerStudioState.kt
- ui/player/styles/StyleKit.kt
- ui/component/SwipeActions.kt
- playback/audio/PlatformOutputMonitor.kt
- playback/MusicService.kt
- utils/PlaybackLogManager.kt
- utils/YTPlayerUtils.kt
- ui/player/QueueScreen.kt
- ui/screens/settings/PlaybackDiagnosticsScreen.kt
- db/MusicDatabase.kt
- db/daos/SpeedDialDao.kt
- viewmodels/HomeViewModel.kt
- viewmodels/LibraryHomeViewModel.kt
- playback/CachedSongs.kt
- viewmodels/StorageViewModel.kt
- ui/menu/songedit/VideoPickerSheet.kt
- ui/component/CreatePlaylistDialog.kt
- ui/component/EditPlaylistSheet.kt
- ui/screens/playlist/AddMusicSheet.kt
- Resource: app/src/main/res/values/pippo_v20_followup.xml (English defaults; locale fallback).
