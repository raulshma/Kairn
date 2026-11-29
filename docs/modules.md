# Modules

Kairn 0.1.0 publishes nine library modules. Every module uses version `0.1.0`; the coordinates in the table below use the GitHub Packages group `com.raulshma.kairn`. JitPack serves the same artifacts under group `com.github.raulshma.Kairn` with identical artifact IDs, as shown in the [README](../README.md#add-jitpack). The `app` sample and build-logic modules are not published.

| Module | Maven coordinate | Targets | Purpose |
| --- | --- | --- | --- |
| Core | `com.raulshma.kairn:core:0.1.0` | JVM, Android | Controller, ports, models, policy, matching, verification contracts |
| What's New | `com.raulshma.kairn:whatsnew:0.1.0` | JVM, Android | Release-note aggregation and acknowledgment state |
| OkHttp | `com.raulshma.kairn:http-okhttp:0.1.0` | JVM, Android | HTTPS transport, resumable downloader, private file artifact store |
| GitHub | `com.raulshma.kairn:source-github:0.1.0` | JVM, Android | GitHub Releases source, checksum discovery, conditional metadata cache |
| DataStore | `com.raulshma.kairn:storage-datastore:0.1.0` | JVM, Android | DataStore-backed update and What's New persistence |
| Android | `com.raulshma.kairn:android:0.1.0` | Android | Package audit, unknown-sources permission, PackageInstaller integration |
| Noop | `com.raulshma.kairn:noop:0.1.0` | JVM, Android | Disabled controller for distribution-managed installs |
| Compose UI | `com.raulshma.kairn:ui-compose:0.1.0` | Android | Material 3 update overlay/settings and What's New UI |
| Testing | `com.raulshma.kairn:testing:0.1.0` | JVM, Android | Deterministic clocks, storage, network, artifact, and platform fakes |

All seven KMP libraries publish JVM and Android variants. Their common source sets share core contracts; concrete OkHttp, GitHub, DataStore, and artifact-storage implementations live in JVM/Android source sets as appropriate. The Android and Compose modules are Android-library publications. No module publishes native targets in 0.1.0.

## kairn-core

**Use when:** every integration, including `NoopUpdateEngine`, needs the controller and public contracts.

**Key entry points:**

- `UpdateKit.create { ... }` creates an `UpdateController`.
- `UpdateKitBuilder` holds required ports, current version, policy, security, and platform environment.
- `UpdateController` exposes `StateFlow<UpdatePhase>`, `initialize`, `checkForUpdates`, `download`, `install`, `requestInstallPermission`, `retry`, `cancel`, `snooze`, `skip`, and `dispose`.
- `UpdatePhase` and its subclasses represent the observable lifecycle; `UpdateFailure` represents typed failures.
- `ReleaseSource`, `HttpTransport`, `UpdateStorage`, `UpdatePlatform`, `ArtifactDownloader`, and `ArtifactStore` are the host integration ports.
- `AppVersion` parses versions; `VersionComparators` exposes the `SemVer`, `CalVer`, and `VersionCode` comparators; `VersionScheme` enumerates `SEMVER`, `CALVER`, and `VERSION_CODE`.
- `AssetMatcher`, `PackageFormat`, `FormFactor`, and `ReleaseAsset` select compatible artifacts.
- `PolicyConfig`, `DefaultUpdatePolicy`, and `UpdateUrgency` control update selection and presentation urgency.
- `SecurityConfig`, `HttpsHostValidator`, `ArtifactVerifier`, and `StoredArtifact` define security inputs and verified artifacts.
- `StorageKeys` names controller-owned persistence keys.
- `assetMatcher { ... }` creates a configured matcher.

The core module does not implement a desktop installer. A JVM host must provide a real `UpdatePlatform` before offering downloads/installations.

## kairn-whatsnew

**Use when:** the application presents cumulative changes across multiple releases.

**Key entry points:**

- `WhatsNewController`: initialization, refresh, pending bundles, history, acknowledgment, dismissal, and host-action resolution.
- `WhatsNewConfig`: minimum significance, curated/bundled content, actions, prerelease policy, and first-install behavior.
- `WhatsNewBundle`, `WhatsNewVersion`, `Highlight`, `CuratedRelease`, `BundledRelease`, and their enums model presentable content.
- `WhatsNewMarkdownParser` converts Markdown release bodies into bounded plain-text highlights.
- `WhatsNewJsonParser` parses bundled `{ "releases": [...] }` content.
- `WhatsNewStorage` is the persistence port; `InMemoryWhatsNewStorage` is an in-memory implementation.

This module does not fetch releases and does not install packages. Supply current and candidate `ReleaseInfo` values during `refresh`.

## kairn-http-okhttp

**Use when:** the host uses OkHttp and the Kairn resumable file-download/storage implementation.

**Key entry points:**

- `OkHttpHttpTransport`: GET/HEAD with explicit redirect validation, bounded metadata reads, and rate-limit mapping.
- `OkHttpArtifactDownloader`: exact-size/SHA-256 artifact download, range resume, durable partials, and verified artifact creation.
- `FileArtifactStore`: private app-owned storage, pending/final files, atomic sidecars, free-space checks, revalidation, and cleanup.

The adapters do not create or share an `OkHttpClient` implicitly. Construct one `OkHttpHttpTransport` and reuse it in both `GitHubReleaseSource` and `OkHttpArtifactDownloader`; the transport creates a default client when none is supplied and closes only clients it created. Reuse one `FileArtifactStore` for the downloader and `UpdateKitBuilder.artifactStore`. `OkHttpArtifactDownloader.create(...)` constructs its own transport/store stack.

## kairn-source-github

**Use when:** release metadata and artifacts are published as GitHub Releases.

**Key entry points:**

- `GitHubReleaseSource(owner, repository, ...)`.
- `GitHubReleaseConfig`: API base URL, allowed API hosts, page size/limits, user agent, and optional access token.

The source maps GitHub release tags/assets into core models and requires a resolvable SHA-256 for every recognized package asset. It supports stable latest-release lookup, beta/alpha release scanning, pagination, draft filtering, and ETag/Last-Modified caching when update storage is supplied.

GitHub does not populate Kairn's rollout, mandatory, minimum-supported-version, deadline, or version-code fields. Use a custom `ReleaseSource` when those policies are required.

## kairn-storage-datastore

**Use when:** update and What's New state should survive process restarts without a custom database implementation.

**Key entry points:**

- `DataStoreUpdateStorage.create(directory)` or `create(directory, scope)`.
- `DataStoreWhatsNewStorage.create(directory)` or `create(directory, scope)`.

The update adapter stores a complete string-keyed snapshot under `kairn-update-storage.preferences_pb`; its transactions are mutex/DataStore atomic. The What's New adapter uses a separate `kairn-whatsnew-storage.preferences_pb` file and exposes snapshot/history state.

Use application-private directories. Do not construct two DataStore instances for the same file. Neither adapter encrypts data.

## kairn-android

**Use when:** the application installs Android APK updates through `PackageInstaller`.

**Key entry points:**

- `AndroidUpdatePlatform`: APK audit, certificate/signature validation, unknown-sources permission checks, installation sessions, and resume helpers.
- `AndroidInstallState`: idle, active, pending user action, and completed installer state.
- `UpdateStatusReceiver`: non-exported manifest receiver used by the installer integration; consumers should not add or export it themselves.

Optional constructor inputs are a set of certificate SHA-256 pins, API 34+ signature-gated update ownership, and an `ArtifactStore` used by `AndroidUpdatePlatform.initialize()` when the platform is driven directly rather than through `UpdateController`.

The module contributes `REQUEST_INSTALL_PACKAGES` and its receiver in the library manifest. The host application still needs `INTERNET` when fetching releases.

## kairn-noop

**Use when:** another distribution channel owns updates, such as F-Droid or an enterprise managed store.

**Key entry point:**

```kotlin
val updates = NoopUpdateEngine.create(
    currentVersion = currentVersion,
    storage = storage,
)
```

`disabledReason` defaults to `DisabledReason.DISTRIBUTION_MANAGED`. The controller starts disabled and check/download/install operations return without touching adapters. What's New remains a separate optional feature.

## kairn-ui-compose

**Use when:** an Android Jetpack Compose host wants Material 3 presentation for Kairn state.

**Key entry points:**

- `UpdateOverlay(...)`: adaptive dialog/bottom sheet for checking, availability, progress, permission, ready, install, and failure phases.
- `UpdateSettingsRow(...)`: update-status row with an open callback.
- `WhatsNewDialog(...)`: pending/history tabs and host-defined action callbacks.

Callbacks delegate user intent to the host controller; the composables do not own runtime creation, networking, or permission navigation. See [Android integration](android.md#compose-ui).

## kairn-testing

**Use when:** host integrations and policy behavior need deterministic tests without Android PackageInstaller or real network/files.

**Key entry points:**

- `FakeClock` and `FakeStorage` for time and transactional state.
- `FakeReleaseSource` and `FakeHttpTransport` for metadata/network scenarios.
- `FakeArtifactDownloader` and `FakeArtifactStore` for artifact and lifecycle tests.
- `FakePlatform` for audit, permission, and installation behavior.
- `testRelease(...)`, `testStoredArtifact(...)`, and `failureMessage(...)` fixture helpers.

The default `testRelease` is version `2.0.0` with digest `"a".repeat(64)`. `FakeArtifactStore.begin` is intentionally unsupported: controller download tests should use `FakeArtifactDownloader`, which can produce a stored artifact without invoking store streaming.

For network integration tests, use the real OkHttp adapters with a local HTTPS server trusted by the test client and an explicit validator configured for that server. For plain-HTTP tests, use a custom `HttpTransport`; a permissive validator alone does not bypass the adapters' HTTPS check.
