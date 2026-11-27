package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateFailure.NetworkUnavailable
import com.raulshma.kairn.core.UrlValidator
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Test

class OkHttpHttpTransportTest : HttpsTestFixture() {
  @Test
  fun executesHttpsAndReadsBody() = runBlocking {
    val bytes = "metadata".encodeToByteArray()
    server.enqueue(response(bytes))
    val transport = OkHttpHttpTransport(localhostValidator, client)

    transport.use {
      val result = it.execute(HttpRequest(url("/metadata"), headers = mapOf("Accept" to "application/json")))
      assertEquals(200, result.statusCode)
      assertEquals(url("/metadata"), result.requestUrl)
      assertContentEquals(bytes, result.readBytes())
      assertEquals("application/json", server.takeRequest().getHeader("Accept"))
    }
  }

  @Test
  fun rejectsCleartextInitialUrl() = runBlocking {
    val transport = OkHttpHttpTransport(localhostValidator, client)
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      transport.execute(HttpRequest("http://localhost:${server.port}/asset"))
    }
    assertEquals(VerificationFailureReason.UNTRUSTED_URL, failure.reason)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun rejectsOffAllowlistInitialUrl() = runBlocking {
    val transport = OkHttpHttpTransport(UrlValidator { false }, client)
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      transport.execute(HttpRequest(url("/asset")))
    }
    assertEquals(VerificationFailureReason.UNTRUSTED_URL, failure.reason)
    assertEquals(0, server.requestCount)
  }

  @Test
  fun validatesAndManuallyFollowsEveryRedirect() = runBlocking {
    server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/next"))
    server.enqueue(response("done".encodeToByteArray()))
    val validated = mutableListOf<String>()
    val validator = UrlValidator { url ->
      validated += url
      url.toHttpUrlOrNull()?.host == "localhost"
    }
    val redirectingClient = client.newBuilder().followRedirects(true).followSslRedirects(true).build()

    val result = OkHttpHttpTransport(validator, redirectingClient).use {
      it.execute(HttpRequest(url("/start")))
    }

    assertEquals("done", result.readBytes().decodeToString())
    assertEquals(listOf(url("/start"), url("/next")), validated)
    assertEquals(2, server.requestCount)
  }

  @Test
  fun rejectsCleartextRedirect() = runBlocking {
    server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "http://localhost:${server.port}/clear"))
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/start")))
    }
    assertEquals(VerificationFailureReason.UNTRUSTED_URL, failure.reason)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun rejectsOffAllowlistRedirectBeforeFollowingIt() = runBlocking {
    server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "https://evil.example/asset"))
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/start")))
    }
    assertEquals(VerificationFailureReason.UNTRUSTED_URL, failure.reason)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun detectsRedirectLoopsIgnoringFragments() = runBlocking {
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse =
        MockResponse().setResponseCode(302).setHeader("Location", "/loop#next")
    }
    val failure = assertFailsWith<UpdateFailure.HttpError> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/loop#start")))
    }
    assertEquals(508, failure.statusCode)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun followsAtMostFiveRedirects() = runBlocking {
    repeat(6) { index ->
      server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/r${index + 1}"))
    }
    server.enqueue(response("unreachable".encodeToByteArray()))
    val failure = assertFailsWith<UpdateFailure.HttpError> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/r0")))
    }
    assertEquals(302, failure.statusCode)
    assertEquals(6, server.requestCount)
  }

  @Test
  fun allowsExactlyFiveRedirects() = runBlocking {
    repeat(5) { index ->
      server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/r${index + 1}"))
    }
    server.enqueue(response("done".encodeToByteArray()))
    val result = OkHttpHttpTransport(localhostValidator, client).use {
      it.execute(HttpRequest(url("/r0")))
    }
    assertEquals("done", result.readBytes().decodeToString())
    assertEquals(6, server.requestCount)
  }

  @Test
  fun returnsNotModifiedAndForbiddenResponsesToCaller() = runBlocking {
    server.enqueue(MockResponse().setResponseCode(304))
    server.enqueue(MockResponse().setResponseCode(403))
    val transport = OkHttpHttpTransport(localhostValidator, client)

    transport.use {
      assertEquals(304, it.execute(HttpRequest(url("/304"))).statusCode)
      assertEquals(403, it.execute(HttpRequest(url("/403"))).statusCode)
    }
  }

  @Test
  fun mapsRateLimitAndRetryAfterToTypedFailure() = runBlocking {
    server.enqueue(
      MockResponse()
        .setResponseCode(429)
        .setHeader("Retry-After", "7")
        .setHeader("X-RateLimit-Remaining", "0"),
    )
    val failure = assertFailsWith<UpdateFailure.RateLimited> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/limited")))
    }
    assertEquals(7.seconds, failure.retryAfter)
  }

  @Test
  fun mapsRateExhaustedForbiddenToTypedFailure() = runBlocking {
    server.enqueue(
      MockResponse()
        .setResponseCode(403)
        .setHeader("X-RateLimit-Remaining", "0")
        .setHeader("Retry-After", "3"),
    )
    val failure = assertFailsWith<UpdateFailure.RateLimited> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/limited")))
    }
    assertEquals(3.seconds, failure.retryAfter)
  }

  @Test
  fun parsesRateLimitResetAndHttpDateHeaders() = runBlocking {
    val dateFormat = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
    dateFormat.timeZone = TimeZone.getTimeZone("GMT")
    val retryDate = dateFormat.format(Date(System.currentTimeMillis() + 10_000))
    val reset = System.currentTimeMillis() / 1_000L + 9
    server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", retryDate))
    server.enqueue(MockResponse().setResponseCode(403).setHeader("X-RateLimit-Remaining", "0").setHeader("X-RateLimit-Reset", reset.toString()))
    val transport = OkHttpHttpTransport(localhostValidator, client)

    val dateFailure = assertFailsWith<UpdateFailure.RateLimited> { transport.execute(HttpRequest(url("/date"))) }
    val resetFailure = assertFailsWith<UpdateFailure.RateLimited> { transport.execute(HttpRequest(url("/reset"))) }

    val dateRetry = assertNotNull(dateFailure.retryAfter)
    val resetRetry = assertNotNull(resetFailure.retryAfter)
    assertTrue(dateRetry in 8.seconds..10.seconds)
    assertTrue(resetRetry in 8.seconds..9.seconds)
  }

  @Test
  fun rejectsDeclaredMetadataOverLimit() = runBlocking {
    server.enqueue(response(ByteArray(32)))
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      OkHttpHttpTransport(localhostValidator, client, maxMetadataBytes = 16).execute(HttpRequest(url("/large")))
    }
    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
  }

  @Test
  fun rejectsChunkedMetadataOverLimitWhileReading() = runBlocking {
    server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(48)), 8))
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      OkHttpHttpTransport(localhostValidator, client, maxMetadataBytes = 16).use { transport ->
        transport.execute(HttpRequest(url("/chunked"))).readBytes()
      }
    }
    assertEquals(VerificationFailureReason.SIZE_MISMATCH, failure.reason)
  }

  @Test
  fun mapsConnectionFailureToNetworkUnavailable() = runBlocking {
    server.shutdown()
    val failure = assertFailsWith<NetworkUnavailable> {
      OkHttpHttpTransport(localhostValidator, client).execute(HttpRequest(url("/offline")))
    }
    assertTrue(failure === NetworkUnavailable)
  }

  private suspend fun HttpResponse.readBytes(): ByteArray = use { response ->
    val output = ByteArrayOutputStream()
    val body = requireNotNull(response.body)
    val buffer = ByteArray(ARTIFACT_BUFFER_SIZE)
    while (true) {
      val count = body.read(buffer)
      if (count < 0) break
      output.write(buffer, 0, count)
    }
    output.toByteArray()
  }
}
