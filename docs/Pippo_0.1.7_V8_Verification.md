# Pippo 0.1.7 V8 verification

V8 changes are applied on the five requested branches. The renamed branch uses its existing package layout. Release readiness remains open.

## Correctness changes

| Item | Source changes and remaining verification |
| --- | --- |
| V8-01 | Sync preserves remote order, distinct remote occurrence IDs, and stable local mapping IDs. Existing rows without remote IDs match by stored order. Explicitly pending local copies are retained. Four focused JVM tests exercise duplicate reorder/removal, replaced remote IDs, pending local duplicates, repeat sync and missing remote IDs. Real Room and import round trips remain open. |
| V8-02 | One sync per playlist fetches outside the write transaction and rejects application if its playlist link or ordered mappings changed. Remote-seen bookkeeping runs after commit. The shared durable mutation journal and interruption tests remain open. |
| V8-03 | A remote removal must receive a successful HTTP response before local deletion. Undo validates the re-add response and saves the newly assigned remote ID at the end of the playlist. A potentially committed append is sent only once. Ambiguous responses and process interruption still need durable reconciliation. |
| V8-04 | Discord consumes matching redirects once and checks attempt ownership before committing tokens or publishing the profile. Logout and a new login invalidate an in-flight exchange. Synthetic delayed exchanges and vault/restore integration tests remain open. |
| V8-05 | An unknown audio route prevents enabling offload on newly created players. A known route reconciles the decision. Real Bluetooth, USB, phone speaker, focus, and DSP tests remain open. |
| V8-06 | New requests persist quality, the pinned or Automatic provider choice, destination, and title. Legacy requests retain their previous first-resolution behavior. End-to-end ownership across stale remove/re-add callbacks and folder records remains open. |
| V8-07 | Credential-only Android backup migration remains open. Existing settings backup rules are intact pending a compatible split of credential and ordinary settings storage. |
| V8-08 | Downloads are copied to staging, flushed, and verified with SHA-256 before promotion. Startup cleanup defers retiring an old folder while the configured destination is unavailable. Persistent phase journaling and restart recovery remain open. |
| V8-09 | Phone and TV queue creation can carry the Hide Videos snapshot through later pages. Valid repeated entries retain their occurrence identity. Empty pages are traversed with a budget, and visited tokens stop cycles. Long runs of hidden pages and actual phone/TV queue integration remain open. |
| V8-10 | On a display filter change, obsolete pagination jobs lose their slots immediately. A job finishing late cannot clear another job's slot. Delayed coroutine and UI integration fixtures remain open. |
| V8-11 | An undersized cached preferred image can receive a bounded cache-bypassing refresh on an eligible network. The old candidate remains available and a lower-quality response cannot replace it. Real network, offline, metered, and memory benchmarks remain open. |
| V8-12 | The Media3 completion callback now checks offline readability before setting the database flag. A shared reactive availability state for the library, playback, export, and repair remains open. |

## Test evidence and release gates

- `git diff --check` and Kotlin parser checks cover changed sources. A parser check does not perform Kotlin type checking or Android code generation.
- A focused Kotlin 2.3.10 and JUnit harness ran 12 tests successfully in `PlaylistOccurrenceMergeTest`, `SettingsWriteQueueTest`, `ArtworkResolutionTest`, and `CacheSpanReaderTest`. The occurrence merge uses the source entity class with fixture annotations. This does not exercise generated Room code.
- A focused Kotlin compile of `ArtworkLoader`, `ArtworkResolution`, `ImageRetry`, `SharedLookups`, and `YouTubeUtils` exited zero against Coil 3.3.0 Android APIs and Android API stubs.
- `./gradlew tasks --all --stacktrace` exited 1 before Gradle initialized because the Gradle 9.3.1 download connection was refused. The workspace lacks the Android SDK and NDK. Full Kotlin, Room/KSP, resources, native compilation, release tests, R8 assembly, and signed upgrade verification remain open.
- V8 matrix T01–T03 have focused merge test coverage. T04 has source-level stored-order and gap coverage. T08–T09, T11–T14, T16–T17, T22–T23, T25–T26, T28–T31, and T33 have source changes with integration gaps listed above. The remaining T05–T48 scenarios, including fault injection, backup/restore, physical routing, accessibility, and profiling, still need evidence. The inherited V6/V7 hardware and release gates remain open.
