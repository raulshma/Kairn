# Security

Kairn provides authenticated HTTPS transport, restrictive URL validation, bounded reads/downloads, exact-size and SHA-256 verification, private artifact storage, and platform-specific installation audit. Those controls reduce update risk; they do not make a compromised release account, device, or host application trustworthy.

## Threat model and trust boundaries

Kairn treats release metadata, asset names, digests, checksum files, and release notes as untrusted network data. It treats a previously verified artifact and its private store metadata as reusable local state, but rechecks bytes and platform identity before installation.

The main trust boundaries are:

1. **Transport trust:** HTTPS certificate validation plus explicit host allowlisting.
2. **Release integrity:** exact size and SHA-256 from release metadata/checksum files.
3. **Publisher identity:** Android signing continuity and optional certificate pins; a custom JVM platform must supply equivalent checks.
4. **Local storage:** application-private files, owner-only filesystem permissions, and atomic writes.
5. **Installation authority:** Android's unknown-sources grant, PackageInstaller confirmation, and package/signing audit.

A checksum hosted beside an APK in the same repository proves consistency with that release's metadata. By itself, it is **not** an independent signature proving publisher identity.

## HTTPS and host allowlisting

The default configuration is:

```kotlin
val security = SecurityConfig()
val validator = HttpsHostValidator(security.allowedDownloadHosts)
```

Default allowed hosts:

- `github.com`
- `api.github.com`
- `objects.githubusercontent.com`
- `release-assets.githubusercontent.com`

`HttpsHostValidator` compares exact hostnames after lowercase normalization. It rejects non-HTTPS URLs, credentials in URLs, explicit ports other than 443, whitespace, backslashes, fragments, and hosts outside the set. It does not automatically trust subdomains or wildcard matches. IPv6 literals are not supported by this validator in 0.2.0.

`OkHttpHttpTransport` also enforces HTTPS and no URL userinfo before applying the validator. Automatic redirects are disabled. Every redirect target is validated, loops are rejected, and the maximum is five redirects. Authorization, proxy-authorization, cookies, host, range, and if-range headers are removed when the origin changes.

The GitHub source separately validates its API host and any final API/download response URL. Its token is attached only to GitHub API requests, not checksum-file downloads.

### Custom endpoints and test servers

The default validator is intentionally unsuitable for plain-HTTP localhost tests or non-443 development endpoints. The shipped OkHttp transport and artifact downloader also reject plain HTTP independently of `UrlValidator`. Use a local HTTPS server with a test-trusted certificate/client configuration and an explicit test-only validator, or use a custom `HttpTransport` for plain-HTTP tests. Do not weaken the production validator globally. For GitHub Enterprise or a controlled download proxy, add the exact production host to `SecurityConfig.allowedDownloadHosts` and configure the GitHub source's independent `allowedApiHosts` where applicable.

## Bounded metadata and artifacts

`SecurityConfig` defaults and constraints are:

| Field | Default | Validation |
| --- | ---: | --- |
| `maxMetadataBytes` | 2 MiB | 1 byte through 10 MiB |
| `maxArtifactBytes` | 512 MiB | Greater than zero |
| `storageMargin` | 2.5 | At least 1.0 |

The OkHttp transport checks declared response length and enforces its limit while reading, so a missing or false `Content-Length` does not bypass the metadata cap. GitHub release pagination and What's New JSON also have bounded reads.

The OkHttp artifact downloader rejects a missing/invalid digest, non-positive size, an asset larger than `maxArtifactBytes`, a release/asset mismatch, and an untrusted URL before downloading. Core verification then requires the stored artifact's exact size and SHA-256 to match the selected `ReleaseAsset`.

The controller requires free space of approximately:

```text
ceil(asset.sizeBytes * storageMargin)
```

before starting a download. The margin covers partial/final files and other installer overhead; tune it for the host filesystem rather than reducing it to permit oversized updates.

## Digest and verification behavior

A valid digest is exactly 64 hexadecimal digits, optionally prefixed with `sha256:` or `SHA256:`. Comparison is constant-time.

Verification occurs at several points:

- During download, the downloader validates bytes and size against release metadata.
- Core emits `Verifying(SIZE)` and `Verifying(DIGEST)` before platform audit.
- Android audit rechecks the release/asset relationship, size, digest, and bytes on disk.
- Android install copies the file into a PackageInstaller session and hashes the copied stream again.

Missing, malformed, or mismatched digests and size mismatches fail closed. An artifact that has not passed verification is never passed to installation.

### GitHub checksum requirements

Every recognized package asset returned by `GitHubReleaseSource` must resolve a SHA-256, even when that asset is not compatible with the current device. One unusable package asset can therefore fail the entire metadata fetch. Supported discovery includes `SHA256SUMS`, `SHA256SUMS.txt`, `checksums.txt`, and sidecar names such as `<asset>.sha256`, `<asset>.sha256sum`, and `<asset>.checksum`.

Publish exact byte sizes and correct checksums for every package asset. Remove stale package assets from a release rather than leaving assets without checksums.

## Android signing and package audit

A matching artifact digest does not stop an attacker who can publish a new malicious release with a new digest. Android audit adds identity checks:

- APK archive package ID must equal the configured app package.
- Archive `longVersionCode` must be greater than the installed version code.
- The APK must have signing certificates.
- Candidate signers must match installed current/history certificates or configured SHA-256 certificate pins.
- Single-signer rotation is accepted only when its history is rooted at the installed signer or a pin; multi-signer candidates must match every current signer.

Certificate pins are hashes of signing certificates, not hashes of APK files. Keep the initial release key and rotation keys protected, and test rotation on the minimum supported Android versions. If the app is not installed and no pin supplies an anchor, the audit has no trusted signer to accept.

Kairn does not replace Android's signature verification during PackageInstaller. It performs an additional pre-install audit to reject package mismatches, downgrades, and unexpected signing changes.

### JVM hosts

Core has no built-in MSI/EXE/DMG/PKG/AppImage/DEB/RPM installer or signing verifier. A JVM `UpdatePlatform.audit` implementation must verify the chosen package's identity, expected version policy, signature/publisher trust, and platform compatibility before returning. Digest verification alone is not sufficient for a JVM host.

## Storage and privacy

`FileArtifactStore` creates an app-owned artifact directory, applies owner-only permissions where supported, and fails if those restrictions cannot be applied. It rejects paths escaping the managed directory and symlinked managed paths. Sidecar replacement and `.part` to final-file promotion are atomic. Pending files are rehashed and checked against embedded release metadata before reuse.

On Android, place update storage and artifacts under `filesDir` or another app-private directory. On JVM, use a directory private to the application's OS user. Do not put artifacts in shared/download directories, external storage, or a web-served static directory.

Storage is **not encrypted**. It can contain release metadata, URLs, notes, version state, partial APKs, and completed APKs. Protect the device/account and consider full-disk or host-level encryption. Kairn does not persist GitHub tokens in update state.

`DataStoreUpdateStorage` replaces the complete string-keyed snapshot and removes non-string preferences on write. Do not share its file with another DataStore instance. What's New uses a separate DataStore file; neither DataStore adapter encrypts its contents.

Initialization revalidates pending artifacts using validated private sidecar metadata and platform audit. It does not fetch fresh GitHub metadata before restoring a completed artifact. The platform audit still rechecks the actual APK and its signing/package identity.

### Cancellation and cleanup

Cancelling a download may leave a durable partial so a later matching download can resume. Successful installation deletes the completed artifact. Controller initialization also cleans old completed artifacts and temporary files. Applications being uninstalled, or users clearing app data, remove the local state; reinstallation creates a new installation identity.

## What's New content and actions

Remote Markdown is converted to bounded plain text. HTML/unsafe tags are removed, and links retain only their visible labels; remote content cannot inject a URL or host action. Highlight text is globally deduplicated within a bundle.

Actions are opaque IDs supplied by host configuration. Remote release bodies cannot define action callbacks. `WhatsNewController.resolveAction` invokes only host-provided mappings. Treat unknown IDs as data and ignore them.

The bundled JSON parser has a 2 MiB default limit and rejects duplicate versions. Locale fallback prefers exact locale, language, English, an English variant, then base Markdown.

## Permissions and least privilege

For a self-updating Android build, request only the host `INTERNET` permission and the library-contributed `REQUEST_INSTALL_PACKAGES` capability. The user must grant app-specific unknown-sources access before installation. Kairn opens settings rather than silently toggling policy.

Update ownership is off by default. Even when requested, API 34+ only asks for it when the signature-gated `ENFORCE_UPDATE_OWNERSHIP` permission is already granted. Ordinary applications should leave it disabled.

Distribution-managed flavors should use `NoopUpdateEngine`, omit self-update adapters, and avoid unnecessary network/install permissions.

## Tokens and operational guidance

- Keep `GPR_USER` and `GPR_TOKEN` out of source control, logs, consumer APKs, and release metadata. Use CI secrets or local environment variables.
- The Maven registry token (`read:packages`) is for dependency resolution/publication, not an update-download credential.
- `GitHubReleaseConfig.accessToken` is optional and sent as a Bearer token only to GitHub API hosts. Scope it to the minimum required repository access; never reuse a package-registry token.
- Expect GitHub API rate limits. Kairn maps 429 and rate-exhausted 403 responses to `RateLimited`; it does not automatically retry in a tight loop or silently serve stale metadata.
- Protect release automation, signing keys, and GitHub accounts with strong authentication. HTTPS, digest checks, and Android signing continuity cannot compensate for an attacker controlling a valid signing key or release account.
- Keep `validatorTag` stable for a given release-channel/security convention. Change it deliberately when changing matcher or validation semantics.
- Test checksum failure, wrong package ID, downgrade, signature mismatch, missing permission, redirect escapes, and artifact tampering before shipping.
- Mandatory-update UI is not enforcement. A user or modified host can hide a composable; server policy, signing trust, and platform installation checks remain the actual boundaries.

## Default guarantees and limitations

Kairn 0.2.0 does not provide:

- Independent code-signing verification for JVM packages.
- Encrypted local update storage.
- Automatic certificate revocation or release-account recovery.
- Stale release metadata fallback when GitHub is unavailable.
- Active PackageInstaller-session reattachment after Android process death.
- Kotlin/Native or desktop installers.

For a higher-assurance release process, sign artifacts with a publisher-controlled scheme, verify that signature independently on the host, protect signing keys outside the release repository, and combine that with Kairn's size/digest and platform audit checks.
