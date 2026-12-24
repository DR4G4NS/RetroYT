# Building and releasing RetroYT

Run commands from the repository root. Use the checked-in Gradle wrapper; no system Gradle installation is required.

## Local setup

- JDK 21, with `JAVA_HOME` pointing to it.
- Android SDK platform 36 and accepted SDK licenses. Set `ANDROID_HOME` to your SDK installation, or configure `sdk.dir` in an untracked `local.properties` file.
- NDK `28.2.13676358` and CMake `3.22.1`, as pinned in `gradle/libs.versions.toml`. Install them using Android Studio's SDK Manager.
- Internet access to Google Maven, Maven Central, the Gradle distribution server and JitPack.
- Python 3.10 or newer for the license inventory and corresponding-source tools.

On Windows PowerShell:

```powershell
.\gradlew.bat :app:assembleNormalRelease
.\gradlew.bat lint
.\gradlew.bat :app:testNormalDebugUnitTest --tests 'code.name.monkey.retromusic.metadata.*' --tests 'code.name.monkey.retromusic.glide.*'
```

On Linux/macOS, use `./gradlew` for the same tasks. APKs are written under `app/build/outputs/apk/<flavor>/<build-type>/`. GitHub distributes the optimized `normalRelease` APK, including the Google SDKs. Debug builds use the `.debug` application ID suffix.

## Release signing

Keep a persistent private signing key and an independent backup outside the repository. Updates require the same signing identity. Without signing properties, local release builds and Android CI artifacts use a debug key and are not intended for publication.

The build reads `retro.properties` from the repository root. Its format is:

```properties
storeFile=../retro.keystore
storePassword=YOUR_STORE_PASSWORD
keyAlias=YOUR_KEY_ALIAS
keyPassword=YOUR_KEY_PASSWORD
```

`storeFile` is resolved relative to `app/`, so this example points to `retro.keystore` in the repository root. These files are ignored by Git. Use Java properties escaping for special characters in property values; never paste actual values into issues, logs or documentation.

For GitHub Releases, configure these repository **Actions secrets** in Settings → Secrets and variables → Actions:

| Secret | Contents |
| --- | --- |
| `SIGNING_KEYSTORE_GITHUB` | Base64 encoding of the complete keystore file |
| `SIGNING_PROPERTIES_GITHUB` | Base64 encoding of the complete properties file above |

Encode file bytes, not file paths. Keep the example's relative keystore path for CI. The release job fails if either secret is missing or cannot be decoded, and removes signing files when finished.

## GitHub checks and publication

1. Push your working branch and open a pull request against `main`. Android CI runs lint, metadata/artwork regression tests, the license inventory check and assembly of the optimized release. It can also be started manually from Actions.
2. After the checks pass and the intended changes are merged, choose a new `v`-prefixed tag matching the app version in `app/build.gradle.kts`. Review the commit before pushing that tag: a `v*` tag starts publication automatically.
3. Release CI validates the wrapper, runs lint and the regression tests, verifies the license inventory, builds the signed `normalRelease` APK and bundles the corresponding source. It publishes the APK, `RetroYT-corresponding-source.tar.gz` and `SHA256SUMS.txt` together.
4. Review the release notes and download the published files. On Linux, verify both downloads with `sha256sum -c SHA256SUMS.txt`; on PowerShell, compare `Get-FileHash <file> -Algorithm SHA256` against the manifest. Verify installation and updates on a device before announcing the release.

The source bundle is built from the tagged commit, so tracked changes must be committed first. See [source distribution](SOURCE_DISTRIBUTION.md), [publication notes](PUBLICATION.md) and [attribution](ASSET_ATTRIBUTION.md). Upload source through Git; APKs and source bundles belong in Releases, not in the Git working tree.
