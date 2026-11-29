# Troubleshooting

Start by identifying the failing layer: Gradle resolution, metadata check, asset selection/download, verification, permission, installation, or persistence. `UpdatePhase.Failed.stage` narrows this down for runtime failures.

## GitHub Packages authentication or dependency resolution

Public packages in `https://maven.pkg.github.com/raulshma/Kairn` still require credentials.

### 401/403 while resolving Kairn

Check all of the following:

1. `GPR_USER` is your GitHub username and `GPR_TOKEN` is a **classic** PAT with `read:packages`.
2. Both variables are available to the Gradle process, not just an IDE terminal launched earlier.
3. The repository URL is exactly `https://maven.pkg.github.com/raulshma/Kairn`.
4. The PAT owner has access to the package and the credential block is in the active `dependencyResolutionManagement` repositories when `FAIL_ON_PROJECT_REPOS` is used.
5. Group/artifact/version are exact: `com.raulshma.kairn:core:0.2.1`, for example.

```kotlin
maven {
    name = "GitHubPackages"
    url = uri("https://maven.pkg.github.com/raulshma/Kairn")
    credentials {
        username = providers.environmentVariable("GPR_USER").orNull
        password = providers.environmentVariable("GPR_TOKEN").orNull
    }
}
```

Do not put a token in `build.gradle.kts`, `gradle.properties` committed to source control, an APK, or logs. Rotate a token if it was exposed. Package-registry credentials are unrelated to GitHub release API limits at runtime.

### Artifact not found

- Confirm version `0.2.1` has actually been published to the `raulshma/Kairn` registry.
- Confirm package visibility permits the credential's account to read it.
- Check for a typo in the coordinate or registry owner/repository capitalization.
- If resolution is using a stale negative cache, refresh Gradle dependencies from a clean environment.

Maintainer publication status and commands are in [Publishing](publishing.md).

## Gradle variants, Kotlin metadata, or Android merge errors

### No matching variant / no compatible artifact

Kairn 0.2.1 publishes JVM and Android variants only. There are no native, desktop, iOS, or Kotlin/Native library variants.

- Use the KMP dependencies in `commonMain` only for APIs implemented in common code.
- Put `kairn-http-okhttp`, `kairn-source-github`, and `kairn-storage-datastore` in `jvmMain` and `androidMain`, not shared native source sets.
- `kairn-android` and `kairn-ui-compose` are Android-only.
- For a JVM-only consumer, use `implementation("com.raulshma.kairn:core:0.2.1")` and JVM adapter coordinates, not Android variants.
- Consume Maven coordinates rather than `project(":kairn-...")`; project dependencies exist only inside this repository's sample build.

If Kotlin metadata is unreadable, update to a Kotlin toolchain compatible with the library's Kotlin 2.4.21 build. For Android resource/manifest errors, install SDK 37 and use an AGP version compatible with the KMP Android plugin. Kairn's Android minimum is API 24 and bytecode targets JVM 17.

### Duplicate classes or storage files

Do not mix repository-local project modules with published Kairn coordinates in the same consumer graph. Keep one Kairn version across modules. Do not create multiple `DataStoreUpdateStorage`/`DataStoreWhatsNewStorage` instances for the same preferences file; use one application-scoped runtime.

### Compose or Lifecycle symbols missing

`kairn-ui-compose` does not supply `collectAsStateWithLifecycle`. Add AndroidX Lifecycle runtime-compose in the host app. The Compose components are in package `com.raulshma.kairn.ui.update`. Android-only modules cannot be resolved from a plain JVM source set.

## Check succeeds but no update appears

Inspect `UpdatePhase` first:

| Observation | Likely cause / action |
| --- | --- |
| State returns quickly to `Idle` on startup/resume | Successful check is inside the 12-hour `minCheckInterval`. Use `MANUAL` to bypass cadence. |
| `Checking` never starts on a later automatic check | Cadence suppression occurs before metadata fetch. Manual checks bypass it. |
| `UpToDate` | No newer compatible, channel-matching, rollout-allowed, non-skipped/non-snoozed candidate. This also happens when every candidate is filtered out. |
| `Available` never becomes `ReadyToInstall` | Start `download(available.release)` after user/policy approval; checks do not auto-download. |
| Older cached release | Validate channel, version comparator/tag, source implementation, and conditional cache behavior. |

Default-policy filters include:

- Version must compare newer than `currentVersion`.
- Stable excludes prereleases; beta/alpha require the expected prerelease name when no `channelPattern` is set.
- `channelPattern`, if set, overrides prerelease/channel-name checks and must match the normalized version.
- Rollout percentage can exclude the installation ID. Preserve the persisted ID across launches.
- A snoozed exact version is suppressed until expiry; skipped exact versions remain suppressed until storage is changed.
- A release with no compatible asset is skipped; another candidate may then be selected.

GitHub stable uses `/releases/latest`, not an arbitrary prerelease. The GitHub adapter does not map rollout, mandatory, minimum-supported, deadline, or version-code fields. For those policies, use a custom `ReleaseSource`.

A failed check does not update `LAST_SUCCESSFUL_CHECK`, so it should not postpone the next automatic check. Concurrent checks join the first in-flight check, including its trigger; a manual call made during a startup check may observe the startup trigger.

## No compatible asset

### Metadata fetch fails before policy runs

`GitHubReleaseSource` requires SHA-256 for **every recognized package asset**, even assets irrelevant to the current device. Publish checksums for all package assets or remove stale unusable assets from the release.

Supported checksum discovery:

- `SHA256SUMS`
- `SHA256SUMS.txt`
- `checksums.txt`
- `<asset>.sha256`
- `<asset>.sha256sum`
- `<asset>.checksum`

### Policy reports UpToDate instead of an asset error

`AssetMatcher` filters candidates before default policy can report availability. Check:

- Asset format is in `supportedFormats`; default is APK.
- Asset has a positive `sizeBytes`.
- Required label tokens match exactly and are case-sensitive.
- Exclusion globs do not remove the asset.
- ABI labels/names follow `-$abi-` or `-$abi.<extension>` conventions.
- `abiPreference`/`supportedAbis` contains the device ABI.
- Universal fallback is enabled when expected.

The default matcher scores filenames/labels; it does not unpack APK native libraries. Correct asset naming is required. If all releases are filtered, default policy emits `UpToDate`; only direct download reselection can emit `NoCompatibleAsset`.

## Verification failures

`VerificationFailed.reason` identifies the failing check:

| Reason | Diagnosis and fix |
| --- | --- |
| `UNTRUSTED_URL` | URL is not HTTPS, uses credentials/an unsupported port, contains rejected syntax, or redirects outside the exact host allowlist. Add only the intended host and validate redirects. |
| `MISSING_DIGEST` | Release asset has no SHA-256. Publish GitHub asset digest/checksum metadata. |
| `INVALID_DIGEST` | Digest is not 64 hex digits with optional `sha256:` prefix. Correct the checksum format. |
| `SIZE_MISMATCH` | GitHub size, response length, stored size, or downloaded bytes differ. Republish with exact size; investigate truncation/proxies. |
| `DIGEST_MISMATCH` | Downloaded/stored bytes do not match release SHA-256. Discard/retry and investigate tampering or incorrect checksums. |
| `PACKAGE_ID_MISMATCH` | APK package ID differs from `AndroidUpdatePlatform.packageName`. Build the correct application ID. |
| `DOWNGRADE_BLOCKED` | APK archive version code is not greater than installed. Increment `versionCode`. |
| `INVALID_SIGNATURE` | APK/archive signing information is absent or unreadable. Sign the APK correctly. |
| `SIGNING_CERTIFICATE_MISMATCH` | Candidate does not match installed history or configured certificate pins. Check signing-key rotation/pins. |

Core emits `Verifying(SIZE)` then `Verifying(DIGEST)`. Android package/version/signing checks happen inside platform audit without separate core stage emissions.

Do not bypass verification to make a release work. A checksum from the same release protects integrity but does not replace Android signing trust; see [Security](security.md).

## Permission failures

### Stuck in PermissionRequired

The artifact is already verified; this phase means `platform.canInstall()` is false.

- On API 26+, open the app-specific unknown-sources setting and enable it for the exact package.
- On API 24–25, enable installation from unknown sources in security settings.
- Call `updates.requestInstallPermission()` only from `PermissionRequired`; it launches settings and immediately rechecks.
- On resume, use `platform.resumeInstallPermission()` to inspect the grant. In 0.2.1 there is no grant-only transition out of `PermissionRequired`: `install()` from that phase is a no-op. Invoke `updates.requestInstallPermission()` again after a grant; Android reopens settings, immediately rechecks, and moves to `ReadyToInstall`. After returning from that settings screen, use the install action.
- If the grant is absent, leave the phase pending rather than repeatedly reopening settings from every `onResume`.
- Ensure the library manifest's `REQUEST_INSTALL_PACKAGES` permission was not removed by a host manifest/tool.

`retry()` on a permission-stage `Failed` calls `install()` again; it does not launch settings. If permission has not been granted, it will return to `PermissionRequired`.

Some device-management policies can disallow unknown-source installs even when the app setting appears enabled. In that case, use the organization's managed distribution path or `NoopUpdateEngine`.

## Installation failures

`AndroidInstallState` distinguishes `Active`, `PendingUserAction`, and `Completed`; the receiver maps installer status to `InstallResult`.

### "The commit() status receiver should come from a mutable PendingIntent"

Android 14+ rejects an immutable status receiver passed to `PackageInstaller.Session.commit()`. Kairn 0.2.1 creates this receiver as a mutable PendingIntent; upgrade to 0.2.1 or later if an earlier version fails at install time with this message.

### Pending installer confirmation

The controller remains `Installing` while Android waits for user action. The platform tries to launch a supplied confirmation intent automatically. From `onResume`, call `platform.resumeInstall()` as a fallback. Keep the same runtime/platform instance alive.

### InstallCancelledByUser

The user aborted the installer. The verified artifact remains available; offer an explicit retry rather than looping automatically.

### InstallError / conflict / blocked / invalid / storage / timeout

- Confirm package ID, increasing version code, ABI compatibility, and signing continuity.
- Check available device storage; installation needs more than the final APK size.
- Confirm the non-exported `UpdateStatusReceiver` from the library manifest is present and not overridden.
- Confirm `canRequestPackageInstalls()`/legacy secure setting is true.
- For Android 14+ update ownership, remember it only applies when the signature-gated permission is already granted. It is not a normal runtime permission fix.
- Installer-reported timeouts are not automatically marked retryable by the controller. Inspect pending PackageInstaller sessions before explicitly retrying.

### Process was killed during installation

Kairn 0.2.1 does not reattach to active PackageInstaller sessions after process death. Recreate/initialize the controller after restart. The system may have completed, aborted, or left the prior session; do not assume the old coroutine will resume.

## Network, redirect, metadata, and rate-limit errors

### NetworkUnavailable / Timeout

- Verify host `INTERNET` permission on Android.
- Check DNS, TLS trust, proxy configuration, and connectivity.
- Default URL validation allows only HTTPS exact GitHub hosts on port 443.
- Every redirect must validate; private proxies/CDNs require explicit exact host configuration.
- Metadata bodies are capped at 2 MiB by default and redirects at five.
- The GitHub source has no stale-on-network-error fallback; a valid cached response is used only with a usable conditional 304, not as a general offline release list.

### RateLimited

Kairn maps HTTP 429 and GitHub rate-exhausted 403 to `RateLimited(retryAfter)`. Respect `Retry-After`/reset time instead of retrying immediately. A least-privilege `GitHubReleaseConfig.accessToken` can increase API quota for private/rate-limited access. The token is sent only to GitHub API requests.

A classic PAT with `read:packages` is a Maven credential, not necessarily sufficient GitHub API access for a private release repository. Configure a separate, least-privilege API token when needed.

### Unusable 304 / unexpected empty list

A 304 requires a usable matching cached page. Missing/incompatible cache becomes `NetworkUnavailable`. A GitHub 404 for the repository/latest endpoint returns an empty release list and default policy reports `UpToDate`; verify owner, repository, visibility, and release existence.

## Storage failures

### InsufficientStorage

`Failed` reports `requiredBytes` and `availableBytes`. The requirement is approximately `asset.sizeBytes * storageMargin` (default 2.5). Free old artifacts/app data or increase storage; do not set margin below 1.0. A temporary download cancellation can leave a partial that consumes space until resumed or cleaned.

### Cannot create/restrict artifact directory

Use an app-private writable directory:

- Android: `filesDir/kairn-artifacts`.
- JVM: a directory owned by the application's OS user.

`FileArtifactStore` applies owner-only permissions and fails if it cannot. Do not use shared/public/external directories. If canonicalization, symlink checks, or sidecar limits fail, inspect directory ownership and corrupted store files rather than disabling path validation.

### DataStore errors / state resets

Use one DataStore instance per preferences file. Kairn update and What's New files are separate. Clearing app data or reinstalling removes installation ID, skip/snooze, successful-check, and pending-artifact state. Storage is not encrypted.

## Update or What's New UI not showing

- `UpdateOverlay.visible` is controlled by the host; ensure it is true for the phase you want to present.
- Mandatory presentation removes dismissal, but a host can still hide the composable. This is not enforcement.
- `WhatsNewConfig.minimumSignificance` defaults to `MINOR`, so patch-only changes are not presented.
- First installs are silent by default (`silentFirstInstall = true`).
- Same-install refresh preserves existing pending content; downgrade clears pending and resets the marker.
- `WhatsNewDialog` acknowledges after a rendered frame/dismissal; use bundle-specific `markSeen`/`dismiss` when content may refresh while displayed.
- Curated content overrides bundled content, which overrides remote notes for a version.
- Remote Markdown links retain labels only; no URLs/actions are injected.
- Do not display update and What's New modals simultaneously.

See [Configuration](configuration.md) for complete state and policy behavior.

## Runtime disposal or stuck operations

- `cancel()` only cancels downloads, not checks or installs.
- `dispose()` permanently cancels the controller scope and any other work sharing it.
- Close an internally owned `OkHttpHttpTransport` when the runtime is destroyed; do not close a caller-owned client through the transport.
- Create one application-scoped runtime. Multiple controllers using the same DataStore/artifact directory can contend for state/files.
- A shared custom `CoroutineScope` is cancelled by `dispose()`; use a dedicated scope if the host scope must survive.

If a problem persists, capture the exact `UpdatePhase`, `UpdateStage`, `UpdateFailure`/reason, HTTP status, asset name, release tag, Android API/device ABI, and Kairn version. Do not include tokens or private release URLs in public issue reports.
