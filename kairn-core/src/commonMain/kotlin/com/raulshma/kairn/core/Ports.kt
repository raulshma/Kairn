package com.raulshma.kairn.core

import kotlin.time.Instant
import kotlinx.serialization.Serializable

interface ReleaseSource {
  suspend fun fetch(channel: ReleaseChannel): List<ReleaseInfo>
}

data class HttpRequest(
  val url: String,
  val method: String = "GET",
  val headers: Map<String, String> = emptyMap(),
)

interface HttpBody : AutoCloseable {
  suspend fun read(target: ByteArray): Int
  override fun close()
}

class HttpResponse(
  val statusCode: Int,
  val headers: Map<String, String>,
  val body: HttpBody?,
  val requestUrl: String,
) : AutoCloseable {
  fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
  override fun close() { body?.close() }
}

interface HttpTransport {
  suspend fun execute(request: HttpRequest): HttpResponse
}

fun interface UrlValidator {
  fun isAllowed(url: String): Boolean
}

@Serializable
data class StorageSnapshot(val values: Map<String, String> = emptyMap()) {
  operator fun get(key: String): String? = values[key]
  fun with(key: String, value: String?): StorageSnapshot =
    StorageSnapshot(if (value == null) values - key else values + (key to value))
}

interface UpdateStorage {
  suspend fun read(): StorageSnapshot
  suspend fun write(snapshot: StorageSnapshot)
  suspend fun <T> transaction(block: (StorageSnapshot) -> Pair<StorageSnapshot, T>): T
}

fun interface Clock {
  fun now(): Instant
}

interface ArtifactSession {
  val offset: Long
  val resumeEtag: String?
  suspend fun append(buffer: ByteArray, offset: Int, length: Int)
  suspend fun commit(totalBytes: Long, digest: String, etag: String?, release: ReleaseInfo): StoredArtifact
  suspend fun abort()
}

interface ArtifactStore {
  suspend fun availableBytes(): Long
  suspend fun begin(asset: ReleaseAsset, expectedSize: Long, validatorTag: String): ArtifactSession
  suspend fun pending(): StoredArtifact?
  suspend fun revalidate(artifact: StoredArtifact)
  suspend fun delete(artifact: StoredArtifact)
  suspend fun cleanup(currentVersion: AppVersion)
}

data class DownloadRequest(
  val release: ReleaseInfo,
  val asset: ReleaseAsset,
  val validator: UrlValidator,
  val validatorTag: String,
  val maxBytes: Long,
)

interface ArtifactDownloader {
  suspend fun download(request: DownloadRequest, onProgress: (DownloadProgress) -> Unit): StoredArtifact
}

interface UpdatePlatform {
  suspend fun audit(artifact: VerifiedArtifact, release: ReleaseInfo)
  fun canInstall(): Boolean
  suspend fun requestInstallPermission()
  suspend fun install(artifact: VerifiedArtifact, release: ReleaseInfo): InstallResult
}

sealed interface InstallResult {
  data object Success : InstallResult
  data object Cancelled : InstallResult
  data class Failure(val failure: UpdateFailure) : InstallResult
}
