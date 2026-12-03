# Pippo modules

[Project README](../README.md) · [Documentation](../docs/README.md) · [Module API](api/)

## Use a module

1. Open **Settings → Modules** to view available modules and their controls.
2. Enable the providers you want for playback. To add another provider, open **Add a module** and enter its supported link or import its module file.
3. Use the module test panel during first-run setup or from Modules settings to check results for a song.
4. In the player, tap the provider and quality label to open **Play from** and choose a source for that track.

| Source | Availability |
| --- | --- |
| YouTube Music | Built-in playback source |
| Monochrome, Apple Music and JioSaavn | Native provider modules that ship with Pippo |
| FLAC Pocket, FLAC Relay, NhacCuaTui and Lossless Extension | Bundled web module definitions |

Availability varies by song, server, selected quality and provider account requirements. Use **Settings → Downloads** for a separate download provider and quality. Download lookups skip web modules whose manifests declare `allowDownloads: false`.

## Build or publish a module

The [upstream module guide](https://realidkroo.github.io/Mochy-Music/wiki/#modules-types) documents the shared API and package formats, including [web sources](https://realidkroo.github.io/Mochy-Music/wiki/#modules-web), [lyrics](https://realidkroo.github.io/Mochy-Music/wiki/#modules-lyrics), [metadata](https://realidkroo.github.io/Mochy-Music/wiki/#modules-metadata) and [player styles](https://realidkroo.github.io/Mochy-Music/wiki/#modules-player). It also covers [GitHub release packaging](https://realidkroo.github.io/Mochy-Music/wiki/#modules-github). Test the package in Pippo before sharing it.

A web module can publish a manifest with its supported resources and settings. Use `allowDownloads: false` for streaming-only sources. After a server changes its manifest, users can run **Check server** from the module details to refresh the download permission.

## Maintained gateway architecture — December 2026

| Module | Architecture | Role |
| --- | --- | --- |
| FLAC Relay | TypeScript / Render | Multi-provider metadata and stream-link resolution, with Monochrome and Arcod registered by default. |
| FLAC Pocket | Rust / Render | PencariMovie catalogue and Telegram-based media delivery; optional external sources. Built-in media is transferred through the service. |
| Lossless Extension | TypeScript / Vercel | Multi-provider stream-link gateway, including FLAC Relay as a shared dependency. |

These gateways do not constitute three independent music catalogues. They depend on external services; audio origin, rights, quality and availability depend on the selected authorized source. Private upstream settings are not published here.

December 3 maintenance included session security, privacy and telemetry improvements in Relay; container liveness and settings safeguards in Pocket; and mandatory signing configuration, safer HTTP errors and liveness handling in Extension. The owner reported successful deployments for all three. Vercel's production deployment of Extension was independently verified. Full regression tests, live playback checks and some original audit findings remain outstanding. Existing module URLs and app integration contracts were preserved. Health checks establish process liveness, not upstream playback readiness. Use only authorized sources and keep private addon links and credentials private.
