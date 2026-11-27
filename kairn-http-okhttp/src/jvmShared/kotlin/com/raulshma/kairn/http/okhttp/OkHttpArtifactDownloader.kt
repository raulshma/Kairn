package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.ArtifactDownloader
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.ArtifactVerifier
import com.raulshma.kairn.core.DownloadProgress
import com.raulshma.kairn.core.DownloadRequest
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateFailure.StorageError
import com.raulshma.kairn.core.UpdateFailure.InvalidConfiguration
import com.raulshma.kairn.core.UpdateFailure.NetworkUnavailable
import com.raulshma.kairn.core.UpdateFailure.RateLimited
import com.raulshma.kairn.core.UpdateFailure.Timeout
import com.raulshma.kairn.core.UpdateFailure.VerificationFailed
import com.raulshma.kairn.core.UrlValidator
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

class OkHttpArtifactDownloader(
  private val http: HttpTransport,
  private val store: ArtifactStore,
  private val maxArtifactBytes: Long = DEFAULT_MAX_ARTIFACT_BYTES,
  private val storageMargin: Double = DEFAULT_STORAGE_MARGIN,
) : ArtifactDownloader {
  constructor(http: HttpTransport, store: ArtifactStore, security: SecurityConfig) : this(
    http = http,
    store = store,
    maxArtifactBytes = security.maxArtifactBytes,
    storageMargin = security.storageMargin,
  )

  init {
    require(maxArtifactBytes > 0)
    require(storageMargin.isFinite() && storageMargin >= 1.0)
  }

  override suspend fun download(request: DownloadRequest, onProgress: (DownloadProgress) -> Unit): StoredArtifact {
    validateRequest(request)
    val expectedDigest = ArtifactVerifier.decodeDigest(request.asset.digest!!)!!
    validateUrl(request.asset.downloadUrl, request.validator)

    store.pending()?.let { pending ->
      if (pending.matches(request)) {
        try {
          ArtifactVerifier.verify(pending, request.asset)
          onProgress(DownloadProgress(pending.sizeBytes, pending.sizeBytes, resumed = true))
          return pending
        } catch (failure: UpdateFailure.VerificationFailed) {
          store.delete(pending)
        }
      }
    }

    val required = requiredStorageBytes(request.asset.sizeBytes, storageMargin)
    val available = store.availableBytes()
    if (required > available) throw UpdateFailure.InsufficientStorage(required, available)

    var session = store.begin(request.asset, request.asset.sizeBytes, request.validatorTag)
    try {
      while (true) {
        if (session.offset > 0 && session.resumeEtag?.isSafeEtag() != true) {
          session.abort()
          session = store.begin(request.asset, request.asset.sizeBytes, request.validatorTag)
        }
        val startOffset = session.offset
        onProgress(DownloadProgress(startOffset, request.asset.sizeBytes, resumed = startOffset > 0))
        val headers = buildMap {
          put("Accept-Encoding", "identity")
          if (startOffset > 0) {
            put("Range", "bytes=$startOffset-")
            put("If-Range", requireNotNull(session.resumeEtag))
          }
        }
        val transport = (http as? OkHttpHttpTransport)
          ?.withValidator(request.validator)
          ?.withBodyLimit(effectiveMaxBytes(request)) ?: http
        val response = transport.execute(HttpRequest(request.asset.downloadUrl, headers = headers))
        try {
          HttpFailures.forResponse(response)?.let { throw it }
          if (response.statusCode !in setOf(200, 206)) throw UpdateFailure.HttpError(response.statusCode)
          if (response.statusCode == 206) {
            validatePartialResponse(response, startOffset, request.asset.sizeBytes, session.resumeEtag)
          } else if (startOffset > 0) {
            response.close()
            session.abort()
            session = store.begin(request.asset, request.asset.sizeBytes, request.validatorTag)
            onProgress(DownloadProgress(0, request.asset.sizeBytes))
            continue
          }

          val expectedRemaining = request.asset.sizeBytes - startOffset
          val declaredLength = response.header("Content-Length")?.toLongOrNull()
          if (declaredLength != null && declaredLength >= 0 && declaredLength != expectedRemaining) throw sizeMismatch()
          val responseEtag = response.header("ETag")?.takeIf(String::isSafeEtag)
          val sessionEtag = responseEtag ?: session.resumeEtag
          (session as? ResumableArtifactSession)?.updateEtag(sessionEtag)
          val body = response.body ?: throw sizeMismatch()
          var fullDigestAvailable = true
          val digest = if (startOffset > 0) {
            (session as? ResumableArtifactSession)?.prefixDigest() ?: run {
              fullDigestAvailable = false
              MessageDigest.getInstance("SHA-256")
            }
          } else {
            MessageDigest.getInstance("SHA-256")
          }
          val buffer = ByteArray(ARTIFACT_BUFFER_SIZE)
          var downloaded = startOffset
          val startedAt = System.nanoTime()
          onProgress(DownloadProgress(downloaded, request.asset.sizeBytes, resumed = startOffset > 0))
          while (true) {
            val count = try {
              body.read(buffer)
            } catch (failure: IOException) {
              throw NetworkUnavailable
            }
            if (count < 0) break
            if (count == 0) continue
            if (count > buffer.size || count > request.asset.sizeBytes - downloaded) throw sizeMismatch()
            session.append(buffer, 0, count)
            digest.update(buffer, 0, count)
            downloaded += count
            onProgress(progress(downloaded, request.asset.sizeBytes, downloaded - startOffset, startedAt, startOffset > 0))
          }
          if (downloaded != request.asset.sizeBytes) throw sizeMismatch()
          val actualDigest = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
          if (fullDigestAvailable &&
            !ArtifactVerifier.constantTimeEquals(expectedDigest, ArtifactVerifier.decodeDigest(actualDigest)!!)
          ) {
            throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
          }
          val stored = session.commit(
            totalBytes = downloaded,
            digest = if (fullDigestAvailable) actualDigest else request.asset.digest!!,
            etag = sessionEtag,
            release = request.release,
          )
          ArtifactVerifier.verify(stored, request.asset)
          return stored
        } finally {
          response.close()
        }
      }
    } catch (failure: CancellationException) {
      // Keep a durable partial so a later invocation can resume it.
      withContext(NonCancellable) { (session as? ResumableArtifactSession)?.retainPartial() }
      throw failure
    } catch (failure: UpdateFailure) {
      if (failure.canResume()) {
        (session as? ResumableArtifactSession)?.retainPartial()
      } else {
        session.abort()
      }
      throw failure
    } catch (failure: IOException) {
      session.abort()
      throw StorageError(failure.message ?: "Artifact storage failure")
    } catch (failure: Exception) {
      session.abort()
      throw failure
    }
  }

  private fun validateRequest(request: DownloadRequest) {
    require(request.maxBytes > 0)
    require(request.validatorTag.isNotBlank())
    if (request.asset.sizeBytes <= 0 || request.asset.sizeBytes > effectiveMaxBytes(request)) throw sizeMismatch()
    val assetDigest = request.asset.digest ?: throw missingDigest()
    if (ArtifactVerifier.decodeDigest(assetDigest) == null) throw invalidDigest()
    val releaseAsset = request.release.assets.firstOrNull { it.id == request.asset.id }
      ?: throw InvalidConfiguration("Download asset is not part of its release")
    if (releaseAsset.name != request.asset.name || releaseAsset.downloadUrl != request.asset.downloadUrl ||
      releaseAsset.sizeBytes != request.asset.sizeBytes || releaseAsset.digest != request.asset.digest
    ) {
      throw InvalidConfiguration("Download asset does not match its release")
    }
  }

  private fun validateUrl(rawUrl: String, validator: UrlValidator) {
    val url = rawUrl.toHttpUrlOrNull() ?: throw untrustedUrl()
    if (!url.scheme.equals("https", ignoreCase = true) || url.username.isNotEmpty() || url.password.isNotEmpty()) {
      throw untrustedUrl()
    }
    if (!validator.isAllowed(url.toString())) throw untrustedUrl()
  }

  private fun validatePartialResponse(
    response: com.raulshma.kairn.core.HttpResponse,
    offset: Long,
    expectedSize: Long,
    resumeEtag: String?,
  ) {
    val range = parseContentRange(response.header("Content-Range")) ?: throw sizeMismatch()
    if (range.start != offset || range.end != expectedSize - 1 || range.total != expectedSize) throw sizeMismatch()
    if (offset > 0 && resumeEtag != null) {
      response.header("ETag")?.takeIf(String::isNotBlank)?.let { etag ->
        if (etag != resumeEtag) throw sizeMismatch()
      }
    }
  }

  private fun progress(
    downloaded: Long,
    total: Long,
    newlyDownloaded: Long,
    startedAt: Long,
    resumed: Boolean,
  ): DownloadProgress {
    val elapsedSeconds = (System.nanoTime() - startedAt).coerceAtLeast(1L) / 1_000_000_000.0
    val rate = (newlyDownloaded / elapsedSeconds).toLong().coerceAtMost(Long.MAX_VALUE)
    val remaining = (total - downloaded).coerceAtLeast(0L)
    val eta = if (rate > 0) (remaining / rate).coerceAtMost(Long.MAX_VALUE) else null
    return DownloadProgress(downloaded, total, rate, eta, resumed)
  }

  private fun effectiveMaxBytes(request: DownloadRequest): Long = minOf(maxArtifactBytes, request.maxBytes)

  private fun StoredArtifact.matches(request: DownloadRequest): Boolean =
    ref.assetId == request.asset.id && ref.version == request.release.version &&
      sizeBytes == request.asset.sizeBytes && validatorTag == request.validatorTag &&
      release.assets.firstOrNull { it.id == request.asset.id }?.let { asset ->
        asset.name == request.asset.name && asset.downloadUrl == request.asset.downloadUrl
      } == true &&
      ArtifactVerifier.decodeDigest(digest)?.contentEquals(
        request.asset.digest?.let(ArtifactVerifier::decodeDigest),
      ) == true

  private fun UpdateFailure.canResume(): Boolean = when (this) {
    UpdateFailure.NetworkUnavailable, UpdateFailure.Timeout -> true
    is UpdateFailure.RateLimited -> true
    is UpdateFailure.HttpError -> statusCode == 408 || statusCode in 500..599
    else -> false
  }

  companion object {
    const val DEFAULT_MAX_ARTIFACT_BYTES = FileArtifactStore.DEFAULT_MAX_ARTIFACT_BYTES
    const val DEFAULT_STORAGE_MARGIN = FileArtifactStore.DEFAULT_STORAGE_MARGIN

    fun create(
      validator: UrlValidator,
      directory: File,
      client: OkHttpClient = OkHttpClient(),
      security: SecurityConfig = SecurityConfig(),
    ): OkHttpArtifactDownloader = OkHttpArtifactDownloader(
      http = OkHttpHttpTransport(validator, client, security.maxMetadataBytes),
      store = FileArtifactStore(directory, security),
      security = security,
    )

    private fun missingDigest(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.MISSING_DIGEST)

    private fun invalidDigest(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)

    private fun sizeMismatch(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)

    private fun untrustedUrl(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
  }
}
