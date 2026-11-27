# Android integration

Kairn's Android adapter downloads and audits an APK, then installs it through `PackageInstaller`. It does not silently bypass Android's unknown-sources policy or installer confirmation UI.

## Dependencies and manifest

Use these published modules for the concrete Android self-update stack:

```kotlin
dependencies {
    implementation("com.raulshma.kairn:kairn-core:0.1.0")
    implementation("com.raulshma.kairn:kairn-android:0.1.0")
    implementation("com.raulshma.kairn:kairn-http-okhttp:0.1.0")
    implementation("com.raulshma.kairn:kairn-source-github:0.1.0")
    implementation("com.raulshma.kairn:kairn-storage-datastore:0.1.0")
}
```

Add `android.permission.INTERNET` in the host application manifest. The `kairn-android` library manifest already contributes:

```xml
<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />
```

It also declares the non-exported `com.raulshma.kairn.android.UpdateStatusReceiver`. Do not duplicate it, make it exported, or replace its action.

Kairn requires Android API 24 and later. Its build uses JVM 17 bytecode and currently compiles against Android SDK 37.

## Demo integration pattern

The repository's `app` module has two real runtime variants:

- The `store` flavor wires `UpdateKit` with GitHub, OkHttp, DataStore, file artifacts, and `AndroidUpdatePlatform`.
- The `fdroid` flavor replaces that stack with `NoopUpdateEngine`; the distribution owns updates.

`StoreKairnRuntime` is an application-context singleton. It:

1. Creates `DataStoreUpdateStorage` and `DataStoreWhatsNewStorage` under `filesDir/kairn-state`.
2. Creates `FileArtifactStore(filesDir/kairn-artifacts, security)`.
3. Shares one `OkHttpHttpTransport` between `GitHubReleaseSource` and `OkHttpArtifactDownloader`.
4. Passes update storage to `GitHubReleaseSource` for conditional metadata caching.
5. Uses the installed package's `versionName` and `versionCode`/`longVersionCode` as `AppVersion`.
6. Persists a UUID under `StorageKeys.INSTALLATION_ID` with a storage transaction.
7. Passes `Build.SUPPORTED_ABIS` to both ABI preference and `UpdateEnvironment`.
8. Uses a stable `validatorTag`, APK-first matching, the device locale, and the default security configuration.
9. Constructs `AndroidUpdatePlatform` without certificate pins and with update ownership disabled.
10. Uses `AndroidUpdatePlatform.resumeInstallPermission()` and `resumeInstall()` from the host's resume path.

The view model collects controller and What's New state in `viewModelScope`, performs a delayed `STARTUP` check only for the non-managed flavor, and sends user actions to the controller. Use [Getting started](getting-started.md#4-android-runtime-pattern) for the complete factory pattern.

Do not copy the demo's sample owner/repository into a production app. Release assets still need names, sizes, and SHA-256 metadata as described below.

## Platform construction

```kotlin
val platform = AndroidUpdatePlatform(
    context = appContext,
    packageName = appContext.packageName,
    pinnedCertificateSha256 = setOf(
        // SHA-256 of the trusted APK signing certificate, not the APK digest.
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
    ),
    requestUpdateOwnership = false,
    artifactStore = artifactStore,
)
```

Use the exact application package ID. The APK's package ID must match it. The optional `artifactStore` is used by `AndroidUpdatePlatform.initialize()` to purge stale artifacts when the platform is used directly. In the normal `UpdateController` flow, the controller performs store cleanup and deletes the stored artifact after successful installation; passing the shared store is still the demo's consistent wiring pattern.

`pinnedCertificateSha256` accepts 64 hexadecimal digits, optionally prefixed with `sha256:`/`SHA256:`. Pins supplement trust in the currently installed signer and signing history. An empty pin set is accepted when the installed app supplies a signing anchor; it is not an independent signing root for a package with no installed signer.

### Update ownership on Android 14+

`requestUpdateOwnership = true` only sets `PackageInstaller.SessionParams.requestUpdateOwnership` on API 34+ and only when the app already holds the signature-gated `android.permission.ENFORCE_UPDATE_OWNERSHIP` permission. An ordinary app cannot obtain that permission by declaring it. Without the grant, installation keeps the normal user-confirmation flow. Leave this false unless the platform and entitlement have been deliberately established.

## Permission and PackageInstaller flow

1. `checkForUpdates()` and `download()` never request installation permission.
2. `install()` rechecks the artifact and calls `canInstall()` before creating a session.
3. If permission is unavailable, the controller enters `UpdatePhase.PermissionRequired`; no session is created.
4. Call `UpdateController.requestInstallPermission()` from a user action while in that phase.
5. `AndroidUpdatePlatform.requestInstallPermission()` opens app-specific unknown-sources settings on API 26+, or security settings on API 24–25.
6. On return to the app, use `platform.resumeInstallPermission()` to inspect the grant and follow the 0.1.0 transition limitation below.
7. Once the controller reaches `ReadyToInstall`, `install()` enters `UpdatePhase.Installing`, writes the APK into a full-install session, and waits for a terminal receiver result.
8. `PendingUserAction` is exposed through `AndroidInstallState` and the controller remains in `Installing`. When a confirmation intent is present, the platform tries to launch it. `platform.resumeInstall()` is an on-resume fallback for that pending UI.

Important 0.1.0 behavior: `AndroidUpdatePlatform.requestInstallPermission()` always opens settings before returning. The controller then rechecks `canInstall()` and moves from `PermissionRequired` to `ReadyToInstall` only if the grant is already present. There is no public grant-only transition from `PermissionRequired` based solely on `resumeInstallPermission()`, and `install()` called directly from `PermissionRequired` is a no-op.

The supported workaround after the user grants access is to invoke the controller's permission request again. On Android this reopens settings, but the immediate recheck moves the controller to `ReadyToInstall`; after the user returns, present the install action. The demo uses this resume/request pattern.

```kotlin
fun onResume(runtime: AndroidKairnRuntime) {
    val phase = runtime.updates.state.value
    runtime.platform.resumeInstall()
    if (phase is UpdatePhase.PermissionRequired && runtime.platform.resumeInstallPermission()) {
        lifecycleScope.launch {
            // 0.1.0: reopens settings, then immediately rechecks the existing grant.
            runtime.updates.requestInstallPermission()
        }
    }
}
```

Do not repeatedly call this from every resume. Re-evaluate the current phase first, and leave it pending when the grant is absent.

`AndroidInstallState` has `Idle`, `Active(sessionId)`, `PendingUserAction(sessionId, confirmationIntent)`, and `Completed(result)`. Terminal statuses map success, user abort/cancellation, timeout, and other installer failures into core `InstallResult`/`UpdateFailure` values.

### Process death

An active `PackageInstaller` session is tracked in the platform instance; status dispatch resolves the current platform through a process-local registry. Kairn 0.1.0 does not enumerate and reattach active sessions after process death. If the process is killed during an installer wait, the system may still complete or leave a session, but the old controller cannot recover its awaited result. After restart, initialize the controller and handle the new state rather than assuming the old coroutine survived.

## Release assets, APKs, and ABI matching

A GitHub package asset must have:

- `PackageFormat.APK`, inferred by the GitHub adapter from its extension.
- A positive byte size reported by GitHub.
- A resolvable SHA-256 digest, either in asset metadata or a supported checksum file.
- A version/tag suitable for the configured comparator.

For ABI-specific releases, use conventional filenames such as:

```text
Kairn-2.0.0-arm64-v8a.apk
Kairn-2.0.0-x86_64.apk
Kairn-2.0.0-universal.apk
```

The matcher lowercases asset names for ABI/universal scoring. It recognizes an ABI as a case-sensitive label or as `-$abi-`/`-$abi.<extension>` in the name. `abiPreference(Build.SUPPORTED_ABIS)` gives earlier device ABIs higher scores; a universal asset receives a smaller fallback bonus. Form factor is recognized through a label such as `phone`.

`supportedAbis = Build.SUPPORTED_ABIS.toList()` also informs custom policies, but the default matcher does **not** unpack the APK and inspect its native libraries. Correct ABI naming/labels are therefore required. Set `supportedFormats = setOf(PackageFormat.APK)` on Android and exclude non-APK assets with matcher globs when useful:

```kotlin
matcher = assetMatcher {
    preferFormat(PackageFormat.APK)
    abiPreference(Build.SUPPORTED_ABIS.toList())
    excludePatterns("*.aab", "*.zip", "*-sources.apk")
}
```

An asset with no positive size is never selected. If all candidates fail format/token/exclusion/size rules, the default policy reports `UpToDate` rather than a distinct “no compatible asset” state. A manual custom policy can produce a more specific UI if required.

## Version and signing audit

Before installation, `AndroidUpdatePlatform.audit` verifies:

1. The release contains the stored asset and its format is APK.
2. The stored artifact belongs to that release.
3. Exact size and SHA-256 still match the release metadata.
4. The file on disk is rehashed.
5. The archive package ID equals `packageName`.
6. The archive's `longVersionCode` is strictly greater than the installed app's version code.
7. The APK has valid signing certificates.
8. Candidate signing certificates match an installed current/history certificate or a configured pin. A single-signer rotation is also accepted when its history is rooted at an installed signer or pin; multi-signer candidates must match every current signer.

A valid SHA-256 file protects the downloaded bytes but does not establish who signed the APK. Android's signing audit protects continuity with the installed package. Configure certificate pins when your release process needs an independent signing anchor.

The GitHub adapter does not provide Android `versionCode` from the release tag. Core selection normally compares release tags to `AppVersion`; the Android platform separately compares the APK's archive version code with the installed package. Increment both your release tag and APK `versionCode`. If you require version-code-based selection, supply a custom `ReleaseSource` that populates the code.

Installation copies and rehashes the APK again while writing it into the package-installer session. Success deletes the stored artifact and clears the verified artifact; controller state returns to `Idle`.

## Compose UI

`kairn-ui-compose` provides `UpdateOverlay`, `UpdateSettingsRow`, and `WhatsNewDialog` in package `com.raulshma.kairn.ui.update`.

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raulshma.kairn.core.UpdatePhase
import com.raulshma.kairn.ui.update.UpdateOverlay
import kotlinx.coroutines.launch

@Composable
fun KairnUpdateUi(runtime: AndroidKairnRuntime) {
    val updates = runtime.updates
    val phase by updates.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var visible by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(phase) {
        if (phase is UpdatePhase.Available || phase is UpdatePhase.PermissionRequired) {
            visible = true
        }
    }

    UpdateOverlay(
        phase = phase,
        visible = visible,
        onDismiss = { visible = false },
        onCheck = { scope.launch { updates.checkForUpdates() } },
        onDownload = { release -> scope.launch { updates.download(release) } },
        onInstall = { scope.launch { updates.install() } },
        onRequestPermission = { scope.launch { updates.requestInstallPermission() } },
        onRetry = { scope.launch { updates.retry() } },
        onCancel = { scope.launch { updates.cancel() } },
        onSnooze = { release -> scope.launch { updates.snooze(release) } },
        onSkip = { release -> scope.launch { updates.skip(release) } },
    )
}
```

The overlay adapts between dialog and bottom-sheet presentation. Mandatory releases and locked phases remove dismissal/actions according to their presentation state. This is UI policy, not a security boundary: a host can always hide the composable. Enforce required-update behavior in the controller/custom policy and in the host's product policy.

The overlay does not render remote Markdown by default. Supply the optional `releaseNotes` composable if you want release-body presentation, and sanitize any custom rich-text renderer. The What's New parser is the shipped plain-text/sanitizing path.

`WhatsNewDialog` uses host callbacks for actions and acknowledges the shown bundle through `onMarkSeen`. Do not show both update and What's New modals at once; the demo coordinates their visibility.

## Distribution-managed builds

For F-Droid, an enterprise store, or another channel that owns installation, use `kairn-noop` and avoid shipping update network/permission adapters for that flavor:

```kotlin
val updates = NoopUpdateEngine.create(
    currentVersion = currentVersion,
    storage = storage,
)
```

The state is `UpdatePhase.Disabled(DisabledReason.DISTRIBUTION_MANAGED)`. Checks, downloads, and installation return without network or installer calls. What's New can still use bundled or otherwise available release content, but should not assume a store-managed build can fetch GitHub metadata.

Do not route store-managed builds through the self-install permission flow. Keep release-specific URL allowlists and GitHub tokens out of consumers that do not need them.
