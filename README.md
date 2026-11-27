# Kairn

Kairn is a Kotlin Multiplatform/Android library for verified application updates and release-note presentation. Release `0.1.0` provides a headless update controller, a GitHub Releases source, JVM/Android networking and storage adapters, Android package installation, optional Compose UI, and deterministic testing helpers.

The library does not download or install anything by itself. The host supplies release, transport, storage, artifact-store, and platform ports; the controller coordinates them and refuses to install an artifact that has not passed size, SHA-256, and platform audit checks.

## Features

- Common update state machine exposed as `StateFlow<UpdatePhase>`.
- Stable, beta, and alpha channels; SemVer/CalVer comparison; rollout, skip, and snooze policies.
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
| Kotlin/Native, iOS, Linux, macOS, Windows | Not published in 0.1.0 |

`kairn-android` and `kairn-ui-compose` are Android-only AARs. `PackageFormat` also models desktop installer formats, but 0.1.0 does not ship a desktop installer implementation or native targets.

The repository build currently uses Kotlin `2.4.21`, Gradle `9.9.2`, Android Gradle Plugin `9.5.3`, JDK 17, and Android compile SDK `37`. Use a compatible consumer toolchain; the library does not require consumers to use Kairn's build-logic plugins.

## Modules

All artifacts use group `com.raulshma.kairn` and version `0.1.0`.

| Artifact ID | Purpose |
| --- | --- |
| `kairn-core` | Update models, policy, controller, verification, and adapter interfaces |
| `kairn-whatsnew` | Release-note parsing, cumulative bundles, history, and acknowledgment |
| `kairn-http-okhttp` | OkHttp transport/downloader and private file artifact store |
| `kairn-source-github` | GitHub Releases source and metadata cache contracts |
| `kairn-storage-datastore` | DataStore implementations for update and What's New state |
| `kairn-android` | Android APK audit, permission flow, and package installation |
| `kairn-noop` | Disabled controller for externally managed distribution |
| `kairn-ui-compose` | Android Compose update and What's New presentation |
| `kairn-testing` | Fake clocks, storage, HTTP, artifacts, platforms, and release fixtures |

See [Modules](docs/modules.md) for coordinates, entry points, and selection guidance.

## Add GitHub Packages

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

### Kotlin Multiplatform

```kotlin
kotlin {
    jvm()
    androidTarget()

    sourceSets {
        commonMain.dependencies {
            implementation("com.raulshma.kairn:kairn-core:0.1.0")
            implementation("com.raulshma.kairn:kairn-whatsnew:0.1.0")
            // Optional for distribution-managed builds:
            implementation("com.raulshma.kairn:kairn-noop:0.1.0")
        }
        jvmMain.dependencies {
            implementation("com.raulshma.kairn:kairn-http-okhttp:0.1.0")
            implementation("com.raulshma.kairn:kairn-source-github:0.1.0")
            implementation("com.raulshma.kairn:kairn-storage-datastore:0.1.0")
        }
        androidMain.dependencies {
            implementation("com.raulshma.kairn:kairn-http-okhttp:0.1.0")
            implementation("com.raulshma.kairn:kairn-source-github:0.1.0")
            implementation("com.raulshma.kairn:kairn-storage-datastore:0.1.0")
            implementation("com.raulshma.kairn:kairn-android:0.1.0")
            implementation("com.raulshma.kairn:kairn-ui-compose:0.1.0")
        }
    }
}
```

Only include adapters used by the target. A JVM host must provide its own `UpdatePlatform`; Kairn has no default JVM installer.

### JVM-only application

```kotlin
dependencies {
    implementation("com.raulshma.kairn:kairn-core:0.1.0")
    implementation("com.raulshma.kairn:kairn-http-okhttp:0.1.0")
    implementation("com.raulshma.kairn:kairn-source-github:0.1.0")
    implementation("com.raulshma.kairn:kairn-storage-datastore:0.1.0")
}
```

### Android application

```kotlin
dependencies {
    implementation("com.raulshma.kairn:kairn-core:0.1.0")
    implementation("com.raulshma.kairn:kairn-http-okhttp:0.1.0")
    implementation("com.raulshma.kairn:kairn-source-github:0.1.0")
    implementation("com.raulshma.kairn:kairn-storage-datastore:0.1.0")
    implementation("com.raulshma.kairn:kairn-android:0.1.0")

    // Optional:
    implementation("com.raulshma.kairn:kairn-whatsnew:0.1.0")
    implementation("com.raulshma.kairn:kairn-ui-compose:0.1.0")
}
```

Add `android.permission.INTERNET` to the host manifest. The Android adapter contributes `REQUEST_INSTALL_PACKAGES` and its non-exported status receiver through manifest merging.

## Quick start

1. Configure the registry and credentials, then add the modules for your target.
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
