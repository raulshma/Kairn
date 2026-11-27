package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UrlValidator
import java.security.MessageDigest
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder

abstract class HttpsTestFixture {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  protected val server = MockWebServer()
  protected lateinit var client: OkHttpClient
  protected val localhostValidator = UrlValidator { url -> url.toHttpUrlOrNull()?.host == "localhost" }

  @Before
  fun startHttpsServer() {
    val certificate = HeldCertificate.Builder()
      .addSubjectAlternativeName("localhost")
      .build()
    val serverCertificates = HandshakeCertificates.Builder()
      .heldCertificate(certificate)
      .build()
    val clientCertificates = HandshakeCertificates.Builder()
      .addTrustedCertificate(certificate.certificate)
      .build()
    server.useHttps(serverCertificates.sslSocketFactory(), false)
    server.start()
    client = OkHttpClient.Builder()
      .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
      .build()
  }

  @After
  fun stopHttpsServer() {
    server.shutdown()
    client.connectionPool.evictAll()
    client.dispatcher.executorService.shutdown()
  }

  protected fun url(path: String): String = server.url(path).toString()

  protected fun response(body: ByteArray, etag: String? = null): MockResponse =
    MockResponse()
      .setResponseCode(200)
      .setBody(Buffer().write(body))
      .apply { if (etag != null) setHeader("ETag", etag) }
}

fun sha256Hex(bytes: ByteArray): String =
  MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

fun testAsset(
  bytes: ByteArray,
  downloadUrl: String,
  digest: String? = sha256Hex(bytes),
  id: String = "asset-1",
  name: String = "update.apk",
): ReleaseAsset = ReleaseAsset(
  id = id,
  name = name,
  downloadUrl = downloadUrl,
  sizeBytes = bytes.size.toLong(),
  digest = digest,
)

fun testRelease(asset: ReleaseAsset, version: String = "2.0.0"): ReleaseInfo = ReleaseInfo(
  id = "release-$version",
  version = AppVersion.parse(version),
  tagName = "v$version",
  assets = listOf(asset),
)
