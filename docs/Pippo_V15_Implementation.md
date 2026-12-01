# Pippo V15 — State integrity and reliability

## Scope
Focused repair of the stable-0.1.7 source audit. Each branch retains its own prior tree, namespace, signing, flavor configuration and history.

## Changes
- Audio Lab: generation-owned AutoEq index, restore and fitting requests, cancellation-aware HTTP and error cleanup, invalidation on clear/disable, measurement identity checks. The pending tuning is shown in UI immediately without saving new tuning with old filters; only a completed fit updates the active correction.
- AutoEq repository: cancellation reaches the OkHttp call, disk cache writes are atomic per file, cache reads and downloads are parsed/validated before use; preserve existing cache filenames, serialize measurement retrieval, keep a valid cached index when offline.
- Audio Lab settings: remove explicit 400 ms preference debounce; persist only the changed setting via SharedPreferences.apply. Save preset + selected preset together; migrate data and completion marker together with checked commit. Abrupt process death can still interrupt asynchronous normal preference writes.
- Library: explicit pending/loaded/failure states and retry, including initial shelf derived counts; preserve previous payloads on read failure. Do not treat loading as empty. Existing public list flows remain available.
- Imported search: query only listed imported sources, deduplicate song membership, scope artists/albums/playlists, exclude OTHER (which remains in All). Preserve service cards including sources with albums only.
- Library search: complete lazy results (remove silent category caps), title and artist matching, background filtering, latest-request identity, saved query, keyboard search clears focus. Existing local/cached playback handling preserved.
- Cache: preserve prior cache snapshot on transient read failure, report removal failures, preserve permanent downloads.
- UI: constrain tab layout height/padding, use one-column category cards on narrow or large-font layouts; allow labels to wrap and reserve cover space at large font sizes. AutoEq tuning controls reflect the pending slider value without changing DSP before the fit finishes.
- New default English string resources are used for AutoEq errors and Library loading errors/search; existing translations untouched.

## Boundaries
No changes to playback engine, audio DSP algorithms, module/provider ordering or quality, navigation graph, version/channel, signing, licenses, identities, Monument, workflow definitions or existing tests. The scoped shared header geometry remains unchanged: large-font header clipping, RTL, TV focus and compact-screen rendering require device evidence, and are not claimed fixed. Existing non-English translation coverage and other pre-existing hardcoded control labels require follow-up. Atomicity applies per AutoEq cache file (not both as a single transaction). No claim of complete app-wide bug elimination.

## Verification
Source inspection and branch-specific file scope review only; no tests, compilation, APK builds, GitHub Actions, emulator or device verification. Follow AGENTS.md and owner instructions before running any verification workload. Continue from the actual branch head.
