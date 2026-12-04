# Pippo documentation

[Project README](../README.md) · [Build guide](OPTIMIZED-APK.md) · [Module guide](../modules/README.md) · [Source archives](../source%20code/README.md)

## Current release — Pippo 0.1.9

| Topic | Reference |
| --- | --- |
| Published APK and checksum | [Official download page](https://pippo-listening.vercel.app/download.html) · [GitHub release](https://github.com/Bhavishyadalal/Pippo/releases/tag/v0.1.9) |
| Latest Android maintenance | [Stable source checkpoint](https://github.com/Bhavishyadalal/Pippo/commit/b80c42deb863c083bcfa8b3500a46a2f95b54c93) |
| App changes | [v0.1.9 release notes](https://github.com/Bhavishyadalal/Pippo/releases/tag/v0.1.9) |
| Module maintenance and architecture | [Module guide](../modules/README.md) |
| Website | [Live website](https://pippo-listening.vercel.app) · [Website source branch](https://github.com/Bhavishyadalal/Pippo/tree/website-v3) |
| Build, signing and archives | [APK guide](OPTIMIZED-APK.md) · [Source archive index](../source%20code/README.md) |

The v0.1.9 ARM64 GMS APK was replaced December 4, 2026 at 18:47 UTC. GitHub reports 41,001,475 bytes and SHA-256 `be709a7f02c4d6da2c40d9786bd9c10bd63f4a56f45ff5b134bb4cc7a9441baf`. The version is unchanged; install the replacement manually. The custom v0.1.8 source ZIP remains historical. Source commits, release assets, archive snapshots and deployment records are separate evidence. No fresh app build, tests or hardware validation were performed during the documentation update.

## Historical reference — Pippo 0.1.4

The [stable source branch](https://github.com/Bhavishyadalal/Pippo/tree/stable-0.1.4) contains the 0.1.4 code. Its Android build metadata uses version name `0.1.4` and version code `77`. Published APKs are listed separately. [GitHub Releases](https://github.com/Bhavishyadalal/Pippo/releases)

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
