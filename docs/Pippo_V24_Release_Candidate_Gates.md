# Pippo 0.1.8 — V24 release-candidate gates

Source candidate parent: 4b15e0b53351655c5f5a0b4846b620624eebd8d3. Do not infer approval to publish a release from a source edit. Beta/stable may advance; main/renamed remain frozen until validation and owner approval.

## Evidence before promotion

Last observed successful Android Release APK run: [46822531523](https://github.com/Bhavishyadalal/Pippo/actions/runs/46822531523), at 6dde0c62cc707d4ab1e286b2c73fd68585ed52ad, before V21–V24. This is not current-candidate build evidence.

| Gate | Acceptance | Status |
| --- | --- | --- |
| Compilation | Exact candidate builds; no Kotlin/Room/KSP/R8/resource errors | Pending |
| Packaging | stable versionName 0.1.8; beta 0.1.8-beta; application ID com.bhavishyadalal.pippo; code 84; intended ABI and release signing match installed app | Pending |
| Library integrity | Existing user DB upgrades; duplicate occurrences and remote setVideoIds retained; playlist, like, history, import, restore and rollback paths work | Pending |
| Playback/audio | Play/pause, seek, next, shuffle, queues, Cast, BT/USB routing, interruptions, Crossmix, offload, bit-perfect and physical output checks | Pending |
| UI | All 13 approved styles, Home/Monument signatures, settings, lyrics, navigation, reduced motion, tablet/landscape, RTL and large fonts | Pending |
| Performance | Compare actual cold/warm startup, long lists, image loading, background work and memory against prior known build | Pending |
| Recovery | Interrupted download migration, active cache clearing, offline and provider errors, account changes, cancelled/partial playlist mirror, interrupted imports | Pending |
| Promotion | Verify tested commit; approve main; port namespace-compatible changes to renamed; verify all refs | Pending |

Workflows remain manual. When explicitly authorized, use existing Android Release APK workflow on selected branch with ARM64 and release signing (not preview) for real upgrade tests, and universal where required. Run existing tests and device checks on authorized environment; never publish keys or secrets. Review actual APK metadata and signing certificate locally. Keep historical refs, version code, namespace, license and resource compatibility. No build or release has been initiated by V24.1.

A failed or missing gate blocks claims of release readiness. Fix source defects before promotion, record exact tested commits and actual outcomes, and don't treat a historical audit count as a verified closure. No tag, GitHub Release or public APK until owner authorizes.
