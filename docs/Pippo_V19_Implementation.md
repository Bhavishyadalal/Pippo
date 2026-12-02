# Pippo V19 — remaining-app integrity pass

Parent: 1502e5ad5de79611d0a6aaad8fccffbe41aa359c. Target: beta-0.1.8 only. Version and signing unchanged.

## Implemented (source changes, not runtime verified)
- Library: preserve read state on subpages, imported flow retry wrapper, restore query, title/artist grid matching, guarded stale selection, latest rail scrolling and namespaced list keys.
- Search: distinguish loading/failed/empty suggestions, retry from both search surfaces, cancel suggestion query on closing; refresh captured callback dependencies.
- Collections: runtime queue collection identity (not title) for local/online/cache/auto/top playlists, artist library songs, section detail and history. Filter album queue before playback and reject stale selection. Correct artist-items route query separator and encode parameters. Block overlapping local playlist reorders/sync; check remote HTTP status. Reset stale aggregate download state.
- Discovery: cancellable retry for browse and genre, separate error/empty states, deduplicate genre rows and preserve community shelf ordering.
- Offline: classify failed availability verification as inaccessible for the current generation, not indefinitely verifying.
- Audio Lab: normalize speed/pitch at load and update, finite volume-curve inputs, unique nonblank preset IDs.
- Profile/history/statistics: use effective playing state, refresh date grouping while subscribed, isolate stats and genre data by range, handle failures and empty genre shares.
- Integration: TV search request ownership, cancellation, retry and duplicate song rows; V18 Module player missing Compose import, generation-only progress collection, explicit owner key/null guard.

## Limitations and outstanding work
The 118-item V19 audit is a mixed list of source defects, risks and enhancements. This commit does not close it in full. Queue identity is live local-service state only; restore, cast, remote handoff and remaining title-based callers need separate ownership design. Local playlist move failure is surfaced, not transactionally reconciled across the server and local database; deletion ordering remains open. Library derived-shelf upstream errors, filtered playback semantics and adaptive design need further work. Search pagination/filter changes, provider policy and route coverage remain open. Download replacement/storage journals retained; no device fault injection. Audio persistence/DSP/device routing and all Bluetooth/USB/crossmix validation remain open. Shared sheet/gesture ownership, motion/accessibility, TV/Auto focus, design refinement, remaining V17/V18 targets remain open. No new settings added because these fixes need no additional toggles.
No build, tests, check scripts, workflows, APK, emulator or device validation authorized or performed. Source review and Git metadata only. Preserve all other refs and existing designs, upstream license/history, audio provider order and download ownership. Read AGENTS.md before further edits.
