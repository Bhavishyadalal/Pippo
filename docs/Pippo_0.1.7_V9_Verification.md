# Pippo 0.1.7 V9 verification

The input checkout was clean at beta `6111217e`. The corresponding input heads were main `6e528893`, stable `3cd2833d`, experimental `929fe40e`, and renamed `576d047a`. V9 uses the existing app versions and identities. No Room schema or public module API changed. The renamed branch keeps its existing package layout. This document accompanies the V9 source commit.

## V9 closure

| Item | Status | Evidence and remaining gate |
| --- | --- | --- |
| V9-01 | PARTIAL / OPEN | Manual, on-open and background sync use `SyncUtils.executeSyncPlaylist` with typed results. `PlaylistMutationGate` coordinates edits, undo and deletion in the local screen and synced appends. Edits on the same playlist can wait for a running snapshot, while manual sync can report a busy playlist. The production DAO and import/relink/TV mutation ownership still need integration coverage. |
| V9-02 | IMPLEMENTED — VALIDATION OPEN | The online page model keeps occurrence keys through continuation and filter changes. Phone checkboxes, Select All, menus, playback and TV rows use those keys. Rows without server IDs get a snapshot-scoped key. The player only exposes a remote occurrence ID or track ID, so repeated no-ID rows suppress ambiguous current-track highlighting. Compose and TV focus remain untested. |
| V9-03 | IMPLEMENTED — VALIDATION OPEN | Unknown route disables offload for existing players. The observable route generation ensures re-evaluation when the same route returns. User preference, DSP constraints and route eligibility are separate from applied policy. A focused test covers route and DSP decisions. Physical continuity, crossmix, negotiated format and call behavior remain unverified. |
| V9-04 | PARTIAL / OPEN | Android legacy, cloud and transfer backup exclude mixed runtime settings and phone pairing. A sanitized ordinary-settings mirror allows ordinary settings to restore while keeping runtime updates atomic. Legacy ZIP export reads the mirror. Runtime credentials stay on the same install, and PKCE state and verifier are now sealed. The mirror is a second durable write and can trail the runtime settings if interrupted, so startup refreshes it. Module and TV profile credential isolation, old Android restore behavior, and instrumentation remain open. |
| V9-05 | PARTIAL / OPEN | UUIDs are persisted in new download requests. V8 and title-only payloads remain readable. Stale callback guards protect newer request state and offline checks validate physical cache span lengths. The downloaded library rechecks completed files on foreground entry and download state changes on an IO dispatcher. Folder bytes/cache producers are still shared per song. Full attempt ownership, a reactive availability model across all screens and removal/re-add fault injection remain open. |
| V9-06 | PARTIAL / OPEN | New pending additions use exact mapping IDs with no history limit, persisted before sending the remote append. Legacy song markers remain readable. Removals and Undo share mutation admission, and Undo uses the provider's returned occurrence ID. No standalone process-resumable remote operation ledger exists. Ambiguous append reconciliation, durable remove/Undo and exact legacy migration remain open. |
| V9-07 | PARTIAL / OPEN | Download migration now writes its owned paths to an atomic journal before renames and can return a displaced destination at startup without deleting copies. Recovery retains displaced files when ownership or reachability is uncertain. Lyrics search now caps its aggregate sequential provider budget and rejects late results. Noncooperative providers, SAF recovery, runtime storage faults and inherited items below remain open. |
| V9-08 | BLOCKED | The wrapper download failed. Installing Gradle and JDK 21 locally and using the environment proxy reached Android project configuration. Installing the exact NDK locally bypassed the automatic installation failure, and Gradle task discovery completed. Build and test work stopped at the owner’s request. Physical test devices and upgrade signing are unavailable. Full Kotlin, Room/KSP, resources, native ABIs, R8, APK and physical verification remain open. |

## Tests and tooling

- `git diff --check`, changed Kotlin parser checks, and XML parser checks passed. The parsers do not type-check the full application.
- The focused Kotlin 2.3.10 and JUnit harness passed 23 tests. It compiled the actual occurrence merge, mutation gate, route policy and attempt/availability policy with JUnit and coroutines. The playlist entity relied on Room annotation fixtures. It also ran existing settings writer, artwork resolution, playback recovery and cache span tests. The download-move journal also passed a focused Kotlin compile against Android API classes with a storage-locator fixture.
- New regression tests cover busy versus independent playlists and cancellation, 310 pending duplicate additions, unknown/Bluetooth/USB route policy with DSP and transitions, old versus new attempt ownership, and physical cache coverage.
- `./gradlew tasks --all --stacktrace` exited 1 during Gradle 9.3.1 download with `java.net.ConnectException: Connection refused`. The direct run initially failed to fetch Java from Foojay. The same toolchain was downloaded separately, and a proxy-configured Gradle run with Android SDK 37.0 and build-tools 36.0.0 initially reached Android configuration before an NDK license error. After installing NDK 27.0.12077973 locally, `tasks --all` passed. This only verifies project configuration and task discovery. The owner subsequently asked to stop local verification, so no full compile or test suite was started. The source does not have an exact-revision APK or signed upgrade result from this session. GitHub Actions was not manually dispatched.
- No comparable physical performance measurement was possible. UI frames, decode dimensions on device, audio latency, storage performance, and background use remain open.

## Inherited obligations

| IDs | Evidence and open verification |
| --- | --- |
| R-00–R-02 | Existing Audio Lab controls retained. Full build, touch, edge scroll, accessibility and restart tests open. |
| R-03, V7-02, V7-03 | Existing bounded settings writer tests passed. Real DataStore fault, overflow, restore and latency tests open. |
| R-04, R-05, V8-06, V8-12 | V9-05 policy helpers tested. Attempt-owned folder bytes and unified reactive availability open. |
| R-06, R-16, V8-08 | V9-07 journal and rollback paths added. SAF, interruption and repeated startup fault tests open. |
| R-07, V8-01–V8-03 | V9-01 and V9-06. Occurrence merge and admission pass focused tests. Real Room, remote acknowledgement and crash tests open. |
| R-08, R-09, V7-05, V8-09, V8-10 | V9-02 occurrence identity; existing search job ownership and later-page video filtering retained. UI, long hidden-page runs and delayed responses open. |
| R-10–R-13, V7-04, V8-11 | Existing artwork policy and prefetch retained, resolution tests passed. Network, URI permissions, cache refresh, memory and playback priority tests open. |
| R-14, R-15, R-17 | Existing web request bounds retained. The lyrics search has a 45-second aggregate budget. Web/lyrics fault injection, noncooperative providers and contention/performance remain open. |
| R-18 | Queue persistence code retained. Checkpoint fault injection and upgrade open. |
| R-19, V8-05 | V9-03 helper tests passed, physical tests open. |
| R-20, V8-04, V8-07 | V9-04 backup source changes, existing Discord exchange ownership retained. Synthetic OAuth, Keystore and backup/device transfer open. |
| R-21 | V9-01 and V9-07 progress. Durable remote edits, pairing, import and restore faults open. |
| R-22, V7-01 | V9-08. Exact build, signed upgrade and device performance blocked. |

## Scenario ledger

| Scenarios | Evidence and remaining scope |
| --- | --- |
| N01–N03, T01–T07 | Shared source entry points, occurrence merge and gate tests. Room, delayed full sync and interrupted metadata integration open. |
| N04–N05, T25–T29 | Occurrence-based UI and continuation source changes. Compose/TV, long pagination and noncooperative search fixtures open. |
| N06–N07, T14–T15 | JVM route policy passed. Multiple active players, real output and call tests open. |
| N08–N09, T11–T13, T20–T21, T44 | Scoped backup source exclusions and existing OAuth ownership. Restore fixtures, module/TV migration, vault outage and delayed exchange tests open. |
| N10–N12, T16–T19, T33–T34 | JVM attempt and coverage policy tests passed. Media3 restart, SAF revocation, folder transaction, codec and UI/availability tests open. |
| N13–N15, T08–T10 | 310 exact pending mappings and occurrence behavior tested. Provider acknowledgement, remove failure/ambiguity, Undo and restart integration open. |
| N16, T22–T24, T41 | Download move journal and rollback source. Phase interruption, export collision and cache clear/playback tests open. |
| T30–T32 | Existing resolution fixtures passed. Coil runtime, internet faults, metered behavior and prefetch timing open. |
| T35–T38 | Existing writer tests passed. Audio Lab touch, commits, restore and fault integration open. |
| T39–T40 | Web and lyrics fault fixtures open. |
| T42–T43, T45 | Queue and transfer interruption, old archive, minification and signed upgrade open. |
| T46–T48 | Build, actual hardware smoke and same-device performance comparison blocked. |
