package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.ArtifactSession
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.DownloadProgress
import com.raulshma.kairn.core.DownloadRequest
import com.raulshma.kairn.core.HttpBody
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateFailure.InsufficientStorage
import com.raulshma.kairn.core.UpdateFailure.NetworkUnavailable
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.junit.Test

class OkHttpArtifactDownloaderTest : HttpsTestFixture() {
  @Test
  fun downloadsLargeArtifactWithPrivateSanitizedFilesAndSidecar() = runBlocking {
    val bytes = ByteArray(70_123) { (it % 251).toByte() }
    val asset = testAsset(bytes, url("/artifact"), id = "../../asset", name = "../../update.apk")
    val store = FileArtifactStore(temporaryFolder.newFolder("private"))
    server.enqueue(response(bytes, "\"v1\""))

    val stored = downloader(store).download(request(asset)) {}

    assertContentEquals(bytes, File(stored.path).readBytes())
    assertFalse(stored.ref.fileName.contains(".."))
    assertFalse(stored.ref.fileName.contains('/'))
    assertEquals("\"v1\"", stored.etag)
    assertTrue(partials(store.directory).isEmpty())
    val sidecar = File(stored.path + ".artifact.json").readText()
    assertTrue(sidecar.contains("\"assetId\":\"../../asset\""))
    assertTrue(sidecar.contains("\"validatorTag\":\"test-tag\""))
    assertTrue(sidecar.contains("\"url\":\"${asset.downloadUrl}\""))
    assertTrue(sidecar.contains("\"etag\":\"\\\"v1\\\"\""))
    assertTrue(sidecar.contains("\"offset\":${bytes.size}"))
    assertTrue(sidecar.contains("\"expectedSize\":${bytes.size}"))
    assertTrue(sidecar.contains("\"digest\":\"${sha256Hex(bytes)}\""))
    val permissions = Files.getPosixFilePermissions(store.directory.toPath())
    assertFalse(permissions.any { it in PosixFilePermission.GROUP_READ..PosixFilePermission.OTHERS_EXECUTE })
    assertFalse(Files.getPosixFilePermissions(File(stored.path).toPath()).any {
      it in PosixFilePermission.GROUP_READ..PosixFilePermission.OTHERS_EXECUTE
    })
  }

  @Test
  fun missingDigestFailsClosedBeforeNetwork() = runBlocking {
    val bytes = ByteArray(16)
    val asset = testAsset(bytes, url("/artifact"), digest = null)
    val store = FileArtifactStore(temporaryFolder.newFolder())
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }
    assertEquals(VerificationFailureReason.MISSING_DIGEST, failure.reason)
    assertEquals(0, server.requestCount)
    assertTrue(store.directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun invalidDigestFailsClosedBeforeNetwork() = runBlocking {
    val bytes = ByteArray(16)
    val asset = testAsset(bytes, url("/artifact"), digest = "not-a-digest")
    val store = FileArtifactStore(temporaryFolder.newFolder())
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }
    assertEquals(VerificationFailureReason.INVALID_DIGEST, failure.reason)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun requestArtifactMaximumIsEnforcedBeforeNetwork() = runBlocking {
    val bytes = ByteArray(32)
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      downloader(store).download(request(asset, maxBytes = 16)) {}
    }
    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun configuredArtifactMaximumIsEnforcedBeforeNetwork() = runBlocking {
    val bytes = ByteArray(32)
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      OkHttpArtifactDownloader(OkHttpHttpTransport(localhostValidator, client), store, maxArtifactBytes = 16)
        .download(request(asset)) {}
    }
    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun preflightStorageMarginIsEnforced() = runBlocking {
    val bytes = ByteArray(100)
    val asset = testAsset(bytes, url("/artifact"))
    val delegate = FileArtifactStore(temporaryFolder.newFolder())
    val store = LimitedStore(delegate, available = 199)
    val failure = assertFailsWith<InsufficientStorage> {
      OkHttpArtifactDownloader(OkHttpHttpTransport(localhostValidator, client), store, storageMargin = 2.0)
        .download(request(asset)) {}
    }
    assertEquals(200, failure.requiredBytes)
    assertEquals(199, failure.availableBytes)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun abortsChunkedOversizeResponse() = runBlocking {
    val expected = ByteArray(16) { 1 }
    val asset = testAsset(expected, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(32)), 8))

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }

    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
    assertTrue(partials(store.directory).isEmpty())
    assertNull(store.pending())
  }

  @Test
  fun interruptedResponseFailsClosed() = runBlocking {
    val bytes = ByteArray(128 * 1024) { (it % 97).toByte() }
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(response(bytes).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))

    assertFailsWith<NetworkUnavailable> { downloader(store).download(request(asset)) {} }

    assertNull(store.pending())
    assertTrue(store.directory.listFiles().orEmpty().none { it.name.endsWith(".artifact.json") })
  }

  @Test
  fun interruptedBodyRetainsDurablePartialForResume() = runBlocking {
    val bytes = ByteArray(128) { 1 }
    val prefixSize = 32
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    val transport = object : HttpTransport {
      override suspend fun execute(request: HttpRequest): HttpResponse = HttpResponse(
        statusCode = 200,
        headers = mapOf("Content-Length" to bytes.size.toString(), "ETag" to "\"v1\""),
        body = object : HttpBody {
          private var read = false
          override suspend fun read(target: ByteArray): Int {
            if (read) throw IOException("Connection reset")
            read = true
            bytes.copyInto(target, 0, 0, prefixSize)
            return prefixSize
          }
          override fun close() = Unit
        },
        requestUrl = request.url,
      )
    }

    assertFailsWith<NetworkUnavailable> {
      OkHttpArtifactDownloader(transport, store).download(request(asset)) {}
    }

    assertEquals(prefixSize.toLong(), partials(store.directory).single().length())
    assertNull(store.pending())
  }

  @Test
  fun mismatchedDigestAbortsPartial() = runBlocking {
    val bytes = ByteArray(64) { 3 }
    val asset = testAsset(bytes, url("/artifact"), digest = "0".repeat(64))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(response(bytes))

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }

    assertEquals(VerificationFailureReason.DIGEST_MISMATCH, failure.reason)
    assertTrue(partials(store.directory).isEmpty())
    assertTrue(store.directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun resumesWithRangeAndIfRange() = runBlocking {
    val bytes = ByteArray(100_123) { (it % 113).toByte() }
    val offset = 32_768
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    createPartial(store, asset, bytes, offset, "\"v1\"")
    val progress = mutableListOf<DownloadProgress>()
    server.enqueue(partialResponse(bytes, offset, "\"v1\""))

    val stored = downloader(store).download(request(asset), progress::add)

    assertContentEquals(bytes, File(stored.path).readBytes())
    val resumedRequest = server.takeRequest()
    assertEquals("bytes=$offset-", resumedRequest.getHeader("Range"))
    assertEquals("\"v1\"", resumedRequest.getHeader("If-Range"))
    assertTrue(progress.any { it.resumed && it.bytesRead == offset.toLong() })
    assertTrue(progress.last().resumed)
    assertEquals(bytes.size.toLong(), progress.last().bytesRead)
    assertTrue(partials(store.directory).isEmpty())
  }

  @Test
  fun safelyRestartsWhenServerIgnoresRangeWith200() = runBlocking {
    val bytes = ByteArray(100) { (it % 11).toByte() }
    val offset = 40
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    createPartial(store, asset, bytes, offset, "\"old\"")
    val progress = mutableListOf<DownloadProgress>()
    server.enqueue(response(bytes, "\"new\""))
    server.enqueue(response(bytes, "\"new\""))

    val stored = downloader(store).download(request(asset), progress::add)

    assertContentEquals(bytes, File(stored.path).readBytes())
    assertEquals("\"new\"", stored.etag)
    assertEquals(2, server.requestCount)
    assertEquals("bytes=$offset-", server.takeRequest().getHeader("Range"))
    val restarted = server.takeRequest()
    assertNull(restarted.getHeader("Range"))
    assertNull(restarted.getHeader("If-Range"))
    assertTrue(progress.any { it.resumed })
    assertTrue(progress.any { !it.resumed && it.bytesRead == 0L })
  }

  @Test
  fun rejects206WithWrongContentRangeStartAndCleansPartial() = runBlocking {
    val bytes = ByteArray(100) { 5 }
    val offset = 40
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    createPartial(store, asset, bytes, offset, "\"v1\"")
    server.enqueue(
      MockResponse()
        .setResponseCode(206)
        .setHeader("Content-Range", "bytes 41-99/100")
        .setHeader("ETag", "\"v1\"")
        .setBody(Buffer().write(bytes.copyOfRange(41, bytes.size))),
    )

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }

    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
    assertTrue(partials(store.directory).isEmpty())
  }

  @Test
  fun rejects206WithoutContentRange() = runBlocking {
    val bytes = ByteArray(100) { 5 }
    val offset = 40
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    createPartial(store, asset, bytes, offset, "\"v1\"")
    server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(bytes.copyOfRange(offset, bytes.size))))

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }

    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
    assertTrue(partials(store.directory).isEmpty())
  }

  @Test
  fun rejects206WithChangedEtag() = runBlocking {
    val bytes = ByteArray(100) { 5 }
    val offset = 40
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    createPartial(store, asset, bytes, offset, "\"v1\"")
    server.enqueue(
      MockResponse()
        .setResponseCode(206)
        .setHeader("Content-Range", "bytes $offset-99/100")
        .setHeader("ETag", "\"v2\"")
        .setBody(Buffer().write(bytes.copyOfRange(offset, bytes.size))),
    )

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }

    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
    assertTrue(partials(store.directory).isEmpty())
  }

  @Test
  fun detectsTamperedResumedPrefix() = runBlocking {
    val bytes = ByteArray(100) { 7 }
    val offset = 40
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    createPartial(store, asset, bytes, offset, "\"v1\"")
    val partial = partials(store.directory).single()
    RandomAccessFile(partial, "rw").use { it.seek(0); it.writeByte(99) }
    server.enqueue(partialResponse(bytes, offset, "\"v1\""))

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { downloader(store).download(request(asset)) {} }

    assertEquals(VerificationFailureReason.DIGEST_MISMATCH, failure.reason)
    assertTrue(partials(store.directory).isEmpty())
    assertNull(store.pending())
  }

  @Test
  fun revalidateDetectsTamperedVerifiedArtifact() = runBlocking {
    val bytes = ByteArray(64) { 9 }
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(response(bytes))
    val stored = downloader(store).download(request(asset)) {}
    RandomAccessFile(stored.path, "rw").use { it.seek(0); it.writeByte(42) }

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { store.revalidate(stored) }

    assertEquals(VerificationFailureReason.DIGEST_MISMATCH, failure.reason)
    assertFalse(File(stored.path).exists())
    assertNull(store.pending())
  }

  @Test
  fun cancellationRetainsDurablePartialForResume() = runBlocking {
    val bytes = ByteArray(100_123) { (it % 127).toByte() }
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(response(bytes, "\"v1\""))
    var savedOffset = 0L

    assertFailsWith<CancellationException> {
      downloader(store).download(request(asset)) { progress ->
        if (progress.bytesRead > 0) {
          savedOffset = progress.bytesRead
          throw CancellationException("cancelled")
        }
      }
    }

    assertTrue(savedOffset > 0)
    assertEquals(1, partials(store.directory).size)
    server.enqueue(partialResponse(bytes, savedOffset.toInt(), "\"v1\""))
    val stored = downloader(store).download(request(asset)) {}
    assertContentEquals(bytes, File(stored.path).readBytes())
    assertNull(server.takeRequest().getHeader("Range"))
    val resumedRequest = server.takeRequest()
    assertEquals("bytes=$savedOffset-", resumedRequest.getHeader("Range"))
    assertEquals("\"v1\"", resumedRequest.getHeader("If-Range"))
    assertEquals(2, server.requestCount)
  }

  @Test
  fun failedDownloadRetainsVerifiedPendingArtifact() = runBlocking {
    val pendingBytes = ByteArray(32) { 1 }
    val pendingAsset = testAsset(pendingBytes, url("/pending"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(response(pendingBytes))
    val pending = downloader(store).download(request(pendingAsset)) {}
    val failedBytes = ByteArray(32) { 2 }
    val failedAsset = testAsset(failedBytes, url("/limited"), id = "asset-2")
    server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1"))

    assertFailsWith<UpdateFailure.RateLimited> { downloader(store).download(request(failedAsset)) {} }

    assertEquals(pending.path, assertNotNull(store.pending()).path)
    assertEquals(1, partials(store.directory).size)
  }

  @Test
  fun reusesVerifiedPendingArtifactWithoutNetwork() = runBlocking {
    val bytes = ByteArray(64) { 13 }
    val asset = testAsset(bytes, url("/artifact"))
    val store = FileArtifactStore(temporaryFolder.newFolder())
    server.enqueue(response(bytes))
    val first = downloader(store).download(request(asset)) {}
    val progress = mutableListOf<DownloadProgress>()

    val second = downloader(store).download(request(asset), progress::add)

    assertEquals(first.path, second.path)
    assertEquals(1, server.requestCount)
    assertTrue(progress.single().resumed)
  }

  private fun downloader(store: ArtifactStore): OkHttpArtifactDownloader =
    OkHttpArtifactDownloader(OkHttpHttpTransport(localhostValidator, client), store)

  private fun request(asset: ReleaseAsset, maxBytes: Long = 1024 * 1024): DownloadRequest = DownloadRequest(
    release = testRelease(asset),
    asset = asset,
    validator = localhostValidator,
    validatorTag = "test-tag",
    maxBytes = maxBytes,
  )

  private suspend fun createPartial(
    store: FileArtifactStore,
    asset: ReleaseAsset,
    bytes: ByteArray,
    offset: Int,
    etag: String,
  ) {
    val session = store.beginPartialForTest(asset, bytes, offset, etag)
    session.retainPartial()
  }

  private fun partialResponse(bytes: ByteArray, offset: Int, etag: String): MockResponse =
    MockResponse()
      .setResponseCode(206)
      .setHeader("Content-Range", "bytes $offset-${bytes.size - 1}/${bytes.size}")
      .setHeader("ETag", etag)
      .setBody(Buffer().write(bytes.copyOfRange(offset, bytes.size)))

  private fun partials(directory: File): List<File> =
    directory.listFiles { file -> file.name.endsWith(".part") }.orEmpty().toList()

  private class LimitedStore(
    private val delegate: ArtifactStore,
    private val available: Long,
  ) : ArtifactStore by delegate {
    override suspend fun availableBytes(): Long = available
  }
}

private suspend fun FileArtifactStore.beginPartialForTest(
  asset: ReleaseAsset,
  bytes: ByteArray,
  offset: Int,
  etag: String,
): ResumableArtifactSession {
  val session = begin(asset, asset.sizeBytes, "test-tag") as ResumableArtifactSession
  val prefix = bytes.copyOfRange(0, offset)
  session.append(prefix, 0, prefix.size)
  session.updateEtag(etag)
  return session
}
