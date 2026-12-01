# V20 follow-up: source implementation record

Parent: 1764971b6fb250181b4309fbda52ef263e580cbd. Target: beta-0.1.8 only. App version unchanged.

## Changes
- Persist and restore validated shuffle permutations; maintain filtered queue indices and manual markers; guard history reordering and restore preferences.
- Add per-connection queue occurrence tokens and target ownership checks for upgraded peers. Legacy index-only protocol remains compatible, but cannot provide the same stale-action guarantee.
- Improve replacement journal durability, incremental download availability, network observer registration recovery, import completion ownership, and transient lyrics provider failures.
- Bound empty search pagination; commit continuation history with successful result state. Group local album tags using artist/year as well as title.
- Serialize/coalesce Audio Lab IO writes, acknowledge commit failures, and constrain processor parameters. Protect concurrent song/cover/video edits and staged picture cleanup.
- Protect preference initialization publication, guard account mutations with tickets, await WebView cookie cleanup, and await requested synced-content cleanup.
- Detach share export render state, use unique temporary names and MediaStore pending publication with cleanup, and narrow preview work to active playback. Guard sheet exit interaction/focus.

## Limits
Source changes only: no compilation, tests, workflows, runtime or hardware validation. Do not interpret this record as closure of all 140 V20 audit items. Remaining work includes real device audio behavior, complete sync worker ownership, process-death recovery, legacy remote peers, full reactive lyrics snapshot isolation, database operation acknowledgements, and other outstanding V20 register entries. No broad catch-and-ignore database change was adopted. Keep existing designs, provider priorities, storage ownership, application ID, signing, version, and other branches intact.

## Kotlin files
- playback/queues/Queue.kt
- playback/queues/ListQueue.kt
- playback/MusicService.kt
- playback/PlayerConnection.kt
- viewmodels/LibraryShelf.kt
- playback/DownloadReplacementJournal.kt
- ui/component/PopupSheet.kt
- utils/NetworkConnectivityObserver.kt
- playback/DownloadUtil.kt
- importer/MusicImportService.kt
- lyrics/LyricsHelper.kt
- ui/screens/search/OnlineSearchResult.kt
- viewmodels/OnlineSearchViewModel.kt
- eq/AudioLabStore.kt
- songedit/SongCoverFiles.kt
- songedit/SongEditSaver.kt
- utils/DataStore.kt
- App.kt
- viewmodels/AccountSettingsViewModel.kt
- viewmodels/ImportSyncViewModel.kt
- utils/SyncUtils.kt
- ui/screens/settings/importsync/YouTubeLoginScreen.kt
- ui/player/share/LyricsShareSession.kt
- ui/player/share/song/SongShareSession.kt
- ui/player/share/song/SongShareSendPage.kt
- ui/player/share/song/export/ShareTargets.kt
- ui/player/share/song/export/SongShareExport.kt
- ui/player/share/song/SongShare.kt
- link/remote/RemoteState.kt
- link/remote/RemoteControl.kt
- ui/screens/devices/RemoteControlSheet.kt
- ui/screens/devices/RemoteSettings.kt
- link/LinkControlRoutes.kt
