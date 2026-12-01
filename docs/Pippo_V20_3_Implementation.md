# V20 final source pass (V20.3)
Parent: 4a355037cee68485ca3b585d3b7c8bb9569db540. Authorized branch beta-0.1.8 only. Application ID com.bhavishyadalal.pippo; namespace com.mochyy.mochymusic; version 0.1.8-beta / 84. No build, signing or workflow changes.

## Implemented
- Publish queue title through service StateFlow and update connection snapshot on title-only changes; reject stale undo after queue/occurrence/deck changes; guard delayed blend and initial queue failure against a superseded intent.
- Cancel pending manual provider switches on offline/disconnected/network-handle change; preserve current position on failed same-occurrence provider rollback. Existing resolver concurrency cap and provider order retained.
- Scope share-preview resumption to the original player, playback generation, and explicit pause generation; do not resume if casting or playback already resumed.
- Capture edited video choice in lookup cache key and reject obsolete in-flight results.
- Move Library grid filter and indexed list filtering/section computation to Default dispatcher, resetting derived rows for a new query/list until its computation publishes.
- Show explicit TV reorder failure feedback.
- Serialize queued and direct SyncUtils pull operations, playlist synchronization, bulk membership and explicit AccountSettings logout/cleanup through a shared operation mutex. Tag queued operations with sync/account generations, invalidate queued operations on cancel/cleanup, and propagate cancellation from broad Exception catches. Atomic sync status updates. Account revision getter is internal; no credential storage format changed.

## Important limits
This is a source-only compatibility and reliability pass, not a successful build. No Gradle, tests, check scripts, APK, workflows or devices used. Complete closure of 140 audit entries was not achieved. Remaining architecture includes full authoritative playback snapshots, duplicate playlist occurrence handling and durable local/remote reconciliation, all account-change/import paths (not every login/logout caller shares the new sync gate), active cache writes and interrupted restore, all provider and network transitions, cold startup, broad accessibility/adaptive/reduced-motion/contrast and actual device validation. Sync queue locking may increase latency; check cancellation, lock ordering and long-running operations during compilation/runtime review. Library filtering can temporarily show a loading state on query change. No new features or broad design replacements. Read AGENTS.md and use the consolidated coding-AI handover before continuing. Do not treat this as release approval or authorize builds/workflows on behalf of the owner.

## Changed Kotlin files
- playback/MusicService.kt
- playback/PlayerConnection.kt
- ui/player/share/song/SongShare.kt
- ui/player/YouTubeVideoLookup.kt
- ui/screens/library/LibraryEntityListScreen.kt
- ui/screens/library/LibraryGridScreen.kt
- ui/tv/TvPlayerHost.kt
- utils/SyncUtils.kt
- App.kt
- viewmodels/AccountSettingsViewModel.kt
