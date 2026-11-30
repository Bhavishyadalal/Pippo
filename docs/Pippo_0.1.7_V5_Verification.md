# Pippo 0.1.7 · V5 fix record

| Branch | Starting point |
| --- | --- |
| `beta-0.1.7` | `c23b96c5c718586e54f74dfbb8aa21ee6c28177f` |
| `pippo-beta-experimental-0.1.7` | `e8659ee75f012b30722e547c61da2c5f0ec5b368` |

The beta source patch is `d501c5a5c9cd26f1f01d77832c6961958de6d2dd`. Both branches receive the same application source changes and retain their own version settings. The workflows are manual-only. Stable release acceptance remains open.

| Report item | Result |
| --- | --- |
| B-00 | Android baseline and post-patch Gradle builds blocked. OpenJDK runtime 21.0.13 was available. The Android SDK 37, NDK 27.0.12077973, and Android devices were unavailable. |
| B-01 | Patched. Phone foreground recovery retries opaque pairings at bounded intervals and TV heartbeat/manual sync checks for a recovered active phone. Recovery reads current persisted state under the pairing lock. Android Keystore fault injection remains open. |
| B-02 | Patched. TV manual sync is cancellable alongside periodic sync. Pair ownership guards library, baseline, file-list, avatar and completion writes. Local unlink clears state before the remote request completes. Fake and physical device race tests remain open. |
| B-03 | Patched. Phone capacity checks distinct persisted IDs including opaque records inside the pairing write, and delayed peer updates are scoped to the original key. TV profile selection checks commit success before opening. Concurrent writes and SharedPreferences failure recovery still need injection tests. |
| B-04 | Partially patched. Discord renewal compares both tokens inside the DataStore edit, and delayed profile writes compare the current access token. Keystore handle acquisition can retry after key or provider errors. Full provider/account migration, foreground recovery after the existing settings retry window, OAuth sign-in races and encrypted-store lifecycle tests remain open. |
| B-05 | Deferred. Android system backup policy needs a credential isolation migration and synthetic cloud/transfer tests that preserve ordinary settings. |
| B-06 | Patched. Queue dismissal exhaustion is logged and removing the app task offers a pending dismissal another bounded save opportunity. Process death before a successful write can still leave an earlier snapshot. Fault injection remains open. |
| B-07 | Unverified. Signed/minified queue serialization, structural identity cases, migration and downgrade require Android test builds and disposable data. |
| B-08 | Unverified. Repeated MediaMuxer output and SAF collision behavior need device fixtures. Existing digest verification is preserved. |
| B-09 | Unverified. SAF revoked grants, unknown lengths, worker startup and offline playback need provider fixtures. |
| B-10 | Three existing cache reader JVM tests passed. Android audio-format and byte/packet parity fixtures remain open. |
| B-11 | Unverified. Import process death and ownership-aware orphan recovery need reproducible cases. |
| B-12 | Unverified. Lyrics aggregate deadlines, provider cancellation and edit ordering need controlled provider fixtures. |
| B-13 | Unverified. Manual provider saturation and non-cooperative cancellation need controlled provider fixtures. |
| B-14 | Blocked on hardware. Bluetooth, DAC, system focus and VoIP routes were not exercised. |
| B-15 | Unverified. Installer URI ownership and notification cleanup need Android fixtures. |
| B-16 | Unverified. Legacy and modern transfer rollback need disposable databases and synthetic preferences on Android. |
| B-17 | Source-only beta update. Android compile, lint, signed upgrade, instrumentation and device matrix remain open. |

Kotlin 2.3.10 PSI parsed all nine changed Kotlin files, and `git diff --check` passed. JUnit 4.13.2 ran `com.mochyy.mochymusic.playback.CacheSpanReaderTest` with three passes, zero failures and zero skips. These JVM tests cover existing cache reading behavior. Pairing, account, queue and hardware changes still require targeted Android testing. No workflow was dispatched.
