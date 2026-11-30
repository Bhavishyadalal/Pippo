# Build an optimized Pippo APK

[Project README](../README.md) · [Documentation](README.md) · [Actions](https://github.com/Bhavishyadalal/Pippo/actions)

## Build on GitHub

1. Open [Android Release APK](https://github.com/Bhavishyadalal/Pippo/actions/workflows/android.yml).
2. Choose **Run workflow** and select **stable-0.1.4** to build that source snapshot.
3. Choose your architecture and signing mode, then run the workflow.
4. Open the finished run and download the optimized APK artifact. Extract the ZIP to install the APK.

**Optimized Release APK** uses the same builder when available in the workflow list. These workflows run on demand and deliver artifacts through Actions. The published APKs are listed in [Releases](https://github.com/Bhavishyadalal/Pippo/releases).

| Setting | When to use it |
| --- | --- |
| **ARM64** | Smaller build for ARM64 phones and tablets |
| **Universal** | Broader ABI coverage, including x86 devices |
| **Auto signing** | Uses private signing with a full secret set and preview signing when no signing secrets are configured |
| **Preview signing** | Uses a temporary key for this run |
| **Release signing** | Requires the private release key configuration |

Both signing modes here build the optimized, non-debuggable release APK with application ID `com.bhavishyadalal.pippo`. Android requires the same signing key for in-place updates. Preview keys change between runs. Debug builds use a separate application ID.

## Local development

Use JDK 21 and install the Android 37.0 SDK platform, Build Tools 36.0.0, NDK 27.0.12077973 and CMake 3.22.1. The optimized workflow uses this toolchain. [Shared build action](../.github/actions/build-optimized-apk/action.yml)

Build a universal FOSS debug APK:

```bash
./gradlew assembleUniversalFossDebug -PpippoBuildAbi=universal
```

Run the matching lint and unit-test tasks:

```bash
./gradlew :app:lintUniversalFossDebug :app:testUniversalFossDebugUnitTest -PpippoBuildAbi=universal
```

## Private release signing (recommended for ongoing use)

Add repository secrets at [Pippo → Settings → Secrets and variables → Actions](https://github.com/Bhavishyadalal/Pippo/settings/secrets/actions):

| Secret name | Value |
| --- | --- |
| `KEYSTORE_BASE64` | The entire Base64-encoded contents of your private keystore file. |
| `STORE_PASSWORD` | The password you chose for that keystore. The existing `KEYSTORE_PASSWORD` name is also accepted; `STORE_PASSWORD` takes precedence. |
| `KEY_ALIAS` | The alias inside the keystore. The example below uses `pippo`. |
| `KEY_PASSWORD` | The private-key password you chose; it can be the same as the store password. |

These values are specific to your key; they are not GitHub tokens or a shared password someone can give you. The workflow works without them in preview mode. Existing optional Last.fm, Libre.fm and Discord secrets remain supported but are not required just to build the APK.

### Generate your key once

On a computer with Java installed (or an Android terminal with Java), run:

```bash
keytool -genkeypair -v -keystore pippo-release.jks -storetype JKS \
  -alias pippo -keyalg RSA -keysize 3072 -validity 10000
```

Follow the interactive prompts. Record the store password. When asked for the key password, pressing Enter uses the same password. Keep a secure backup of the keystore and its passwords.

On Linux/macOS/Android terminals, encode the file:

```bash
base64 < pippo-release.jks | tr -d '\r\n' > pippo-keystore-base64.txt
```

On Windows PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("pippo-release.jks")) | Set-Content -NoNewline "pippo-keystore-base64.txt"
```

Create each repository secret separately using **New repository secret**. Paste the contents of `pippo-keystore-base64.txt` into `KEYSTORE_BASE64`, the alias `pippo` into `KEY_ALIAS`, and your chosen passwords into the two password secrets. Keep the keystore, its encoded file and passwords out of commits, issues and chat. GitHub does not let you read a stored secret back later.

After all four are present, **auto** uses private release signing. Select **release** to require it explicitly.

## Optimization and diagnosis

The shared action builds a single selected release variant, caches Gradle dependencies/task outputs and native compilation, and avoids the separate Kotlin daemon to limit memory use. It does not disable R8 to make builds look faster. Initial dependency downloads and R8 processing can still take time; caching primarily helps later runs.

The action verifies the APK signature, release application ID and non-debuggable manifest, and requires R8 mapping output. The mapping is uploaded as a separate diagnostic artifact. APKs are already compressed, so artifact upload skips redundant compression. Private keystores are removed after success or failure and are excluded from the explicit native cache.

The 0.1.4 [verification status](README.md#pippo-014) is documented separately from these build instructions.
