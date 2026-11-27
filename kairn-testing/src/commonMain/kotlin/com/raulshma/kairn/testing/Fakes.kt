package com.raulshma.kairn.testing

import com.raulshma.kairn.core.ArtifactDownloader
import com.raulshma.kairn.core.ArtifactRef
import com.raulshma.kairn.core.ArtifactSession
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.Clock
import com.raulshma.kairn.core.DownloadProgress
import com.raulshma.kairn.core.DownloadRequest
import com.raulshma.kairn.core.HttpBody
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseChannel
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.ReleaseNotes
import com.raulshma.kairn.core.ReleaseSource
import com.raulshma.kairn.core.StorageSnapshot
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdatePlatform
import com.raulshma.kairn.core.UpdateStorage
import com.raulshma.kairn.core.VerifiedArtifact
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant

class FakeClock(var now: Instant = Instant.parse("2026-01-01T00:00:00Z")) : Clock {
  override fun now(): Instant = now
}

class FakeStorage(initial: StorageSnapshot = StorageSnapshot()) : UpdateStorage {
  private val mutex = Mutex()
  private val values = MutableStateFlow(initial)
  val snapshot: StateFlow<StorageSnapshot> = values

  override suspend fun read(): StorageSnapshot = mutex.withLock { values.value }

  override suspend fun write(snapshot: StorageSnapshot) = mutex.withLock { values.value = snapshot }

  override suspend fun <T> transaction(block: (StorageSnapshot) -> Pair<StorageSnapshot, T>): T = mutex.withLock {
    val (updated, result) = block(values.value)
    values.value = updated
    result
  }
}

class FakeReleaseSource(var releases: List<ReleaseInfo> = emptyList()) : ReleaseSource {
  var calls = 0
  var failure: Throwable? = null
  var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

  override suspend fun fetch(channel: ReleaseChannel): List<ReleaseInfo> {
    calls++
    gate?.await()
    failure?.let { throw it }
    return releases
  }
}

class FakeHttpTransport : HttpTransport {
  val requests = mutableListOf<HttpRequest>()
  var response: (HttpRequest) -> HttpResponse = { error("No response configured") }

  override suspend fun execute(request: HttpRequest): HttpResponse {
    requests += request
    return response(request)
  }

  companion object {
    fun body(text: String): HttpBody = object : HttpBody {
      private val bytes = text.encodeToByteArray()
      private var index = 0
      override suspend fun read(target: ByteArray): Int {
        if (index == bytes.size) return -1
        val count = minOf(target.size, bytes.size - index)
        bytes.copyInto(target, 0, index, index + count)
        index += count
        return count
      }

      override fun close() = Unit
    }
  }
}

class FakeArtifactStore(var pendingArtifact: StoredArtifact? = null) : ArtifactStore {
  var available = Long.MAX_VALUE
  var cleanedVersion: AppVersion? = null
  val deleted = mutableListOf<StoredArtifact>()

  override suspend fun availableBytes(): Long = available
  override suspend fun begin(asset: ReleaseAsset, expectedSize: Long, validatorTag: String): ArtifactSession =
    error("Use FakeArtifactDownloader for controller tests")

  var revalidationFailure: Throwable? = null
  var revalidated: StoredArtifact? = null

  override suspend fun pending(): StoredArtifact? = pendingArtifact
  override suspend fun revalidate(artifact: StoredArtifact) {
    revalidationFailure?.let { throw it }
    revalidated = artifact
  }

  override suspend fun delete(artifact: StoredArtifact) {
    deleted += artifact
    if (pendingArtifact == artifact) pendingArtifact = null
  }

  override suspend fun cleanup(currentVersion: AppVersion) {
    cleanedVersion = currentVersion
  }
}

class FakeArtifactDownloader : ArtifactDownloader {
  var stored: StoredArtifact? = null
  var failure: Throwable? = null
  var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
  var calls = 0

  override suspend fun download(request: DownloadRequest, onProgress: (DownloadProgress) -> Unit): StoredArtifact {
    calls++
    gate?.await()
    failure?.let { throw it }
    onProgress(DownloadProgress(request.asset.sizeBytes, request.asset.sizeBytes))
    return requireNotNull(stored) { "stored artifact not configured" }
  }
}

class FakePlatform : UpdatePlatform {
  var installAllowed = true
  var auditFailure: Throwable? = null
  var installResult: InstallResult = InstallResult.Success
  var permissionRequests = 0
  var installs = 0
  var audited: VerifiedArtifact? = null

  override suspend fun audit(artifact: VerifiedArtifact, release: ReleaseInfo) {
    auditFailure?.let { throw it }
    audited = artifact
  }

  override fun canInstall(): Boolean = installAllowed
  override suspend fun requestInstallPermission() {
    permissionRequests++
  }

  override suspend fun install(artifact: VerifiedArtifact, release: ReleaseInfo): InstallResult {
    installs++
    return installResult
  }
}

fun testRelease(version: String = "2.0.0", digest: String? = "a".repeat(64)): ReleaseInfo = ReleaseInfo(
  id = "release-$version",
  version = AppVersion.parse(version),
  tagName = "v$version",
  notes = ReleaseNotes("## Features\n- New feature"),
  assets = listOf(
    ReleaseAsset(
      id = "asset-$version",
      name = "kairn-$version.apk",
      downloadUrl = "https://github.com/example/kairn/releases/download/v$version/kairn-$version.apk",
      sizeBytes = 4,
      digest = digest,
      format = PackageFormat.APK,
    ),
  ),
)

fun testStoredArtifact(release: ReleaseInfo = testRelease()): StoredArtifact {
  val asset = release.assets.single()
  return StoredArtifact(
    ref = ArtifactRef(asset.id, release.version, asset.name),
    release = release,
    path = "/private/${asset.name}",
    sizeBytes = asset.sizeBytes,
    digest = asset.digest ?: "a".repeat(64),
    validatorTag = "test",
  )
}

fun failureMessage(failure: UpdateFailure): String = failure.toString()
