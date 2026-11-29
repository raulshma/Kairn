# Changelog

All notable changes to Kairn are documented in this file. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and releases use semantic versions.

## [0.2.1] - 2026-11-29

### Fixed

- Android self-install now uses a mutable status-receiver `PendingIntent` for `PackageInstaller.Session.commit()`. Android 14+ rejects an immutable receiver with "The commit() status receiver should come from a mutable PendingIntent", which made installation fail after download and unknown-sources approval.

## [0.2.0] - 2026-11-29

### Added

- `ReleaseChannel.ALL` includes every release, including prereleases whose version has no `alpha`/`beta` token.
- `ChannelSelector` configures channel inclusion by prerelease flag, tag pattern, normalized version pattern, human-readable release name, and asset name.
- `ChannelFilter` gives hosts full programmatic control over channel matching.
- `channelSelectors` and `channelFilter` on `GitHubReleaseConfig` and `PolicyConfig`, so the GitHub source and the update policy can apply the same channel rules. `channelPattern` remains as a legacy version-pattern shorthand.
- `ReleaseInfo.name` carries GitHub's human-readable release title.

### Changed

- Channel matching is now shared between `GitHubReleaseSource` and `DefaultUpdatePolicy` via `ChannelMatching`, so both stages agree on what a channel includes.
- GitHub metadata parse failures now include the underlying cause in the error detail.

## [0.1.0] - 2026-11-28

Initial Kairn release: a Kotlin Multiplatform update orchestration library with JVM and Android support, concrete GitHub/OkHttp/DataStore adapters, Android self-install integration, What's New, Compose presentation, and deterministic testing utilities.

### Added

- `UpdateKit.create { ... }` and `UpdateController` with initialization, coalesced checks, download, verification, platform audit, permission, installation, retry, cancellation, snooze, skip, and disposal.
- Observable `StateFlow<UpdatePhase>` lifecycle and typed update/verification failures.
- SemVer, CalVer, and version-code comparison; stable/beta/alpha channels; deterministic rollout; minimum-supported versions; mandatory releases/deadlines; and successful-check cadence.
- Configurable asset matching for package formats, ABI preferences, universal fallback, required labels, form factor, and exclusion globs.
- Exact-size and SHA-256 verification with constant-time digest comparison.
- HTTPS exact-host URL validation, redirect validation, bounded metadata reads, artifact size limits, and free-space margins.
- `GitHubReleaseSource` with latest/paginated release lookup, draft filtering, checksum-file discovery, asset digest requirements, optional access token, and ETag/Last-Modified metadata caching.
- `OkHttpHttpTransport` with manual redirect handling, bounded bodies, sensitive-header stripping across origins, and rate-limit failure mapping.
- `OkHttpArtifactDownloader` with resumable safe-ETag downloads, durable partials, integrity checks, and download progress.
- `FileArtifactStore` with private owner-only storage, atomic sidecars/final files, managed-path and symlink checks, pending-artifact revalidation, free-space accounting, and cleanup.
- `DataStoreUpdateStorage` with atomic snapshots for controller and GitHub metadata state.
- `AndroidUpdatePlatform` with APK package/version/signing audit, certificate pins and rotation checks, unknown-sources permission handling, PackageInstaller sessions, status receiver, pending-user-action resume, and optional API 34+ signature-gated update ownership.
- `NoopUpdateEngine` for distribution-managed builds.
- `WhatsNewController` with curated/bundled/remote precedence, cumulative bundles, significance thresholds, locale fallback, safe Markdown-to-plain-text parsing, history, acknowledgment, and host-only actions.
- `DataStoreWhatsNewStorage` and `InMemoryWhatsNewStorage`.
- Material 3 Compose `UpdateOverlay`, `UpdateSettingsRow`, and `WhatsNewDialog`.
- Deterministic testing fakes and fixtures in `kairn-testing`.
- Sample Android app with separate self-updating `store` and distribution-managed `fdroid` runtime flavors.
- Maven publication to GitHub Packages with source and Dokka Javadoc artifacts, POM license/SCM metadata, and local Maven publication support.
- Consumer and maintainer documentation for setup, modules, Android, security, configuration, troubleshooting, and publishing.

### Platform and publication matrix

- JVM 17 and Android API 24+ library targets.
- Android compile SDK 37.
- Seven KMP modules: `kairn-core`, `kairn-whatsnew`, `kairn-http-okhttp`, `kairn-source-github`, `kairn-storage-datastore`, `kairn-noop`, and `kairn-testing`.
- Two Android-only modules: `kairn-android` and `kairn-ui-compose`.
- Maven group `com.raulshma.kairn`, version `0.1.0`, registry `https://maven.pkg.github.com/raulshma/Kairn`.
- Apache License 2.0.

### Notes

- Kairn 0.1.0 does not publish Kotlin/Native or desktop targets, and it does not include a JVM desktop installer. JVM hosts provide their own `UpdatePlatform`.
- GitHub Releases metadata does not populate rollout, mandatory, minimum-supported-version, deadline, or Android version-code policy fields; custom sources can supply them.
- GitHub package assets require SHA-256 metadata, including assets not selected for the current device.
- GitHub Packages requires credentials even when a package is public.

See the [README](README.md) for the module overview and [Getting started](docs/getting-started.md) for integration.

[0.2.1]: https://github.com/raulshma/Kairn/releases/tag/v0.2.1
[0.2.0]: https://github.com/raulshma/Kairn/releases/tag/v0.2.0
[0.1.0]: https://github.com/raulshma/Kairn/releases/tag/v0.1.0
