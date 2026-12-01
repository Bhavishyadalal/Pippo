# Pippo 0.1.7 V7 verification

Baseline beta was `b3a9388c` and baseline stable was `b1a452ee`. The same changes were prepared for main, stable, beta, experimental, and the renamed namespace.

| Item | Status |
| --- | --- |
| V7-01 | Patched. The playlist's Flow.first call imports the coroutine extension. Full Gradle Kotlin, Room/KSP, resources and release assembly remain blocked. |
| V7-02 | Patched and JVM-tested. Individual failed writes and failure callbacks leave the consumer available. The writer rejects submissions after shutdown. Restarting the app creates a new writer. |
| V7-03 | Patched and JVM-tested. At most 64 commands are pending. Only consecutive float writes for the same setting coalesce. Overflow reports a failed save. No credential string, intervening setting, or explicit secret-removal path is coalesced. Slow-storage burst fixture verified result and ordering. Real commit latency remains unmeasured. |
| V7-04 | Patched. Artwork compares decoded dimensions and can fetch a sharper fallback even with an undersized cached preview. It recovers from a failed speculative fetch. Focused Coil compilation passed. Instrumented image dimensions, request counts and transitions are open. |
| V7-05 | Patched. Retry cancels both page and completion jobs, and completion checks ownership after reading settings. Phone and TV playback use a matched song/token snapshot with prior page tokens. Search-result queues stay scoped to those results. Whole-list work is bounded per action and incomplete work reports retry. Large-provider fixtures and Android navigation tests remain open. |
| R-00–R-03 | Prior Audio Lab controls, separate provider orders and committed quality state retained. Settings writer repaired as above. Actual on-phone gestures, TalkBack, durable provider-order writes, and startup read/error UI remain open. |
| R-04–R-05 | Prior attempt-selection snapshot, stream identity check and offline readability validation retained. Durable per-request policy and availability across all library surfaces remain open. |
| R-06 | Partially patched. New exports serialize by destination in this process and verify the provider's final name. SAF fixtures, remux parity and replacement crash recovery remain open. |
| R-07–R-09 | Playlist Undo targets inserted mapping IDs. A SQLite fixture verified that duplicate songs and other playlists are preserved. Search invalidates its result set when display filters change. Room-generated code, sync/reorder races and large lists need Android tests. |
| R-10–R-13 | Prior local art support, disk-only prefetch and buffered playback threshold retained. V7 fallback changes described above. Provider priority timing, real memory use and slow-network playback remain unmeasured. |
| R-14–R-15 | Previous web cancellation and response caps retained. HTTP faults, non-cooperative providers, and aggregate lyrics deadlines need controlled fixtures. |
| R-16–R-17 | Previous storage removal acknowledgement retained. Per-item completion, cache clearing under playback and storage scan contention remain open. |
| R-18–R-19 | Queue fault injection and signed minified upgrade remain open. Physical audio cannot be verified in this environment. |
| R-20–R-21 | Credential isolation and OS backup migration require Android backup fixtures and policy review. Pairing, import and transfer rollback need disposable device or integration fixtures. |
| R-22 | Blocked. A full Android build, signed upgrade, and performance evidence are outstanding. |

## Evidence

- Kotlin 2.3.10 compiled the settings queue and its test class with JUnit 4.13.2 and kotlinx.coroutines. JUnitCore ran **8 passing tests** across SettingsWriteQueueTest, ArtworkResolutionTest and CacheSpanReaderTest. Two of the tests directly cover the V7 settings writer.
- Focused Kotlin compilation of the artwork loader, shared lookups and DocumentTree used the Coil 3.3.0 libraries and Android API classes. Changed Kotlin parsed without syntax errors. The SQLite occurrence-undo fixture and Git diff checks passed.
- OpenJDK 21 was available. ANDROID_HOME was unset and sdkmanager, adb and the Android SDK 37 / NDK 27.0.12077973 were unavailable. Gradle Android compile, lint, instrumented tests, minified release assembly and signed installation were not run. There is no APK or device performance result for these commits.
- No signing, app versions or workflow definitions were changed. No workflow was dispatched and no APK was published.
