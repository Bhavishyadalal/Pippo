<div align="center">
  <img src="app/src/main/res/drawable-nodpi/pippo_master_black_ribbon_p.webp" alt="Pippo Ribbon P icon" width="88">
  <h1>Pippo</h1>
  <p>Music for your space. An Android player for local files and the sources you choose.</p>
  <p>
    <a href="https://github.com/Bhavishyadalal/Pippo/releases">APK releases</a> ·
    <a href="docs/OPTIMIZED-APK.md">Build an APK</a> ·
    <a href="modules/README.md">Modules</a> ·
    <a href="docs/README.md">Documentation</a>
  </p>
</div>

<p align="center">
  <img src="docs/home-artwork/pippo-late-night-record-shop.png" alt="Pippo's late-night record shop illustration" width="760">
</p>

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
- **Published APKs** are listed in GitHub Releases. The latest published tag at the time of this update is [Pippo 0.1.2](https://github.com/Bhavishyadalal/Pippo/releases/tag/v0.1.2).
- **0.1.4 source** is on [`stable-0.1.4`](https://github.com/Bhavishyadalal/Pippo/tree/stable-0.1.4). Builds from this source currently display `0.1.4-beta` in the app. The branch name identifies the source snapshot.
- **Build from source** with JDK 21 and Android Studio, or use the repository's manual GitHub Actions workflows. [Build and signing guide](docs/OPTIMIZED-APK.md)

## What changed in 0.1.4

- Direct-to-folder downloads avoid a second saved audio file. Older downloads stay in their original locations. Lossless availability depends on the provider and song.
- Search follows the selected category, offers a retry after failure and stops at repeated page tokens.
- Offline Mode can recover from a pending network retry using playable local audio. Queue pagination keeps its place when Offline Mode interrupts a request.
- Playback shares eligible in-flight lookups, prioritizes foreground audio and warms upcoming tracks within its read-ahead budget.

See the [0.1.4 source notes](docs/README.md#pippo-014) for the engineering details and verification status, or browse the [source archive index](source%20code/README.md).

## Project

Pippo is maintained by [Bhavishyadalal](https://github.com/Bhavishyadalal). Reports and ideas are welcome. [Open an issue](https://github.com/Bhavishyadalal/Pippo/issues/new/choose) · [Contributing guide](.github/CONTRIBUTING.md) · [Roadmap](Roadmap.md)

Pippo is distributed under the [GNU GPL v3 license](LICENSE). See [NOTICE.md](NOTICE.md) for upstream and third-party credits.
