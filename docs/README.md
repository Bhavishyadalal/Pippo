# Pippo documentation

[Project README](../README.md) · [Build guide](OPTIMIZED-APK.md) · [Module guide](../modules/README.md) · [Source archives](../source%20code/README.md)

## Latest Android source — Pippo 0.1.9

[Main source](https://github.com/Bhavishyadalal/Pippo/tree/main) · [Stable source](https://github.com/Bhavishyadalal/Pippo/commit/17e894e5741fcd5521c997cf0d7baa44df6c789a) · [Beta source](https://github.com/Bhavishyadalal/Pippo/commit/0bc55854909d66e746ec300a7c997272e85727dc)

The 0.1.9 source includes Home maintenance, the restored in-app updater and strict streaming provider priority. The owner has published the stable v0.1.9 APK. The custom source ZIP remains a historical v0.1.8 archive; use the stable source branch or GitHub's generated tag archive for v0.1.9.

## Current published release — Pippo 0.1.9

| Topic | Reference |
| --- | --- |
| Published APK and checksum | [Official download page](https://pippo-listening.vercel.app/download.html) · [GitHub release](https://github.com/Bhavishyadalal/Pippo/releases/tag/v0.1.9) |
| Latest Android maintenance | [Stable source checkpoint](https://github.com/Bhavishyadalal/Pippo/commit/17e894e5741fcd5521c997cf0d7baa44df6c789a) |
| App changes | [v0.1.9 release notes](https://github.com/Bhavishyadalal/Pippo/releases/tag/v0.1.9) |
| Module maintenance and architecture | [Module guide](../modules/README.md) |
| Website | [Live website](https://pippo-listening.vercel.app) · [Website source branch](https://github.com/Bhavishyadalal/Pippo/tree/website-v3) |
| Build, signing and archives | [APK guide](OPTIMIZED-APK.md) · [Source archive index](../source%20code/README.md) |

The owner published the v0.1.9 ARM64 GMS APK on December 4, 2026 (40,979,239 bytes; GitHub-reported SHA-256 `7876bb08e7e17f28d881cd93aa986de2e2dc02b6cc368c493279e0a1f5269487`). Source commits, release assets, archive snapshots and deployment records are separate evidence. No fresh app build, tests or hardware validation were performed during the documentation update.

## Historical reference — Pippo 0.1.4

The [preserved historical commit](https://github.com/Bhavishyadalal/Pippo/commit/a2098e0b8fad32fc083c2c60520bf640eccedc9f) contains the 0.1.4 code. Its Android build metadata uses version name `0.1.4` and version code `77`. Published APKs are listed separately. [GitHub Releases](https://github.com/Bhavishyadalal/Pippo/releases)

| Topic | Reference |
| --- | --- |
| Offline playback, search and downloads | [Playback and reliability notes](../PLAYBACK_FIXES.md) |
| Shared lookups, fallback and read-ahead | [Stream engine](notes/stream-engine-beta-0.1.4.md) |
| Network, audio output and restore edge cases | [Stability audit](notes/stability-audit-beta-0.1.4.md) |
| Android build variants and signing | [APK build guide](OPTIMIZED-APK.md) |

The latest 0.1.4 source changes have been reviewed in the repository. An APK build, unit tests, lint and playback on Android hardware remain unverified for that source revision.

## Design and artwork

| Topic | Reference |
| --- | --- |
| Shared colors, type and controls | [Design system](PIPPO-DESIGN-SYSTEM.md) |
| App identity and production assets | [Branding integration](PIPPO-INTEGRATION.md) |
| Artwork development | [Icon concepts](icon-concepts/README.md) · [Mascot concepts](mascot-concepts/README.md) · [Home concepts](home-artwork/cozy-concepts/README.md) |

## Development archive

Earlier notes record the behavior and validation available when each change landed.

- [Preview 0.1.2](PREVIEW-BETA-V0.1.2.md) and its [customization cleanup](CUSTOMIZATION-CLEANUP.md)
- [Home icon and scrolling](HOME-ICON-SMOOTHNESS.md) and [automatic display refresh](AUTOMATIC-REFRESH-RATE.md)
- [Early playback, networking and audio route fixes](PLAYBACK-RELIABILITY.md)
