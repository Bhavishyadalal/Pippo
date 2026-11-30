# Pippo 0.1.7 · V6 regression record

The fixes start from beta `c73abbb0` and stable `3b3dfbbd`. The beta source commit is `1629947b027393fba96775f24073d002763a06c6`. The same changes apply to main, stable, beta, experimental and renamed. The renamed copy keeps its existing Kotlin namespace and compatibility packages.

| Item | Status |
| --- | --- |
| R-00 | Blocked. The Android SDK/NDK and a test device were unavailable. The opening Audio Lab regression still needs a built APK and touch testing. |
| R-01 | Patched. Both download quality screens observe the committed setting, display no selected tier until it loads, and submit writes to the app-scope queue so leaving the screen does not cancel the save. |
| R-02 | Partially patched. Direct handle drag remains, download handles expose TalkBack reorder actions, and provider order edits and refresh merges share synchronization. Long-list edge scroll and Android gesture arbitration remain unverified. |
| R-03 | Partially patched. Recoverable preference reads retry with capped backoff; ordered writes report expected storage failures. Existing synchronous cold callers still wait for their first read. |
| R-04 | Partially patched. The in-memory selection for a download is captured atomically at first resolution. Durable per-request selection across restarts and complete attempt ownership remain open. |
| R-05 | Partially patched. Batch completion checks cache coverage or a readable folder document. Unknown-length documents receive a one-byte probe during background validation; this does not establish file integrity. Library-wide availability, exact permission states and indeterminate progress remain open. |
| R-06 | Partially patched. New exports use unique staging files and recheck for collisions before publishing. Provider-level atomic collision guarantees, interrupted replacement recovery and repeat-remux equivalence need SAF fixtures. |
| R-07 | Patched. Opening a filtered playlist no longer rewrites stored positions. Appends use the actual maximum stored position. SQL fixture covered gaps, hidden rows, duplicate songs and an empty playlist. |
| R-08 | Patched. Online pagination uses one job and generation, bounded prefetch, continuation-cycle and empty-page guards, plus explicit load-more and retry. Whole-playlist actions request the remaining pages and stop if the list cannot be completed. Fake-provider and on-device scenarios remain open. |
| R-09 | Partially patched. Search pages share their first-page display policy, and online playlist visibility is derived from raw results. An already-open online search needs a fresh result set to apply later filter changes. |
| R-10 | Patched. Local artwork can decode without a pre-existing cache entry. Android URI permission and carousel tests remain open. |
| R-11 | Partially patched. Undersized preferred artwork can yield to a sharper alternative and same-URL providers can retry after transient failure. Device resolution and network fixtures remain open. |
| R-12 | Patched. Next-cover prefetch warms disk using Coil's BlackholeDecoder; foreground requests can join the in-flight fetch. Heap, PSS and frame measurements remain open. |
| R-13 | Partially patched. A bounded buffer wait allows next-cover prefetch once audio has five seconds ready. Provider selection timings remain as before. |
| R-14 | Patched for web control-plane calls. Manifest, lyrics, metadata, search and stream lookup use the cancellable host path with a 4 MiB body cap and 15-second call timeout. The legacy synchronous ABI and audio bytes are unaffected. HTTP fault fixtures remain open. |
| R-15 | Deferred. Existing lyrics timeout and ownership guards remain. Aggregate deadline and non-cooperative providers need fixtures. |
| R-16 | Partially patched. Removal waits for manager acknowledgement and checks for remaining folder records. Expected failures are surfaced. Per-item UI counts and partial cache-clear reporting remain open. |
| R-17 | Deferred. Storage-scan frequency, errors and contention need measurements and fixtures. |
| R-18 | Deferred. Queue durability, minified serialization and signed upgrade need fault injection and Android builds. |
| R-19 | Blocked. Physical Bluetooth, wired USB, DSP and call-focus measurements require Android hardware. |
| R-20 | Deferred. Credential backup isolation requires compatible migration and synthetic Android backup fixtures. |
| R-21 | Deferred. Pairing, transfer rollback and import interruption require fake peers, a disposable database and Android lifecycle tests. |
| R-22 | Open. Full Android build, signed upgrade and performance acceptance are outstanding. |

Six existing JVM tests passed with JUnitCore. The artwork loader and reorder component compiled against Coil and Compose in an isolated Kotlin harness. The SQLite playlist query fixture, XML resource checks, changed-source syntax parsing and Git whitespace checks passed. Full APK compilation, touch tests and performance profiling were unavailable. No workflows or releases were started.
