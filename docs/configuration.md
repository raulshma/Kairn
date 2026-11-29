# Configuration and behavior

This reference covers `UpdateKitBuilder`, default update policy, lifecycle phases/failures, adapter limits, What's New, and testing helpers. Start with [Getting started](getting-started.md) for a complete runtime.

## UpdateKitBuilder

All fields are in `com.raulshma.kairn.core`. “Required” means `build()` fails if the input is absent or invalid.

| Field | Type | Default | Required / effect |
| --- | --- | --- | --- |
| `currentVersion` | `AppVersion` | None | Required. Running version used for comparison and environment. |
| `versionCode` | `Long?` | `null` | Optional override for `currentVersion.code`; falls back to its existing code. |
| `installationId` | `String` | None | Required. Stable identity used for deterministic rollout. Generate and persist it once. |
| `source` | `ReleaseSource` | None | Required. Fetch implementation, called with the configured channel. |
| `http` | `HttpTransport` | None | Required configuration port; concrete source/download adapters perform their own calls through it. |
| `storage` | `UpdateStorage` | None | Required. Must implement atomic transactions for check/skip/snooze persistence. |
| `platform` | `UpdatePlatform` | None | Required. Audit, permission, and installation implementation. |
| `downloader` | `ArtifactDownloader` | None | Required. Produces a committed `StoredArtifact` and reports progress. |
| `artifactStore` | `ArtifactStore?` | `null` | Required by `build()` despite the nullable builder type. Normally the downloader's store. |
| `clock` | `Clock` | System clock | Optional. Controls controller checks/snoozes; inject the same clock into a source when deterministic behavior matters. |
| `policy` | `UpdatePolicy?` | `null` | Optional. `null` creates `DefaultUpdatePolicy(matcher)`. |
| `policyConfig` | `PolicyConfig` | `PolicyConfig()` | Optional. Channel, cadence, snooze, and comparator configuration. |
| `matcher` | `AssetMatcher` | Default builder | Optional. Selects a compatible release asset. |
| `security` | `SecurityConfig` | `SecurityConfig()` | Optional. Limits and allowed hosts; pass it consistently to adapters. |
| `urlValidator` | `UrlValidator?` | `HttpsHostValidator(security.allowedDownloadHosts)` | Optional override used by download requests. |
| `validatorTag` | `String` | `"kairn-default"` | Optional nonblank store validation tag. Keep stable for one matching convention. |
| `supportedFormats` | `Set<PackageFormat>` | `{APK}` | Optional environment filter. Also configure matcher and platform for other formats. |
| `supportedAbis` | `List<String>` | `emptyList()` | Optional environment ABI list. Set matcher ABI preference separately or use its environment fallback. |
| `formFactor` | `FormFactor` | `PHONE` | Optional label-matching environment value. |
| `locale` | `String` | `"en"` | Optional environment locale for custom policies/matching. What's New receives locale separately in `refresh`. |
| `disabledReason` | `DisabledReason?` | `null` | Optional. Non-null starts disabled; all controller operations return without touching ports. |
| `scope` | `CoroutineScope` | `SupervisorJob() + Dispatchers.Default` | Optional. Controller operations use it; `dispose()` cancels it. |

`AppVersion.parse(value, versionCode)` trims the value, removes one leading `v`/`V`, accepts SemVer or CalVer syntax, and rejects a negative code. `VersionComparators.SemVer` handles both accepted forms numerically; `VersionComparators.CalVer` requires a 2–4 component numeric version beginning with a four-digit year. Build metadata does not affect ordering, and a release sorts after its prereleases.

```kotlin
val updates = UpdateKit.create {
    currentVersion = AppVersion.parse(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
    installationId = persistedInstallationId
    source = releaseSource
    http = sharedHttp
    storage = updateStorage
    platform = updatePlatform
    downloader = artifactDownloader
    artifactStore = sharedArtifactStore // required
    policyConfig = PolicyConfig(
        channel = ReleaseChannel.STABLE,
        minCheckInterval = 12.hours,
        snoozeDuration = 3.days,
        versionComparator = VersionComparators.SemVer,
        useVersionCode = false,
    )
    security = sharedSecurity
    urlValidator = HttpsHostValidator(sharedSecurity.allowedDownloadHosts)
    validatorTag = "my-app-github-v1"
    supportedAbis = Build.SUPPORTED_ABIS.toList()
    formFactor = FormFactor.PHONE
    locale = "en"
}
```

Use `NoopUpdateEngine.create(...)` rather than setting `disabledReason` on a fully wired runtime for distribution-managed builds.

## SecurityConfig

| Field | Default | Constraint |
| --- | --- | --- |
| `maxMetadataBytes` | 2 MiB | 1 byte to 10 MiB |
| `maxArtifactBytes` | 512 MiB | Greater than zero |
| `storageMargin` | 2.5 | Finite and at least 1.0 in file/download adapters; `SecurityConfig` itself checks at least 1.0 |
| `allowedDownloadHosts` | GitHub API/site and two asset hosts | Exact host set; no wildcard/subdomain expansion |

See [Security](security.md) for transport and storage guarantees. Changing a security limit in only the builder does not retune separately constructed adapters; pass the same `SecurityConfig` to each.

## PolicyConfig

| Field | Default | Behavior |
| --- | --- | --- |
| `channel` | `STABLE` | Passed to `ReleaseSource.fetch`; influences default channel matching and GitHub endpoint selection. `ALL` includes every release. |
| `channelPattern` | `null` | Legacy shorthand: regex tested with `containsMatchIn` against the normalized version, overriding the default rule. |
| `channelSelectors` | `emptyMap()` | Per-channel `ChannelSelector` rules; take precedence over `channelPattern`. |
| `channelFilter` | `null` | `ChannelFilter` lambda evaluated before every other rule; full programmatic control. |
| `minCheckInterval` | 12 hours | Suppresses non-manual checks after a successful check. `MANUAL` bypasses it. |
| `snoozeDuration` | 3 days | Used by `snooze(release)` when no duration argument is supplied. |
| `versionComparator` | `VersionComparators.SemVer` | Orders candidate releases and minimum-supported versions. |
| `useVersionCode` | `false` | When true, uses `VersionComparators.VersionCode`; both versions must have codes. |

### Default policy selection

`DefaultUpdatePolicy`:

1. Returns `Suppressed` for non-manual checks inside the cadence window.
2. Keeps versions newer than the running version under the configured comparator.
3. Applies channel matching.
4. Applies deterministic rollout.
5. Sorts candidates newest first.
6. Selects the first release with a compatible asset.
7. Applies minimum-supported-version/deadline/mandatory rules.
8. Applies snooze and skip only to non-mandatory releases.
9. Returns `Available`, or `UpToDate` when no candidate survives.

The controller also checks cadence before calling a custom policy, so the default policy's cadence check is a second defensive layer.

### Channels

Without an override:

- `STABLE` excludes prereleases.
- `BETA` accepts stable releases and prereleases whose normalized version contains `beta`.
- `ALPHA` accepts stable releases and prereleases containing `beta` or `alpha`.
- `ALL` accepts every release, including prereleases with plain tags such as `v0.0.4`.

The GitHub source uses `/releases/latest` for stable and paginated `/releases` for every other channel, then filters drafts. Invalid regexes fail at configuration time. Prefer a deliberate channel per runtime rather than changing it dynamically during an active check.

### Customizing what a channel includes

`ChannelSelector` combines every signal you set with AND. Leave a signal null to ignore it:

```kotlin
PolicyConfig(
  channel = ReleaseChannel.ALPHA,
  channelSelectors = mapOf(
    ReleaseChannel.ALPHA to ChannelSelector(
      includePrereleases = true,       // GitHub prerelease flag
      tagPattern = "^v",               // tag naming
      versionPattern = "^0\\.",        // normalized version naming
      releaseNamePattern = "Nightly",  // human-readable GitHub release name
      assetNamePattern = "arm64",      // at least one matching asset
    ),
  ),
  // Or take complete control; this runs before every declarative rule:
  channelFilter = ChannelFilter { release, channel -> release.prerelease && channel == ReleaseChannel.ALPHA },
)
```

`GitHubReleaseConfig` accepts the same `channelSelectors` and `channelFilter`, plus the legacy
`channelPattern`, so the source and the policy can agree on what a channel means. Keep both in
sync when using a custom rule: the source decides which releases are fetched, and the policy
decides which of those are eligible for update.

### Rollout and mandatory updates

`ReleaseInfo.rolloutPercentage` defaults to 100 and is clamped to 0–100. Assignment uses FNV-1a over `"$installationId:${release.version.normalized}"`, modulo 100. Keep the installation ID stable or rollout membership will change.

A release is mandatory when any of these is true:

- `release.mandatory`
- The running version is below `release.minSupportedVersion`
- `release.mandatoryDeadline` has been reached

Mandatory releases ignore snooze/skip and produce `UpdateUrgency.MANDATORY`, `canSkip = false`. Ordinary default-policy releases produce `RECOMMENDED`. `OPTIONAL` exists for custom policies.

The GitHub adapter leaves rollout, mandatory, minimum-supported, deadline, and version code at their defaults; GitHub release flags/tags do not populate those fields. Use a custom `ReleaseSource` for rollout or mandatory policy.

### Custom policy

A custom `UpdatePolicy` receives `PolicyInput` with environment, releases, config, trigger, timestamps, last successful check, skipped versions, and snooze state. Return `PolicyDecision.UpToDate`, `Suppressed`, or `Available(release, asset, urgency, canSkip)`.

```kotlin
val matcher = assetMatcher { preferFormat(PackageFormat.APK) }
val policy = UpdatePolicy { input ->
    val candidate = input.releases
        .filter { input.config.versionComparator.compare(it.version, input.environment.currentVersion) > 0 }
        .maxByOrNull { it.version }
    val release = candidate ?: return@UpdatePolicy PolicyDecision.UpToDate
    val asset = matcher.select(release.assets, input.environment)
        ?: return@UpdatePolicy PolicyDecision.UpToDate
    PolicyDecision.Available(
        release = release,
        asset = asset,
        urgency = UpdateUrgency.RECOMMENDED,
        canSkip = true,
    )
}
```

Pass both `policy` and `matcher` if download reselection should use the same rules. A custom policy is responsible for any channel/rollout/snooze/skip behavior it wants beyond the controller's cadence precheck.

## AssetMatcher

Create one with `AssetMatcher.Builder().build()` or:

```kotlin
val matcher = assetMatcher {
    preferFormat(PackageFormat.APK)
    requireTokenIf("mandatory-build") { environment -> environment.formFactor == FormFactor.TV }
    abiPreference(listOf("arm64-v8a", "armeabi-v7a"))
    excludePatterns("*.aab", "*-debug.apk")
    fallbackUniversal(true)
}
```

Builder methods:

- `preferFormat(format)`: moves the format to the front of the preference list. Default is APK.
- `requireTokenIf(token, predicate)`: when the predicate is true, requires the exact, case-sensitive token in `ReleaseAsset.labels`.
- `abiPreference(abis)`: supplies ordered ABI preferences; otherwise `UpdateEnvironment.supportedAbis` is used.
- `excludePatterns(vararg patterns)`: glob-style `*`/`?` exclusions over the full asset name.
- `fallbackUniversal(enabled)`: enables/disables the smaller universal-asset score bonus; default true.
- `build()`: creates the matcher.

Scoring prioritizes an ABI match (`500 - index`), then format preference, form-factor label (`40`), and universal fallback (`20`). Universal is detected from the exact `universal` label or a case-insensitive `universal` filename substring. ABI names are matched against labels or `-$abi-`/`-$abi.<extension>` filename forms. Assets must have a positive size; zero/negative sizes score out.

If every release is filtered or has no compatible asset, default policy reports `UpToDate`. Direct `download(release)` can emit `NoCompatibleAsset` when reselection fails.

## Check, download, and install state

| Phase | Meaning / next action |
| --- | --- |
| `Disabled(reason)` | Controller is inert. No network, storage, or platform operations occur. |
| `Idle(lastCheckedAt?)` | Restored/current idle state. Check manually or according to host policy. |
| `Checking(trigger)` | Metadata fetch/policy evaluation is active. |
| `UpToDate(current, checkedAt)` | Successful check found no usable newer candidate. |
| `Available(release, asset, urgency, canSkip)` | User/policy may download, snooze, or skip. |
| `Downloading(release, asset, progress)` | Download progress; UI updates are throttled to roughly 100 ms or 1%. |
| `Verifying(release, asset, stage)` | Core emits SIZE then DIGEST; platform audit follows without emitting its internal stages. |
| `PermissionRequired(release, artifact, permission)` | Verified artifact is retained; request/await installation permission. |
| `ReadyToInstall(release, artifact)` | Verified and audited artifact can be installed. |
| `Installing(release, sessionId?)` | Platform installer is active. Android session IDs are exposed by `AndroidInstallState`, not populated by core here. |
| `Failed(failure, stage, retryable, release?)` | Typed failure; inspect stage and cause before retrying. |

`initialize()` restores `Idle` with the last successful check, cleans old artifacts, and can restore one valid completed artifact directly to `ReadyToInstall`. Invalid pending artifacts are deleted and initialization fails at `VERIFY`; because that failure may have no release, use a fresh check/download rather than `retry()` alone.

Successful `UpToDate` and `Available` checks persist `LAST_SUCCESSFUL_CHECK`. Failed checks do not advance cadence. Concurrent checks are coalesced onto one in-flight job; the first caller's trigger is used.

Checks, downloads, initialization, and installation share an operation mutex. Permission requests, snooze, and skip do not take that mutex. Download progress can still update state while the download operation owns the mutex.

### Download progress

`DownloadProgress` contains `bytesRead`, `totalBytes`, `bytesPerSecond`, nullable `etaSeconds`, and `resumed`. `fraction` is clamped to 0–1 and is zero when total size is unknown. Kairn requires positive known release sizes for the concrete downloader.

## Failures and retryability

`UpdateFailure` values:

| Failure | Meaning | `retryable` |
| --- | --- | ---: |
| `NetworkUnavailable` | I/O/TLS/network failure | Yes |
| `Timeout` | Socket/interruption timeout or installer timeout | Yes when thrown; see note |
| `HttpError(statusCode)` | Non-success HTTP response | Yes |
| `RateLimited(retryAfter)` | 429 or rate-exhausted 403 | Yes |
| `NoCompatibleAsset(release)` | No asset passed current matching | No |
| `InsufficientStorage(requiredBytes, availableBytes)` | Free space below margin-adjusted requirement | No |
| `VerificationFailed(reason)` | URL/digest/size/package/version/signature check failed | No |
| `InstallCancelledByUser` | User aborted PackageInstaller | No |
| `InstallError(platformCode, platformMessage?)` | Platform installer failure | No |
| `InvalidConfiguration(detail)` | Invalid builder/adapter/release configuration | No |
| `StorageError(detail)` | Local storage failure | No |
| `UnknownError(detail?)` | Unclassified throwable | No |

`Failed.retryable` is set by the controller's exception path. A failure returned by a platform as `InstallResult.Failure` is passed through with `retryable = false`, including Android's mapped installer `Timeout`. Thus `Timeout` can be retryable during check/download but non-retryable when reported by the installer. The flag describes immediate retry suitability, not whether the host may ever retry; free space, permission, metadata, or signing problems can be fixed and retried explicitly.

### retry, cancel, snooze, skip

- `retry()` on `CHECK` performs a manual check, bypassing cadence.
- `retry()` on `DOWNLOAD` or `VERIFY` downloads the failed release again.
- `retry()` on `PERMISSION` or `INSTALL` calls `install()` again with the retained verified artifact. It does not reopen permission settings.
- `cancel()` cancels only the active download and sets `Idle`; it does not cancel an in-flight check or installation. A resumable partial may remain.
- `snooze(release, duration)` stores one normalized version and an expiry, then sets `Idle`. Snoozing another version replaces the previous snooze. Expired snoozes no longer suppress.
- `skip(release)` adds the normalized version to a persistent set and sets `Idle`. There is no public unskip API; migration/edited storage is required to clear one.
- `dispose()` cancels the controller scope permanently. If the scope was shared with other work, that work is cancelled too.

## Adapter configuration

### OkHttpHttpTransport

```kotlin
OkHttpHttpTransport(
    validator = validator,
    maxMetadataBytes = security.maxMetadataBytes, // default 2 MiB
    maxRedirects = 5,                             // valid 0..5
)
```

An overload accepts a caller-owned `OkHttpClient`. The transport clones it with redirects disabled; it does not close the supplied client. A transport created without a client owns and closes its internally created client.

GET and HEAD are the only supported methods. Redirects and bodies are bounded. 429 and rate-exhausted 403 responses become `RateLimited`, using `Retry-After` or GitHub reset information when available.

### OkHttpArtifactDownloader

```kotlin
OkHttpArtifactDownloader(
    http = sharedHttp,
    store = artifactStore,
    maxArtifactBytes = security.maxArtifactBytes, // default 512 MiB
    storageMargin = security.storageMargin,       // default 2.5
)
```

The `SecurityConfig` overload supplies both limits. Resume uses only safe ETags and validated 206 ranges. If a resumed request returns 200, the downloader restarts from zero. Cancellation, network/timeout/rate-limit, HTTP 408, and 5xx responses retain durable partials; integrity/size errors abort them.

### FileArtifactStore

```kotlin
FileArtifactStore(
    directory = privateArtifactDirectory,
    storageMargin = security.storageMargin,       // default 2.5
    maxArtifactBytes = security.maxArtifactBytes,  // default 512 MiB
    maxSidecarBytes = 1L * 1024 * 1024,             // default 1 MiB
)
```

The `SecurityConfig` constructor supplies margin and artifact limit. The directory is canonicalized, created if needed, and restricted to owner access. `maxSidecarBytes` must be positive. `validatorTag` must be nonblank when beginning a session.

### GitHubReleaseConfig

```kotlin
GitHubReleaseConfig(
    apiBaseUrl = "https://api.github.com",
    allowedApiHosts = setOf("api.github.com"),
    perPage = 100,
    maxPages = 10,
    userAgent = "Kairn-Update",
    accessToken = null,
)
```

`perPage` is 1–100; `maxPages` is 1–20. API hosts must be nonblank hostnames without `/` or `@`. User agent and token must be nonblank and contain no CR/LF. Owner and repository constructor arguments must each be one safe path segment.

Stable fetches use latest-release; beta/alpha use paginated release listing. A 404 returns no releases. ETag/Last-Modified caching is enabled by passing `storage` or a `GitHubMetadataCache`; there is no stale-on-network-error fallback. An unusable 304 without a usable cache fails as `NetworkUnavailable`.

### DataStore adapters

- `DataStoreUpdateStorage.create(directory)` / `create(directory, scope)` uses `kairn-update-storage.preferences_pb`.
- `DataStoreWhatsNewStorage.create(directory)` / `create(directory, scope)` uses a separate `kairn-whatsnew-storage.preferences_pb`.

Use private directories and one DataStore instance per file. Update storage treats values as strings and replaces complete snapshots. Core's `WHATS_NEW_SEEN`/`WHATS_NEW_CACHE` constants are not the What's New adapter's storage format; use `WhatsNewStorage` for that feature.

## What's New

`WhatsNewConfig` defaults:

| Field | Default |
| --- | --- |
| `minimumSignificance` | `MINOR` |
| `curated` | Empty list |
| `bundled` | Empty list |
| `actions` | Empty map |
| `includePrereleases` | `false` |
| `silentFirstInstall` | `true` |

Significance ranks are `PRERELEASE`, `PATCH`, `MINOR`, `MAJOR`. Versions are built oldest to newest. Curated content overrides bundled content, which overrides remote notes for the same version. Remote Markdown is sanitized to plain text, and duplicate highlight text is removed case/whitespace-insensitively across the bundle.

Behavior by transition:

- **First install:** silent mode synchronizes the seen marker without presentation. With `silentFirstInstall = false`, presentable highlights remain pending.
- **Upgrade:** builds content from the previously seen version through the current version; presentable content remains pending until acknowledged.
- **Same install:** preserves the existing snapshot/pending content.
- **Downgrade:** resets the seen marker to the running version and clears pending, preserving history.
- **Failure:** exposes `state.failure` and preserves the seen marker, history, and pending cache.

`refresh(currentVersion, releases, locale)` never acknowledges presentable content. After successful presentation call `markSeen(presentedBundle)`; after successful dismissal call `dismiss(presentedBundle)`. Bundle overloads avoid clearing newer pending content that arrived while the old bundle was displayed. No-argument overloads act on the current pending bundle.

Actions are host-only opaque IDs. `resolveAction(id)` returns a configured `WhatsNewAction` or null; remote notes cannot create callbacks or URLs.

## Testing helpers

`kairn-testing` provides deterministic fakes:

```kotlin
val clock = FakeClock() // 2026-01-01T00:00:00Z
val source = FakeReleaseSource(listOf(testRelease()))
val storage = FakeStorage()
val store = FakeArtifactStore()
val downloader = FakeArtifactDownloader().apply {
    stored = testStoredArtifact(source.releases.single())
}
val platform = FakePlatform()
val updates = UpdateKit.create {
    currentVersion = AppVersion.parse("1.0.0")
    installationId = "test-installation"
    this.source = source
    http = FakeHttpTransport()
    this.storage = storage
    this.platform = platform
    this.downloader = downloader
    artifactStore = store
    this.clock = clock
}
```

Useful controls include `FakeReleaseSource.failure/gate/calls`, `FakeArtifactDownloader.failure/gate/calls`, `FakePlatform.installAllowed/auditFailure/installResult/permissionRequests/installs/audited`, `FakeArtifactStore.available/pendingArtifact/revalidationFailure/deleted`, and `FakeStorage.snapshot`.

`FakeArtifactStore.begin` intentionally throws. Controller download tests should configure `FakeArtifactDownloader.stored`; file streaming/resume tests belong to the real OkHttp/file-store adapters with a local HTTPS server trusted by the test client and a test-only URL validator. For plain-HTTP tests, use a custom `HttpTransport`; a permissive validator alone does not bypass the adapters' HTTPS check.
