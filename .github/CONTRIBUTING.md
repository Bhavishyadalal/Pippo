# Contributing to Pippo

[Project README](../README.md) · [Build guide](../docs/OPTIMIZED-APK.md) · [Open an issue](https://github.com/Bhavishyadalal/Pippo/issues/new/choose)

## Set up your workspace

Use Android Studio, JDK 21 and the SDK tools listed in the [build guide](../docs/OPTIMIZED-APK.md). Pippo uses Kotlin and Jetpack Compose. The Android app lives in `app/`, with service integrations in `providers/` and plugin interfaces and native modules in `modules/`.

## Prepare a change

1. Branch from the code you're fixing and keep the change focused.
2. Match the surrounding style. Preserve Android API 24 compatibility and guard newer Android APIs.
3. Review the affected behavior. For player changes, include the device and audio output used. For visual changes, attach screenshots or a short recording.
4. Open a pull request with the expected behavior, the change and the verification you performed.

The manual **Build PR** workflow assembles the universal FOSS debug APK, runs lint and runs the app unit tests. Use the matching local Gradle tasks when testing your change. [Build guide](../docs/OPTIMIZED-APK.md#local-development)

## Report a problem

Include the app version, Android version, device and the steps to reproduce the problem. For playback or downloads, add the provider, quality and audio output when relevant. Logs and screenshots help. Remove account data and secrets before sharing them.

## Third-party services and licensing

Pippo is an independent app. Service names belong to their owners. Playback and metadata availability depend on each enabled service. Follow the terms of those services and applicable copyright law.

Keep credentials out of commits. Keep analytics and trackers out of the app, and respect the access controls of connected services. Review all submitted changes and describe how you verified them. Preserve existing copyright and license notices, and identify the source and license of any imported code or assets. Pippo contributions are distributed under the [GNU GPL v3 license](../LICENSE). [Credits and notices](../NOTICE.md)
