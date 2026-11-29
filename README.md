# Kairn

[![JitPack](https://jitpack.io/v/raulshma/Kairn.svg)](https://jitpack.io/#raulshma/Kairn)

Kairn is a Kotlin Multiplatform/Android library for verified application updates and release-note presentation. Release `0.2.1` provides a headless update controller, a GitHub Releases source, JVM/Android networking and storage adapters, Android package installation, optional Compose UI, and deterministic testing helpers.

The library does not download or install anything by itself. The host supplies release, transport, storage, artifact-store, and platform ports; the controller coordinates them and refuses to install an artifact that has not passed size, SHA-256, and platform audit checks.

## Features

- Common update state machine exposed as `StateFlow<UpdatePhase>`.
- Stable, beta, alpha, and all-inclusive channels; configurable channel rules by prerelease flag, tag/version/release-name/asset naming, or a custom filter; SemVer/CalVer comparison; rollout, skip, and snooze policies.
- GitHub Releases metadata with conditional caching and SHA-256 checksum discovery.
- HTTPS host allowlisting, redirect validation, bounded metadata and artifact reads.
- Resumable JVM downloads, private file storage, and DataStore persistence.
- Android APK package, version, and signing-certificate audit followed by `PackageInstaller`.
- Optional Android Compose update overlay, settings row, and What's New dialog.
- Distribution-managed no-op engine and in-memory/fake testing utilities.

## Platforms and toolchain

| Target | Availability |
| --- | --- |
| JVM | All seven KMP modules; JVM 17 bytecode |
| Android | All nine modules; API 24+ |
| Kotlin/Native, iOS, Linux, macOS, Windows | Not published in 0.2.1 |

`kairn-android` and `kairn-ui-compose` are Android-only AARs. `PackageFormat` also models desktop installer formats, but 0.2.1 does not ship a desktop installer implementation or native targets.

The repository build currently uses Kotlin `2.4.21`, Gradle `9.9.2`, Android Gradle Plugin `9.5.3`, JDK 17, and Android compile SDK `37`. Use a compatible consumer toolchain; the library does not require consumers to use Kairn's build-logic plugins.

## Modules

All artifacts use version `0.2.1`. The artifact IDs below are identical in both registries; the group is `com.github.raulshma.Kairn` on JitPack and `com.raulshma.kairn` on GitHub Packages.

| Artifact ID | Purpose |
| --- | --- |
| `core` | Update models, policy, controller, verification, and adapter interfaces |
| `whatsnew` | Release-note parsing, cumulative bundles, history, and acknowledgment |
| `http-okhttp` | OkHttp transport/downloader and private file artifact store |
| `source-github` | GitHub Releases source and metadata cache contracts |
| `storage-datastore` | DataStore implementations for update and What's New state |
| `android` | Android APK audit, permission flow, and package installation |
| `noop` | Disabled controller for externally managed distribution |
| `ui-compose` | Android Compose update and What's New presentation |
| `testing` | Fake clocks, storage, HTTP, artifacts, platforms, and release fixtures |

See [Modules](docs/modules.md) for coordinates, entry points, and selection guidance.

## Add JitPack

JitPack builds the artifacts from the repository's Git tags and serves them at `https://jitpack.io` with no credentials or token required. This is the simplest way to consume Kairn.

Add the repository at the end of the repository list in `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

JitPack publishes each module under group `com.github.raulshma.Kairn`, with the same artifact IDs and version shown in the tables above. The `v0.2.1` release tag maps to Maven version `0.2.1`; pin that exact version. JitPack builds a version the first time it is requested, so the first resolution can take a few minutes. Published versions are immutable after seven days.

Do not mix coordinates from JitPack and GitHub Packages in one build. They are separate copies of the same modules, and using both groups can put duplicate Kairn classes on the classpath. Pick one group and use it everywhere, including transitive Kairn dependencies.

## Add GitHub Packages (alternative)

Registry: `https://maven.pkg.github.com/raulshma/Kairn`

GitHub Packages requires authentication even when a package is public. Create a GitHub **classic personal access token** with `read:packages`. Use your GitHub username and token through environment variables; never commit either value.

```bash
export GPR_USER="<your-github-username>"
export GPR_TOKEN="<your-classic-pat-with-read:packages>"
```

Add the repository in `settings.gradle.kts` when using `dependencyResolutionManagement`:

```kotlin
dependencyResolutionManagement {
    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/raulshma/Kairn")
            credentials {
                username = providers.environmentVariable("GPR_USER").orNull
                password = providers.environmentVariable("GPR_TOKEN").orNull
            }
        }
        google()
        mavenCentral()
    }
}
```

If the project uses project-level repositories instead, put the same `maven { ... }` block in its `repositories` configuration. Do not disable Gradle's module metadata: KMP consumers need the published `.module` file to select the JVM or Android variant.

## Dependencies

The examples below use JitPack coordinates. To use GitHub Packages instead, replace the group `com.github.raulshma.Kairn` with `com.raulshma.kairn` in every coordinate; artifact IDs and versions are identical.

### Kotlin Multiplatform

```kotlin
kotlin {
    jvm()
    androidTarget()

    sourceSets {
        commonMain.dependencies {
            implementation("com.github.raulshma.Kairn:core:0.2.1")
            implementation("com.github.raulshma.Kairn:whatsnew:0.2.1")
            // Optional for distribution-managed builds:
            implementation("com.github.raulshma.Kairn:noop:0.2.1")
        }
        jvmMain.dependencies {
            implementation("com.github.raulshma.Kairn:http-okhttp:0.2.1")
            implementation("com.github.raulshma.Kairn:source-github:0.2.1")
            implementation("com.github.raulshma.Kairn:storage-datastore:0.2.1")
        }
        androidMain.dependencies {
            implementation("com.github.raulshma.Kairn:http-okhttp:0.2.1")
            implementation("com.github.raulshma.Kairn:source-github:0.2.1")
            implementation("com.github.raulshma.Kairn:storage-datastore:0.2.1")
            implementation("com.github.raulshma.Kairn:android:0.2.1")
            implementation("com.github.raulshma.Kairn:ui-compose:0.2.1")
        }
    }
}
```

Only include adapters used by the target. A JVM host must provide its own `UpdatePlatform`; Kairn has no default JVM installer.

### JVM-only application

```kotlin
dependencies {
    implementation("com.github.raulshma.Kairn:core:0.2.1")
    implementation("com.github.raulshma.Kairn:http-okhttp:0.2.1")
    implementation("com.github.raulshma.Kairn:source-github:0.2.1")
    implementation("com.github.raulshma.Kairn:storage-datastore:0.2.1")
}
```

### Android application

```kotlin
dependencies {
    implementation("com.github.raulshma.Kairn:core:0.2.1")
    implementation("com.github.raulshma.Kairn:http-okhttp:0.2.1")
    implementation("com.github.raulshma.Kairn:source-github:0.2.1")
    implementation("com.github.raulshma.Kairn:storage-datastore:0.2.1")
    implementation("com.github.raulshma.Kairn:android:0.2.1")

    // Optional:
    implementation("com.github.raulshma.Kairn:whatsnew:0.2.1")
    implementation("com.github.raulshma.Kairn:ui-compose:0.2.1")
}
```

Add `android.permission.INTERNET` to the host manifest. The Android adapter contributes `REQUEST_INSTALL_PACKAGES` and its non-exported status receiver through manifest merging.

## Binary size

Kairn's own code is small: the nine published AARs total about 0.7 MB compressed, and none of them add resources, assets, or native libraries. The larger cost comes from dependencies exposed with `api`, most of which are already present in typical apps.

| Module | AAR size | Notable transitive dependency |
| --- | --- | --- |
| `core` | 205 KB | kotlinx-coroutines-core (~1.6 MB JAR), kotlinx-serialization-json (~301 KB JAR) |
| `whatsnew` | 98 KB | — |
| `http-okhttp` | 105 KB | OkHttp 5.5.1 (~950 KB AAR) and Okio (~392 KB JAR) |
| `source-github` | 104 KB | — |
| `storage-datastore` | 31 KB | DataStore preferences-core (~51 KB AAR) |
| `android` | 40 KB | — |
| `ui-compose` | 95 KB | Compose Material 3 (~4.9 MB AAR) |
| `noop` | 9 KB | — |
| `testing` | 25 KB | Test-only; exclude from release builds |

`core` is required by every module and brings coroutines and serialization with it. If the host already uses coroutines, OkHttp, and Compose Material 3, the marginal cost is close to Kairn's own code.

Measured with the demo app's two unminified release flavors: the `store` flavor, which adds `http-okhttp`, `source-github`, and `android`, is 9.45 MB versus 8.98 MB for the `fdroid` flavor, which adds only `noop`. That is **+469 KB of APK download** and **+1.03 MB of DEX** (~5.2% and ~4.3%), mostly OkHttp/Okio code. Enable R8 minification in the consumer app; these figures are an upper bound because the demo does not minify.

`ui-compose` is the one module with a potentially large conditional cost: it requires Material 3, which is effectively free in an existing Compose Material 3 app but adds several MB to a non-Compose app. Omit `ui-compose` and `testing` where they are not needed.

## Quick start

1. Add JitPack (or GitHub Packages with credentials), then add the modules for your target.
2. Follow [Getting started](docs/getting-started.md) to construct the required ports with `UpdateKit.create`.
3. Call `initialize()`, collect `state`, perform a check, and start a download only from an `Available` release chosen by the user or host policy.
4. Handle `PermissionRequired`, `ReadyToInstall`, and `Failed`; call `install()` only after explicit user intent.
5. Keep the controller application-scoped and call `dispose()` when the owning runtime is permanently destroyed.

## Lifecycle and security essentials

- `UpdateController.state` is a `StateFlow`; UI collection does not own the controller.
- `cancel()` cancels the active download and returns to `Idle`. Resumable partial files may remain for a later attempt. `dispose()` cancels the controller scope.
- A successful check updates cadence state; failed checks do not. Manual checks bypass `minCheckInterval`.
- Only HTTPS URLs on exact allowlisted hosts are accepted, including after redirects. Custom mirrors require explicit host configuration.
- Every selected package asset must have a positive size and a valid SHA-256 digest; `GitHubReleaseSource` additionally requires this for every recognized package asset. Missing or mismatched verification data blocks installation.
- Android additionally verifies the on-disk file, APK package ID, increasing version code, and signing certificate before install.
- Unknown-sources permission is a user grant. Update ownership is optional, signature-gated, and restricted to Android 14+.
- What's New content is parsed as plain text. Remote notes cannot supply executable actions or links.

Read [Security](docs/security.md) before selecting custom hosts, tokens, release metadata, or signing pins.

## Documentation

- [Getting started](docs/getting-started.md)
- [Modules](docs/modules.md)
- [Android integration](docs/android.md)
- [Security](docs/security.md)
- [Configuration and behavior](docs/configuration.md)
- [Troubleshooting](docs/troubleshooting.md)
- [Maintainer publishing guide](docs/publishing.md)
- [Changelog](CHANGELOG.md)

Generated Dokka output is the public API reference. Build it with `./gradlew dokkaGeneratePublicationHtml`; see [Publishing](docs/publishing.md).

## License

Kairn is licensed under the [Apache License 2.0](LICENSE).
