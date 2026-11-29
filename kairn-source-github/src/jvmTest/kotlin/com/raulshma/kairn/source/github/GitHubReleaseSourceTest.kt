package com.raulshma.kairn.source.github

import com.raulshma.kairn.core.ChannelFilter
import com.raulshma.kairn.core.ChannelSelector
import com.raulshma.kairn.core.Clock
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.ReleaseChannel
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.StorageKeys
import com.raulshma.kairn.core.StorageSnapshot
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateStorage
import com.raulshma.kairn.core.UrlValidator
import com.raulshma.kairn.core.VerificationFailureReason
import com.raulshma.kairn.http.okhttp.OkHttpHttpTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

private val NOW = Instant.parse("2026-01-01T00:00:00Z")
private const val DIGEST = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
private const val OTHER_DIGEST = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

private data class AssetSpec(
  val name: String,
  val url: String,
  val id: Long = 10,
  val digest: String? = DIGEST,
  val size: Long = 4,
)

class GitHubReleaseSourceTest {
  @Test
  fun stableLatestParsesSnakeCaseAnd304ReturnsValidatedCache() = runTest {
    withServer { server, transport, storage ->
      val body = releaseJson(notes = "## Snake case")
      server.respondWith(
        MockResponse()
          .setResponseCode(200)
          .setHeader("ETag", "\"release-v1\"")
          .setHeader("Last-Modified", "Thu, 01 Jan 2026 00:00:00 GMT")
          .setHeader("X-RateLimit-Remaining", "42")
          .setBody(body),
        MockResponse().setResponseCode(304).setHeader("X-RateLimit-Remaining", "41"),
      )
      val source = source(server, transport, storage)

      val first = source.fetch(ReleaseChannel.STABLE).single()
      assertEquals("1.2.3", first.version.raw)
      assertEquals("v1.2.3", first.tagName)
      assertEquals(NOW, first.publishedAt)
      assertEquals("## Snake case", first.notes?.markdown)
      assertEquals(PackageFormat.APK, first.assets.single().format)
      assertEquals(DIGEST, first.assets.single().digest)
      val firstRequest = requireNotNull(transport.takeRecordedRequest())
      assertEquals("/repos/caller-owner/caller-repo/releases/latest", firstRequest.path)
      assertEquals("application/vnd.github+json", firstRequest.getHeader("Accept"))
      assertEquals("\"release-v1\"", storage.snapshot[StorageKeys.GITHUB_ETAG])
      assertEquals("Thu, 01 Jan 2026 00:00:00 GMT", storage.snapshot[StorageKeys.GITHUB_LAST_MODIFIED])
      assertNotNull(storage.snapshot[StorageKeys.GITHUB_CACHE])

      val second = source.fetch(ReleaseChannel.STABLE).single()
      assertEquals(first, second)
      val secondRequest = requireNotNull(transport.takeRecordedRequest())
      assertEquals("\"release-v1\"", secondRequest.getHeader("If-None-Match"))
      assertEquals("Thu, 01 Jan 2026 00:00:00 GMT", secondRequest.getHeader("If-Modified-Since"))
      assertTrue(storage.snapshot.values.getValue(StorageKeys.GITHUB_CACHE).contains("\"rateLimitRemaining\":41"))
      assertEquals(2, server.requestCount)
    }
  }

  @Test
  fun productionTransportSupportsConditionalAndMissingReleaseResponses() = runTest {
    val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    val certificates = HandshakeCertificates.Builder()
      .heldCertificate(certificate)
      .addTrustedCertificate(certificate.certificate)
      .build()
    val server = MockWebServer()
    val client = OkHttpClient.Builder()
      .sslSocketFactory(certificates.sslSocketFactory(), certificates.trustManager)
      .build()
    server.useHttps(certificates.sslSocketFactory(), false)
    server.start()
    val transport = OkHttpHttpTransport(
      validator = UrlValidator { it.toHttpUrlOrNull()?.host == "localhost" },
      client = client,
    )
    try {
      server.respondWith(
        MockResponse().setHeader("ETag", "\"release-v1\"").setBody(releaseJson()),
        MockResponse().setResponseCode(304),
        MockResponse().setResponseCode(404),
      )
      val storage = MemoryStorage()
      val source = source(server, transport, storage)

      assertEquals("1.2.3", source.fetch(ReleaseChannel.STABLE).single().version.raw)
      assertEquals("1.2.3", source.fetch(ReleaseChannel.STABLE).single().version.raw)
      assertTrue(source.fetch(ReleaseChannel.STABLE).isEmpty())
      server.takeRequest()
      assertEquals("\"release-v1\"", server.takeRequest().getHeader("If-None-Match"))
      server.takeRequest()
      assertNull(storage.snapshot[StorageKeys.GITHUB_CACHE])
      assertEquals(3, server.requestCount)
    } finally {
      transport.close()
      client.dispatcher.executorService.shutdown()
      client.connectionPool.evictAll()
      server.shutdown()
    }
  }

  @Test
  fun prereleaseFetchPaginatesAndFiltersWithoutLosingStableFallback() = runTest {
    withServer { server, transport, storage ->
      val next = server.url("/repos/caller-owner/caller-repo/releases?per_page=2&page=2")
      server.respondWith(
        MockResponse()
          .setHeader("Link", "<$next>; rel=\"next\"")
          .setBody(
            buildJsonArray {
              addRelease(1, "2.1.0-beta.1", prerelease = true)
              addRelease(2, "3.0.0-alpha.1", prerelease = true)
            }.toString(),
          ),
        MockResponse().setBody(
          buildJsonArray {
            addRelease(3, "2.0.0")
            addRelease(4, "2.2.0-beta.2", prerelease = true)
          }.toString(),
        ),
      )
      val source = source(
        server,
        transport,
        storage,
        config = GitHubReleaseConfig(
          apiBaseUrl = server.url("/").toString(),
          allowedApiHosts = setOf("localhost"),
          perPage = 2,
          maxPages = 3,
        ),
      )

      val releases = source.fetch(ReleaseChannel.BETA)
      assertEquals(listOf("2.1.0-beta.1", "2.0.0", "2.2.0-beta.2"), releases.map { it.version.raw })
      assertEquals("1", requireNotNull(requireNotNull(transport.takeRecordedRequest()).requestUrl).queryParameter("page"))
      assertEquals("2", requireNotNull(requireNotNull(transport.takeRecordedRequest()).requestUrl).queryParameter("page"))
      assertEquals(2, server.requestCount)
    }
  }

  @Test
  fun paginationStopsAtHardConfiguredPageBound() = runTest {
    withServer { server, transport, storage ->
      server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val requestUrl = requireNotNull(request.requestUrl)
          val page = requireNotNull(requestUrl.queryParameter("page")).toInt()
          val next = server.url("${requestUrl.encodedPath}?per_page=1&page=${page + 1}")
          return MockResponse()
            .setHeader("Link", "<$next>; rel=\"next\"")
            .setBody(buildJsonArray { addRelease(page.toLong(), "1.0.$page-beta.1", prerelease = true) }.toString())
        }
      }
      val source = source(
        server,
        transport,
        storage,
        config = GitHubReleaseConfig(
          apiBaseUrl = server.url("/").toString(),
          allowedApiHosts = setOf("localhost"),
          perPage = 1,
          maxPages = 2,
        ),
      )

      assertEquals(2, source.fetch(ReleaseChannel.ALPHA).size)
      assertEquals(2, server.requestCount)
    }
  }

  @Test
  fun forbiddenAndTooManyRequestsMapRetryAfter() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(
        MockResponse()
          .setResponseCode(403)
          .setHeader("X-RateLimit-Remaining", "0")
          .setHeader("Retry-After", "120"),
        MockResponse().setResponseCode(429).setHeader("Retry-After", "45"),
      )
      val source = source(server, transport, storage)

      assertEquals(120.seconds, assertFailsWith<UpdateFailure.RateLimited> { source.fetch(ReleaseChannel.STABLE) }.retryAfter)
      assertEquals(45.seconds, assertFailsWith<UpdateFailure.RateLimited> { source.fetch(ReleaseChannel.STABLE) }.retryAfter)
      assertEquals(2, server.requestCount)
    }
  }

  @Test
  fun retryAfterHttpDateAndRateLimitResetUseInjectedClock() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(
        MockResponse().setResponseCode(403).setHeader("Retry-After", "Thu, 01 Jan 2026 00:02:00 GMT"),
        MockResponse()
          .setResponseCode(429)
          .setHeader("X-RateLimit-Reset", (NOW.epochSeconds + 90).toString()),
      )
      val source = source(server, transport, storage)

      assertEquals(120.seconds, assertFailsWith<UpdateFailure.RateLimited> { source.fetch(ReleaseChannel.STABLE) }.retryAfter)
      assertEquals(90.seconds, assertFailsWith<UpdateFailure.RateLimited> { source.fetch(ReleaseChannel.STABLE) }.retryAfter)
    }
  }

  @Test
  fun chunkedOversizedMetadataIsRejected() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(MockResponse().setChunkedBody(releaseJson() + " ".repeat(1024), 7))
      val source = source(server, transport, storage, maxMetadataBytes = 64)

      assertFailsWith<UpdateFailure.InvalidConfiguration> { source.fetch(ReleaseChannel.STABLE) }
    }
  }

  @Test
  fun sha256sumsDigestIsFoundAfterStrictDownloadRedirect() = runTest {
    withServer { server, transport, storage ->
      val assetUrl = server.url("/downloads/app-release.apk").toString()
      val checksumUrl = server.url("/downloads/SHA256SUMS").toString()
      val body = releaseJson(
        assets = listOf(
          AssetSpec("app-release.apk", assetUrl, digest = null),
          AssetSpec("SHA256SUMS", checksumUrl, id = 11, digest = null),
        ),
      )
      server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
          "/repos/caller-owner/caller-repo/releases/latest" -> MockResponse().setBody(body)
          "/downloads/SHA256SUMS" -> MockResponse().setResponseCode(302).setHeader("Location", "/asset-host/checksums.txt")
          "/asset-host/checksums.txt" -> MockResponse().setBody("$DIGEST  app-release.apk\n$OTHER_DIGEST  other.apk\n")
          else -> MockResponse().setResponseCode(404)
        }
      }
      val source = source(
        server,
        transport,
        storage,
        config = GitHubReleaseConfig(
          apiBaseUrl = server.url("/").toString(),
          allowedApiHosts = setOf("localhost", "127.0.0.1"),
          accessToken = "test-token",
        ),
      )

      assertEquals(DIGEST, source.fetch(ReleaseChannel.STABLE).single().assets.single().digest)
      assertTrue(transport.requests.any { it.url.endsWith("/asset-host/checksums.txt") })
      assertEquals("text/plain", transport.requests.first { it.url.endsWith("/SHA256SUMS") }.headers["Accept"])
      assertEquals("Bearer test-token", transport.requests.first().headers["Authorization"])
      assertTrue(transport.requests.drop(1).all { "Authorization" !in it.headers })
    }
  }

  @Test
  fun perAssetBareDigestSidecarIsAccepted() = runTest {
    withServer { server, transport, storage ->
      val assetUrl = server.url("/downloads/app.apk").toString()
      val sidecarUrl = server.url("/downloads/app.apk.sha256").toString()
      val body = releaseJson(
        assets = listOf(
          AssetSpec("app.apk", assetUrl, digest = null),
          AssetSpec("app.apk.sha256", sidecarUrl, id = 11, digest = null),
        ),
      )
      server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
          "/repos/caller-owner/caller-repo/releases/latest" -> MockResponse().setBody(body)
          "/downloads/app.apk.sha256" -> MockResponse().setBody("SHA256:${DIGEST.uppercase()}\n")
          else -> MockResponse().setResponseCode(404)
        }
      }

      assertEquals(DIGEST, source(server, transport, storage).fetch(ReleaseChannel.STABLE).single().assets.single().digest)
    }
  }

  @Test
  fun missingDigestFailsClosed() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(
        MockResponse().setBody(
          releaseJson(assets = listOf(AssetSpec("app.apk", "https://github.com/caller-owner/caller-repo/releases/download/v1.2.3/app.apk", digest = null))),
        ),
      )

      val failure = assertFailsWith<UpdateFailure.VerificationFailed> { source(server, transport, storage).fetch(ReleaseChannel.STABLE) }
      assertEquals(VerificationFailureReason.MISSING_DIGEST, failure.reason)
    }
  }

  @Test
  fun invalidNativeDigestDoesNotFallBackOrFailOpen() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(
        MockResponse().setBody(
          releaseJson(assets = listOf(AssetSpec("app.apk", "https://github.com/o/r/releases/download/v1.2.3/app.apk", digest = "sha512:not-sha256"))),
        ),
      )

      val failure = assertFailsWith<UpdateFailure.VerificationFailed> { source(server, transport, storage).fetch(ReleaseChannel.STABLE) }
      assertEquals(VerificationFailureReason.INVALID_DIGEST, failure.reason)
    }
  }

  @Test
  fun checksumLookupRequiresExactFilename() = runTest {
    withServer { server, transport, storage ->
      val assetUrl = server.url("/downloads/app.apk").toString()
      val checksumUrl = server.url("/downloads/checksums.txt").toString()
      val body = releaseJson(
        assets = listOf(
          AssetSpec("app.apk", assetUrl, digest = null),
          AssetSpec("checksums.txt", checksumUrl, id = 11, digest = null),
        ),
      )
      server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
          "/repos/caller-owner/caller-repo/releases/latest" -> MockResponse().setBody(body)
          "/downloads/checksums.txt" -> MockResponse().setBody("$DIGEST  ./app.apk\n$OTHER_DIGEST  other/app.apk\n")
          else -> MockResponse().setResponseCode(404)
        }
      }

      val failure = assertFailsWith<UpdateFailure.VerificationFailed> { source(server, transport, storage).fetch(ReleaseChannel.STABLE) }
      assertEquals(VerificationFailureReason.MISSING_DIGEST, failure.reason)
    }
  }

  @Test
  fun invalidExactChecksumEntryYieldsInvalidDigest() = runTest {
    withServer { server, transport, storage ->
      val assetUrl = server.url("/downloads/app.apk").toString()
      val checksumUrl = server.url("/downloads/SHA256SUMS").toString()
      val body = releaseJson(
        assets = listOf(
          AssetSpec("app.apk", assetUrl, digest = null),
          AssetSpec("SHA256SUMS", checksumUrl, id = 11, digest = null),
        ),
      )
      server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
          "/repos/caller-owner/caller-repo/releases/latest" -> MockResponse().setBody(body)
          "/downloads/SHA256SUMS" -> MockResponse().setBody("not-a-digest  app.apk\n")
          else -> MockResponse().setResponseCode(404)
        }
      }

      val failure = assertFailsWith<UpdateFailure.VerificationFailed> { source(server, transport, storage).fetch(ReleaseChannel.STABLE) }
      assertEquals(VerificationFailureReason.INVALID_DIGEST, failure.reason)
    }
  }

  @Test
  fun malformedJsonYieldsTypedFailure() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(MockResponse().setBody("{ definitely not json"))

      assertFailsWith<UpdateFailure.InvalidConfiguration> { source(server, transport, storage).fetch(ReleaseChannel.STABLE) }
    }
  }

  @Test
  fun invalidCachedDigestIsNeverReturnedFor304() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(MockResponse().setHeader("ETag", "\"v1\"").setBody(releaseJson()), MockResponse().setResponseCode(304))
      val source = source(server, transport, storage)
      source.fetch(ReleaseChannel.STABLE)
      val encoded = storage.snapshot.values.getValue(StorageKeys.GITHUB_CACHE)
        .replace("\"digest\":\"$DIGEST\"", "\"digest\":null")
      storage.write(storage.snapshot.with(StorageKeys.GITHUB_CACHE, encoded))

      assertFailsWith<UpdateFailure.NetworkUnavailable> { source.fetch(ReleaseChannel.STABLE) }
      assertNull(requireNotNull(transport.takeRecordedRequest()).getHeader("If-None-Match"))
      assertNull(requireNotNull(transport.takeRecordedRequest()).getHeader("If-None-Match"))
    }
  }

  @Test
  fun untrustedDownloadRedirectIsRejectedBeforeNetworkAccess() = runTest {
    withServer { server, transport, storage ->
      val assetUrl = server.url("/downloads/app.apk").toString()
      val checksumUrl = server.url("/downloads/SHA256SUMS").toString()
      val body = releaseJson(
        assets = listOf(
          AssetSpec("app.apk", assetUrl, digest = null),
          AssetSpec("SHA256SUMS", checksumUrl, id = 11, digest = null),
        ),
      )
      server.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
          "/repos/caller-owner/caller-repo/releases/latest" -> MockResponse().setBody(body)
          "/downloads/SHA256SUMS" -> MockResponse().setResponseCode(302).setHeader("Location", "http://example.com/checksums.txt")
          else -> MockResponse().setResponseCode(404)
        }
      }

      val failure = assertFailsWith<UpdateFailure.VerificationFailed> { source(server, transport, storage).fetch(ReleaseChannel.STABLE) }
      assertEquals(VerificationFailureReason.UNTRUSTED_URL, failure.reason)
      assertEquals(2, server.requestCount)
    }
  }

  @Test
  fun localhostApiRequiresExplicitInternalTestConstructor() = runTest {
    withServer { server, transport, storage ->
      val config = GitHubReleaseConfig(apiBaseUrl = server.url("/").toString(), allowedApiHosts = setOf("localhost"))

      assertFailsWith<UpdateFailure.InvalidConfiguration> {
        GitHubReleaseSource(
          owner = "caller-owner",
          repository = "caller-repo",
          http = transport,
          config = config,
          storage = storage,
        )
      }
      assertFailsWith<UpdateFailure.InvalidConfiguration> {
        GitHubReleaseSource(
          owner = "caller-owner",
          repository = "caller-repo",
          http = transport,
          config = GitHubReleaseConfig(apiBaseUrl = "https://not-allowlisted.example"),
          storage = storage,
        )
      }
      GitHubReleaseSource(
        owner = "caller-owner",
        repository = "caller-repo",
        http = transport,
        config = GitHubReleaseConfig(apiBaseUrl = "https://ghe.example/api/v3", allowedApiHosts = setOf("ghe.example")),
        storage = storage,
      )
      assertEquals(0, server.requestCount)
    }
  }

  @Test
  fun allChannelKeepsPrereleasesWithoutAlphaBetaToken() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(MockResponse().setResponseCode(200).setBody(releasePage(releaseJson(version = "0.0.4", prerelease = true))))
      val releases = source(server, transport, storage).fetch(ReleaseChannel.ALL)
      assertEquals("0.0.4", releases.single().version.raw)
      assertEquals(true, releases.single().prerelease)
      val request = requireNotNull(transport.takeRecordedRequest())
      assertEquals("/repos/caller-owner/caller-repo/releases?per_page=100&page=1", request.path)
    }
  }

  @Test
  fun sourceChannelPatternAndSelectorsApplyWhileReading() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(
        MockResponse().setResponseCode(200).setBody(releaseJson(version = "0.0.4", prerelease = true, releaseName = "Nightly build")),
        MockResponse().setResponseCode(200).setBody(releasePage(releaseJson(version = "0.0.4", prerelease = true, releaseName = "Nightly build"))),
      )
      val byPattern = source(
        server,
        transport,
        storage,
        config = GitHubReleaseConfig(
          apiBaseUrl = server.url("/").toString(),
          allowedApiHosts = setOf("localhost", "127.0.0.1"),
          channelPattern = ".*",
        ),
      ).fetch(ReleaseChannel.STABLE)
      assertEquals("0.0.4", byPattern.single().version.raw)

      val byName = source(
        server,
        transport,
        storage,
        config = GitHubReleaseConfig(
          apiBaseUrl = server.url("/").toString(),
          allowedApiHosts = setOf("localhost", "127.0.0.1"),
          channelSelectors = mapOf(
            ReleaseChannel.ALPHA to ChannelSelector(includePrereleases = true, releaseNamePattern = "Nightly"),
          ),
        ),
      ).fetch(ReleaseChannel.ALPHA)
      assertEquals("Nightly build", byName.single().name)
    }
  }

  @Test
  fun sourceChannelFilterOverridesDeclarativeRules() = runTest {
    withServer { server, transport, storage ->
      server.respondWith(MockResponse().setResponseCode(200).setBody(releasePage(releaseJson(version = "0.0.4", prerelease = true))))
      val releases = source(
        server,
        transport,
        storage,
        config = GitHubReleaseConfig(
          apiBaseUrl = server.url("/").toString(),
          allowedApiHosts = setOf("localhost", "127.0.0.1"),
          channelFilter = ChannelFilter { _, _ -> false },
        ),
      ).fetch(ReleaseChannel.ALL)
      assertTrue(releases.isEmpty())
    }
  }

  private fun source(
    server: MockWebServer,
    transport: HttpTransport,
    storage: MemoryStorage,
    maxMetadataBytes: Long = 2048,
    config: GitHubReleaseConfig = GitHubReleaseConfig(
      apiBaseUrl = server.url("/").toString(),
      allowedApiHosts = setOf("localhost", "127.0.0.1"),
    ),
  ): GitHubReleaseSource = GitHubReleaseSource(
    owner = "caller-owner",
    repository = "caller-repo",
    http = transport,
    security = SecurityConfig(
      maxMetadataBytes = maxMetadataBytes,
      allowedDownloadHosts = setOf("github.com", "api.github.com", "localhost", "127.0.0.1"),
    ),
    config = config,
    clock = Clock { NOW },
    metadataCache = null,
    storage = storage,
    allowLoopbackForTests = true,
  )

  private fun releasePage(vararg releases: String): String = releases.joinToString(",", "[", "]")

  private fun releaseJson(
    id: Long = 1,
    version: String = "1.2.3",
    prerelease: Boolean = false,
    notes: String = "Notes",
    releaseName: String? = null,
    assets: List<AssetSpec> = listOf(
      AssetSpec(
        "app-release.apk",
        "https://github.com/caller-owner/caller-repo/releases/download/v$version/app-release.apk",
      ),
    ),
  ): String = buildJsonObject {
    put("id", id)
    put("tag_name", "v$version")
    releaseName?.let { put("name", it) }
    put("published_at", NOW.toString())
    put("prerelease", prerelease)
    put("draft", false)
    put("body", notes)
    put("html_url", "https://github.com/caller-owner/caller-repo/releases/tag/v$version")
    put(
      "assets",
      buildJsonArray {
        assets.forEach { asset ->
          add(
            buildJsonObject {
              put("id", asset.id)
              put("name", asset.name)
              put("browser_download_url", asset.url)
              put("size", asset.size)
              asset.digest?.let { put("digest", it) }
              put("content_type", "application/vnd.android.package-archive")
            },
          )
        }
      },
    )
  }.toString()

  private fun kotlinx.serialization.json.JsonArrayBuilder.addRelease(
    id: Long,
    version: String,
    prerelease: Boolean = false,
  ) {
    add(Json.parseToJsonElement(releaseJson(id, version, prerelease)))
  }

  private suspend fun withServer(
    block: suspend (MockWebServer, StrictMockTransport, MemoryStorage) -> Unit,
  ) {
    val server = MockWebServer()
    server.start()
    try {
      block(server, StrictMockTransport(server), MemoryStorage())
    } finally {
      server.shutdown()
    }
  }

  private fun MockWebServer.respondWith(vararg responses: MockResponse) {
    val queue = ArrayDeque(responses.toList())
    dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse = queue.removeFirst()
    }
  }
}

private class MemoryStorage(initial: StorageSnapshot = StorageSnapshot()) : UpdateStorage {
  var snapshot: StorageSnapshot = initial

  override suspend fun read(): StorageSnapshot = snapshot

  override suspend fun write(snapshot: StorageSnapshot) {
    this.snapshot = snapshot
  }

  override suspend fun <T> transaction(block: (StorageSnapshot) -> Pair<StorageSnapshot, T>): T {
    val (updated, result) = block(snapshot)
    snapshot = updated
    return result
  }
}
