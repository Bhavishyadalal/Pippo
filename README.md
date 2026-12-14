<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="Pippo Purple Neon Liquid Glass icon" width="88">
  <h1>Pippo — Open-Source Android Music Player</h1>
  <p>Music for your space. An open-source Android music player for local files and the sources you choose, maintained by Bhavishya Dalal.</p>
  <p>
    <a href="https://pippo-listening.vercel.app">Official website</a> ·
    <a href="https://github.com/Bhavishyadalal/Pippo/releases">APK releases</a> ·
    <a href="docs/OPTIMIZED-APK.md">Build an APK</a> ·
    <a href="modules/README.md">Modules</a> ·
    <a href="docs/README.md">Documentation</a>
  </p>
</div>

<p align="center">
  <img src="docs/home-artwork/pippo-late-night-record-shop.png" alt="Pippo's late-night record shop illustration" width="760">
</p>

Pippo is a customizable music and audio player for Android phones, tablets and Android TV. It brings together local music playback, offline listening, lossless audio where supported by the selected source, synced lyrics where available, and personalized player designs. Explore the source code and download published APKs from the [official Pippo GitHub repository](https://github.com/Bhavishyadalal/Pippo).

## Listen your way

| | What you can do |
| --- | --- |
| **Play and discover** | Play local songs, search online, manage your queue and follow synced lyrics where available. Choose an artwork-led player layout, switch output devices and use your home-screen widgets. |
| **Choose a source** | Enable the providers you want under **Settings → Modules**. Tap the provider and quality label in the player to open **Play from** for the current song. |
| **Save music offline** | Set your download provider and quality under **Settings → Downloads**. With a folder selected, new downloads go straight into that folder and play offline from the same file. |
| **Make it yours** | Pick a launcher icon, profile image, font or player style. True AMOLED and artwork background controls let you tune how much color the player uses. |
| **Tune playback** | Use Audio Lab for EQ and transitions. Playback also supports compatible Bluetooth, wired and USB audio devices. |

## Get Pippo

- **Android 7.0 and up** on phones and tablets. Pippo also has an Android TV interface.
- **Stable APK:** [Pippo v2.0.0](https://github.com/Bhavishyadalal/Pippo/releases/tag/v2.0.0) · [Download ARM64 GMS](https://github.com/Bhavishyadalal/Pippo/releases/download/v2.0.0/Pippo-arm64-gms-release.apk) (41.02 MB; published December 14, 2026).
- **Official download information:** [Website download page](https://pippo-listening.vercel.app/download.html) synchronizes release metadata and the SHA-256 checksum from GitHub.
- **Latest source: 2.0.0** on [main](https://github.com/Bhavishyadalal/Pippo/tree/main), [stable-2.0.0](https://github.com/Bhavishyadalal/Pippo/tree/stable-2.0.0) and [beta-2.0.0](https://github.com/Bhavishyadalal/Pippo/tree/beta-2.0.0). The published stable APK is v2.0.0. [Download the complete source ZIP](https://github.com/Bhavishyadalal/Pippo/archive/refs/heads/main.zip).
- **Build from source** with JDK 21 and Android Studio, or use the repository's manual GitHub Actions workflows. [Build and signing guide](docs/OPTIMIZED-APK.md)

### Installation and Play Protect

Android may request a Google Play Protect scan when installing an unfamiliar APK from outside Google Play. The maintainer previously reported that an earlier release passed a Play Protect scan; this does not verify v0.1.9. This is not a guarantee of safety or a Google Play endorsement. Keep Play Protect enabled, review its results, obtain the APK from the official release, and do not bypass harmful-app warnings. Back up important data before upgrading; the application ID and signing certificate must match for an in-place update.

## December 14, 2026 — v2.0.0 release checkpoint

- Android source: focused safeguards for premature track transitions and interrupted playback, including transition timing, incoming-player readiness and recovery. See the [hotfix commit](https://github.com/Bhavishyadalal/Pippo/commit/ea3e89cbba8176e18e9016509c7aad23c8bf3d52). Existing saved transition preferences remain supported; choose Off for non-overlapping playback.
- Release: v2.0.0 stable ARM64 GMS APK (build 85) published December 14, 2026. GitHub reports 41,024,707 bytes and SHA-256 `718fefcfd9f92dbcc9c44184d0c7894cdc7f355d68210994757621ba8e64ceee`.
- Website: V4.1 is deployed on Vercel with updated release information and live checksum handling.
- Modules: the three maintained gateways received separate security, configuration and reliability improvements. Deployments were reported successful by the owner; the Vercel module deployment was independently confirmed. See the [module guide](modules/README.md) for architecture and verification limits.

## What changed in 2.0.0

- Smarter updater with SHA-256 replacement detection, duplicate-notification prevention and architecture-aware update selection.
- More reliable playback request ownership, cancellation, helper timeouts and session cleanup.
- Improved library synchronization and account-switch recovery.
- More efficient CSV imports, including multiline and quoted values.
- Stronger authentication validation, session isolation and diagnostic privacy.
- More dependable onboarding, profile image handling and resource cleanup.

[Official v2.0.0 release notes](https://github.com/Bhavishyadalal/Pippo/releases/tag/v2.0.0). Source promotion does not imply a new APK build or independent hardware playback verification.

## What changed in 0.1.9

- Home badge framing, startup branding, Home loading and recommendation carousel maintenance.
- Restored GitHub release discovery, launch-time checks, About app update indicator, update panels and access to Credits; APK integrity, package identity, version and signing checks before installation.
- Priority-first streaming resolution: concurrent module lookups with ordered selection, bounded timeouts, priority-aware read-ahead and shorter per-provider failure exclusions.

- Improved update-file cleanup, installer handoff protection, account-aware Home refreshes, and stale request cancellation.

[Official release notes](https://github.com/Bhavishyadalal/Pippo/releases/tag/v0.1.9) · [Stable source checkpoint](https://github.com/Bhavishyadalal/Pippo/commit/17e894e5741fcd5521c997cf0d7baa44df6c789a). The owner built and published the APK; release metadata was verified from GitHub. Hardware playback, updater installation and binary contents were not independently validated during this documentation update. Use only authorized music sources.

## What changed in 0.1.8

- Native Home Autograph Atelier with ten compact rotating signatures, and nine animated first-name marks in Monument Credits.
- Refinements across Home, library, settings, player layouts, storage, import and synchronization.
- Branch-aware version metadata for release and beta builds.

See the [V20 audit implementation record](docs/Pippo_V20_Implementation.md) and [V20.8 Credits changes](docs/Pippo_V20_8_Monument_Signature_Implementation.md). Source changes do not imply that every audit item is closed or that runtime behavior has been independently verified. Published APK assets and source snapshots are distinct.

## Earlier 0.1.7 changes

- Large player covers prefer 1200 px and can fall back to 768 px on supported hosts. Artwork prefetch waits for five seconds of buffered audio and covers just the next song.
- Playback cancels unused web-module requests and can start a ready fallback sooner when a higher-quality stream is unlikely.
- Queue restoration uses a single snapshot. Dismissed queues retry failed saves, and playback checkpoints apply only to their matching snapshot.
- Phone and TV pairing recover from temporary credential storage failures, and delayed sync responses are checked against the current pairing.
- Downloads verify their target folder, and WebM export reads cache spans one at a time.

[Download the latest Pippo 0.1.9 source ZIP](source%20code/Pippo-0.1.9-Source.zip) · [Archive details and checksum](source%20code/README.md).

[Download the offline About App preview](https://raw.githubusercontent.com/Bhavishyadalal/Pippo/refs/heads/stable-0.1.7/docs/previews/Pippo-About-App.html).

## Project

Pippo is maintained by [Bhavishya Dalal (Bhavishyadalal)](https://github.com/Bhavishyadalal). Reports and ideas are welcome. [Open an issue](https://github.com/Bhavishyadalal/Pippo/issues/new/choose) · [Contributing guide](.github/CONTRIBUTING.md) · [Roadmap](Roadmap.md)

Pippo is distributed under the [GNU GPL v3 license](LICENSE). See [NOTICE.md](NOTICE.md) for upstream and third-party credits.
