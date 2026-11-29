# Getting started

This guide builds a working `UpdateKit` runtime for JVM or Android. Start with the [registry and authentication setup](../README.md#add-github-packages), then choose the adapters for the target.

## 1. Choose a dependency set

| Concern | Required module/implementation |
| --- | --- |
| Controller, models, policy, ports | `kairn-core` |
| Release metadata | `kairn-source-github` with `GitHubReleaseSource`, or a custom `ReleaseSource` |
| HTTP | `kairn-http-okhttp` with `OkHttpHttpTransport`, or a custom `HttpTransport` |
| Update persistence | `kairn-storage-datastore` with `DataStoreUpdateStorage`, or a custom `UpdateStorage` |
| Artifact download and storage | `kairn-http-okhttp` with `OkHttpArtifactDownloader` and `FileArtifactStore`, or custom implementations |
| Audit and installation | `kairn-android` on Android; a host implementation of `UpdatePlatform` on JVM |
| Distribution-managed build | `kairn-noop` replaces the network/install stack |
| What's New | `kairn-whatsnew` plus `WhatsNewStorage`; DataStore adapter is in `kairn-storage-datastore` |
| Compose presentation | `kairn-ui-compose`, Android only |
| Tests | `kairn-testing` in test source sets |

The concrete GitHub/OkHttp/DataStore adapters are implemented for JVM and Android. Do not put them in shared native source sets. Kairn 0.2.0 publishes no Kotlin/Native targets.

For Android, use the dependency set in the [README](../README.md#android-application) and add this permission to the application manifest:

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
</manifest>
```

`kairn-android` merges `REQUEST_INSTALL_PACKAGES` and `UpdateStatusReceiver` into the host app. Do not mark that receiver exported.

## 2. Satisfy every required builder input

`UpdateKit.create { ... }` returns one `UpdateController`. The following inputs are required even when a distribution-managed controller later does nothing:

| Builder input | Contract |
| --- | --- |
| `currentVersion` | `AppVersion` for the running build |
| `installationId` | Stable, app-specific identifier used by rollout selection |
| `source` | `ReleaseSource` that returns `ReleaseInfo` values |
| `http` | `HttpTransport` used by metadata/download adapters |
| `storage` | `UpdateStorage` with atomic `transaction` support |
| `platform` | `UpdatePlatform` for audit, permission, and installation |
| `downloader` | `ArtifactDownloader` that returns a committed `StoredArtifact` |
| `artifactStore` | Required at `build()`; normally the same store passed to the downloader |

Use one `SecurityConfig` instance to derive the transport limit, source limits, downloader limit, and artifact-store limits. Otherwise the components can enforce different ceilings.

The default URL validator is `HttpsHostValidator(security.allowedDownloadHosts)`. A GitHub transport must also permit `api.github.com`; the default security host set already does. For a custom GitHub Enterprise API, update both `GitHubReleaseConfig.allowedApiHosts` and the transport validator. See [Security](security.md).

## 3. JVM runtime pattern

Kairn deliberately does not choose how a JVM application installs a package. Supply an `UpdatePlatform` whose `audit` verifies the host package format, identity, version rules, and signature/trust policy, and whose `install` launches the host installer.

The following pattern uses the shipped GitHub, OkHttp, DataStore, and file-store adapters. Replace the owner, repository, and app directory with your values.

```kotlin
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.HttpsHostValidator
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.StorageKeys
import com.raulshma.kairn.core.UpdateController
import com.raulshma.kairn.core.UpdateKit
import com.raulshma.kairn.core.UpdatePlatform
import com.raulshma.kairn.http.okhttp.FileArtifactStore
import com.raulshma.kairn.http.okhttp.OkHttpArtifactDownloader
import com.raulshma.kairn.http.okhttp.OkHttpHttpTransport
import com.raulshma.kairn.source.github.GitHubReleaseSource
import com.raulshma.kairn.storage.datastore.DataStoreUpdateStorage
import java.io.Closeable
import java.io.File
import java.util.UUID

class JvmKairnRuntime(
    val updates: UpdateController,
    private val http: OkHttpHttpTransport,
) : Closeable {
    override fun close() {
        updates.dispose()
        http.close()
    }
}

suspend fun createJvmKairnRuntime(
    currentVersion: AppVersion,
    appDataDirectory: File,
    platform: UpdatePlatform,
): JvmKairnRuntime {
    val stateDirectory = File(appDataDirectory, "kairn-state")
    val artifactDirectory = File(appDataDirectory, "kairn-artifacts")
    val storage = DataStoreUpdateStorage.create(stateDirectory)
    val security = SecurityConfig()
    val validator = HttpsHostValidator(security.allowedDownloadHosts)
    val http = OkHttpHttpTransport(
        validator = validator,
        maxMetadataBytes = security.maxMetadataBytes,
    )
    val source = GitHubReleaseSource(
        owner = "your-org",
        repository = "your-app-releases",
        http = http,
        security = security,
        storage = storage,
    )
    val artifactStore = FileArtifactStore(artifactDirectory, security)
    val downloader = OkHttpArtifactDownloader(http, artifactStore, security)
    val installationId = storage.read()[StorageKeys.INSTALLATION_ID] ?: run {
        val generated = UUID.randomUUID().toString()
        storage.transaction { snapshot ->
            val existing = snapshot[StorageKeys.INSTALLATION_ID]
            val id = existing ?: generated
            snapshot.with(StorageKeys.INSTALLATION_ID, id) to id
        }
    }

    val updates = UpdateKit.create {
        this.currentVersion = currentVersion
        installationId = installationId
        this.source = source
        this.http = http
        this.storage = storage
        this.platform = platform
        this.downloader = downloader
        this.artifactStore = artifactStore
        this.security = security
        this.urlValidator = validator
        this.validatorTag = "my-jvm-app-github-v1"
    }
    return JvmKairnRuntime(updates, http)
}
```

`appDataDirectory` should be private to the application user. Preserve `installationId` across launches so rollout assignment remains stable. Reinstalling or clearing app data creates a new identity.

`OkHttpHttpTransport` constructed without a caller-owned `OkHttpClient` owns that client; close it when the runtime is destroyed. If you supply a client, the transport does not close it.

## 4. Android runtime pattern

This follows the demo's `store` integration: installed package metadata supplies the current version, `Build.SUPPORTED_ABIS` drives asset preference, state and artifacts live under `filesDir`, and GitHub metadata is cached in update storage.

```kotlin
import android.content.Context
import android.os.Build
import com.raulshma.kairn.android.AndroidUpdatePlatform
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.HttpsHostValidator
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.StorageKeys
import com.raulshma.kairn.core.UpdateController
import com.raulshma.kairn.core.UpdateKit
import com.raulshma.kairn.core.assetMatcher
import com.raulshma.kairn.http.okhttp.FileArtifactStore
import com.raulshma.kairn.http.okhttp.OkHttpArtifactDownloader
import com.raulshma.kairn.http.okhttp.OkHttpHttpTransport
import com.raulshma.kairn.source.github.GitHubReleaseSource
import com.raulshma.kairn.storage.datastore.DataStoreUpdateStorage
import java.io.Closeable
import java.io.File
import java.util.UUID

class AndroidKairnRuntime(
    val updates: UpdateController,
    val platform: AndroidUpdatePlatform,
    private val http: OkHttpHttpTransport,
) : Closeable {
    override fun close() {
        updates.dispose()
        http.close()
    }
}

suspend fun createAndroidKairnRuntime(
    context: Context,
    owner: String,
    repository: String,
): AndroidKairnRuntime {
    val appContext = context.applicationContext
    val stateDirectory = File(appContext.filesDir, "kairn-state")
    val artifactDirectory = File(appContext.filesDir, "kairn-artifacts")
    val storage = DataStoreUpdateStorage.create(stateDirectory)
    val security = SecurityConfig()
    val validator = HttpsHostValidator(security.allowedDownloadHosts)
    val http = OkHttpHttpTransport(validator, security.maxMetadataBytes)
    val source = GitHubReleaseSource(
        owner = owner,
        repository = repository,
        http = http,
        security = security,
        storage = storage,
    )
    val artifactStore = FileArtifactStore(artifactDirectory, security)
    val downloader = OkHttpArtifactDownloader(http, artifactStore, security)
    val platform = AndroidUpdatePlatform(
        context = appContext,
        packageName = appContext.packageName,
        artifactStore = artifactStore,
    )

    val installed = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
    val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        installed.longVersionCode
    } else {
        installed.versionCode.toLong()
    }
    val currentVersion = AppVersion.parse(
        installed.versionName ?: versionCode.toString(),
        versionCode,
    )
    val installationId = storage.read()[StorageKeys.INSTALLATION_ID] ?: run {
        val generated = UUID.randomUUID().toString()
        storage.transaction { snapshot ->
            val existing = snapshot[StorageKeys.INSTALLATION_ID]
            val id = existing ?: generated
            snapshot.with(StorageKeys.INSTALLATION_ID, id) to id
        }
    }

    val updates = UpdateKit.create {
        this.currentVersion = currentVersion
        this.versionCode = versionCode
        installationId = installationId
        this.source = source
        this.http = http
        this.storage = storage
        this.platform = platform
        this.downloader = downloader
        this.artifactStore = artifactStore
        this.security = security
        this.urlValidator = validator
        this.validatorTag = "my-android-app-github-v1"
        this.matcher = assetMatcher {
            preferFormat(PackageFormat.APK)
            abiPreference(Build.SUPPORTED_ABIS.toList())
        }
        supportedAbis = Build.SUPPORTED_ABIS.toList()
        locale = appContext.resources.configuration.locales[0].toLanguageTag()
    }
    return AndroidKairnRuntime(updates, platform, http)
}
```

Create this runtime once per application process, not once per composable or screen. The factory is `suspend` so installation-ID persistence does not need `runBlocking`.

See [Android integration](android.md) for APK/ABI naming, signing pins, package-installer resume handling, Compose usage, and F-Droid/distribution-managed builds.

## 5. Initialize, check, download, and install

Call `initialize()` before the first check. It restores the last successful check time and, when present, revalidates and audits a completed pending artifact. A valid artifact becomes `ReadyToInstall` without downloading again.

```kotlin
import com.raulshma.kairn.core.CheckTrigger
import com.raulshma.kairn.core.UpdatePhase

suspend fun startUpdateFlow(updates: UpdateController) {
    updates.initialize()
    updates.checkForUpdates(CheckTrigger.STARTUP)

    val available = updates.state.value as? UpdatePhase.Available ?: return
    // Start only after your UI or policy decides that the user requested it.
    updates.download(available.release)
}
```

The normal transitions are:

```text
Idle/Disabled -> Checking -> UpToDate
                           -> Available -> Downloading -> Verifying
                                                        -> ReadyToInstall
                                                        -> PermissionRequired
                             ReadyToInstall -> Installing -> Idle
Any active stage -> Failed(stage, retryable, release?)
```

`initialize()` can go directly from `Idle` to `ReadyToInstall` after pending-artifact validation. Installation is never started by `checkForUpdates()` or `download()`.

### Permission and installation

On Android, `install()` first calls `canInstall()`. If unknown-sources installation is unavailable, it emits `PermissionRequired` without starting the installer. Request permission, let the user return to the app, and re-evaluate as described in [Android integration](android.md#permission-and-packageinstaller-flow). Then call `install()` only from `ReadyToInstall` or a retryable install/permission failure.

On JVM, the host `UpdatePlatform` defines the equivalent permission and installer behavior.

## 6. Collect state with the UI lifecycle

The controller exposes a hot `StateFlow`; collection always starts with the current value.

```kotlin
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.raulshma.kairn.core.UpdatePhase

@Composable
fun UpdateStatus(updates: UpdateController) {
    val phase: UpdatePhase by updates.state.collectAsStateWithLifecycle()
    // Render phase; do not start downloads or installation during collection.
}
```

`collectAsStateWithLifecycle` comes from AndroidX Lifecycle, not from `kairn-core`. Add the appropriate lifecycle-runtime-compose dependency in an Android/Compose host.

For non-Compose consumers:

```kotlin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun CoroutineScope.observeUpdates(updates: UpdateController) {
    launch {
        updates.state.collect { phase ->
            // Update host state or send phase to a presenter.
        }
    }
}
```

Handle every `UpdatePhase` subtype. `Downloading.progress` contains bytes, rate, ETA, and `resumed`; `Failed` contains the typed failure, stage, retryability, and optional release. The supplied Compose components already map these phases; see [Android integration](android.md#compose-ui).

## 7. Retry, cancel, skip, and snooze

- `retry()` is stage-aware: checks use a manual check, download/verification failures download again, and permission/install failures call `install()` again.
- `Failed.retryable` marks thrown `NetworkUnavailable`, `Timeout`, `HttpError`, and `RateLimited` failures. Platform failures returned as `InstallResult.Failure`, including Android installer timeouts, are not automatically marked retryable. Other failures can still be addressed and retried explicitly after their cause is fixed.
- `cancel()` cancels the active download and emits `Idle`; it does not cancel an in-flight check or install. The OkHttp downloader keeps a durable partial after cancellation so a later matching download can resume.
- `snooze(release)` suppresses that normalized version until the configured or supplied duration expires. It does not suppress a newer version.
- `skip(release)` persistently suppresses that normalized version. Mandatory updates ignore both skip and snooze.
- `dispose()` permanently cancels the controller's scope. Do not use it merely because a screen stopped being visible.

The default snooze duration is three days. Manual checks bypass the twelve-hour check interval. Full behavior is in [Configuration](configuration.md).

## 8. Add What's New

`WhatsNewController` is independent of the update installer. Use `DataStoreWhatsNewStorage` on JVM/Android or `InMemoryWhatsNewStorage` for tests:

```kotlin
import com.raulshma.kairn.whatsnew.InMemoryWhatsNewStorage
import com.raulshma.kairn.whatsnew.MinimumSignificance
import com.raulshma.kairn.whatsnew.WhatsNewConfig
import com.raulshma.kairn.whatsnew.WhatsNewController

val whatsNewStorage = InMemoryWhatsNewStorage()
val whatsNew = WhatsNewController(
    storage = whatsNewStorage,
    config = WhatsNewConfig(minimumSignificance = MinimumSignificance.MINOR),
)
```

Call `initialize()`, then `refresh(currentVersion, releases, locale)`. Present `state.pending`; acknowledge the exact presented bundle with `markSeen(bundle)` or `dismiss(bundle)`. Refresh itself does not acknowledge presentable content. See [What's New behavior](configuration.md#whats-new).

## 9. Dispose the runtime

Own the runtime for the application/process lifetime and close it once when that owner is permanently destroyed:

```kotlin
runtime.close() // cancels UpdateController scope, then closes the owned OkHttp client
```

If you pass a shared `CoroutineScope` to `UpdateKitBuilder.scope`, remember that `dispose()` cancels that scope. Prefer a dedicated controller scope when the host scope must outlive the update runtime.

For a distribution-managed Android flavor, use `NoopUpdateEngine.create(currentVersion, storage)` instead of constructing network or install adapters. Its initial state is `UpdatePhase.Disabled(DISTRIBUTION_MANAGED)` and update operations do not touch the supplied ports.
