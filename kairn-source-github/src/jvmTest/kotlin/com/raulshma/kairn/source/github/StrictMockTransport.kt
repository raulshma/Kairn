package com.raulshma.kairn.source.github

import com.raulshma.kairn.core.HttpBody
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.VerificationFailureReason
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockWebServer

/** Test-only strict transport: redirects are followed manually and every hop is validated. */
internal class StrictMockTransport(
  private val server: MockWebServer,
  private val allowedHosts: Set<String> = setOf("localhost", "127.0.0.1"),
) : HttpTransport {
  val requests = mutableListOf<HttpRequest>()
  private val client = OkHttpClient.Builder()
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

  override suspend fun execute(request: HttpRequest): HttpResponse = withContext(Dispatchers.IO) {
    var current = request
    var redirects = 0
    while (true) {
      requests += current
      validate(current.url)
      val call = client.newCall(
        Request.Builder()
          .url(current.url)
          .method(current.method, null)
          .headers(Headers.Builder().apply { current.headers.forEach { (name, value) -> add(name, value) } }.build())
          .build(),
      )
      val response = call.execute()
      if (response.code in setOf(301, 302, 303, 307, 308)) {
        val code = response.code
        val location = response.header("Location")
        response.close()
        if (location == null || ++redirects > 5) {
          throw UpdateFailure.HttpError(if (location == null) code else 508)
        }
        current = current.copy(
          url = response.request.url.resolve(location)?.toString()
            ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL),
        )
        continue
      }
      val source = response.body.source()
      val body = source.let { bufferedSource ->
        object : HttpBody {
          override suspend fun read(target: ByteArray): Int = withContext(Dispatchers.IO) { bufferedSource.read(target) }

          override fun close() = bufferedSource.close()
        }
      }
      return@withContext HttpResponse(
        statusCode = response.code,
        headers = response.headers.toMap(),
        body = body,
        requestUrl = response.request.url.toString(),
      )
    }
    @Suppress("UNREACHABLE_CODE")
    error("unreachable")
  }

  private fun validate(value: String) {
    val url = try {
      value.toHttpUrl()
    } catch (_: IllegalArgumentException) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
    }
    if ((url.scheme != "http" && url.scheme != "https") || url.host !in allowedHosts || url.username.isNotEmpty() || url.password.isNotEmpty()) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
    }
  }

  fun takeRecordedRequest(): okhttp3.mockwebserver.RecordedRequest? =
    server.takeRequest(5, TimeUnit.SECONDS)
}
