package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.HttpBody
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateFailure.InvalidConfiguration
import com.raulshma.kairn.core.UpdateFailure.NetworkUnavailable
import com.raulshma.kairn.core.UpdateFailure.Timeout
import com.raulshma.kairn.core.UpdateFailure.VerificationFailed
import com.raulshma.kairn.core.UrlValidator
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

class OkHttpHttpTransport private constructor(
  private val validator: UrlValidator,
  private val client: OkHttpClient,
  private val bodyLimit: Long,
  private val maxRedirects: Int,
  private val ownsClient: Boolean,
) : HttpTransport, AutoCloseable {
  constructor(
    validator: UrlValidator,
    maxMetadataBytes: Long = DEFAULT_METADATA_BYTES,
    maxRedirects: Int = MAX_REDIRECTS,
  ) : this(
    validator = validator,
    client = manualRedirectClient(OkHttpClient()),
    bodyLimit = maxMetadataBytes,
    maxRedirects = maxRedirects,
    ownsClient = true,
  )

  constructor(
    validator: UrlValidator,
    client: OkHttpClient,
    maxMetadataBytes: Long = DEFAULT_METADATA_BYTES,
    maxRedirects: Int = MAX_REDIRECTS,
  ) : this(
    validator = validator,
    client = manualRedirectClient(client),
    bodyLimit = maxMetadataBytes,
    maxRedirects = maxRedirects,
    ownsClient = false,
  )

  init {
    require(bodyLimit > 0)
    require(maxRedirects in 0..MAX_REDIRECTS)
  }

  val maxMetadataBytes: Long get() = bodyLimit

  override suspend fun execute(request: HttpRequest): HttpResponse = try {
    executeInternal(request)
  } catch (failure: CancellationException) {
    throw failure
  } catch (failure: UpdateFailure) {
    throw failure
  } catch (failure: SocketTimeoutException) {
    throw Timeout
  } catch (failure: InterruptedIOException) {
    throw Timeout
  } catch (failure: SSLException) {
    throw NetworkUnavailable
  } catch (failure: IOException) {
    throw NetworkUnavailable
  } catch (failure: IllegalArgumentException) {
    throw InvalidConfiguration(failure.message ?: "Invalid HTTP request")
  }

  private suspend fun executeInternal(request: HttpRequest): HttpResponse {
    val method = request.method.uppercase()
    require(method == "GET" || method == "HEAD") { "Only GET and HEAD requests are supported" }
    var currentUrl = checkedUrl(request.url)
    var currentHeaders = request.headers
    val visited = mutableSetOf<String>()

    for (redirectCount in 0..maxRedirects) {
      val redirectIdentity = currentUrl.newBuilder().fragment(null).build().toString()
      if (!visited.add(redirectIdentity)) {
        throw UpdateFailure.HttpError(HTTP_LOOP_STATUS)
      }
      val okRequest = Request.Builder()
        .url(currentUrl)
        .method(method, null)
        .apply { currentHeaders.forEach { (name, value) -> addHeader(name, value) } }
        .build()
      val response = executeCall(okRequest)
      if (isRedirect(response.code)) {
        val statusCode = response.code
        val location = response.header("Location")
        response.close()
        if (location.isNullOrBlank()) throw UpdateFailure.HttpError(statusCode)
        if (redirectCount == maxRedirects) throw UpdateFailure.HttpError(statusCode)
        val nextUrl = currentUrl.resolve(location)
          ?: throw UpdateFailure.HttpError(statusCode)
        currentHeaders = stripHeadersForNewOrigin(currentHeaders, currentUrl, nextUrl)
        currentUrl = checkedUrl(nextUrl.toString())
        continue
      }

      val headers = response.headers.names().associateWith { name -> response.headers.values(name).joinToString(", ") }
      val result = HttpResponse(response.code, headers, null, response.request.url.toString())
      HttpFailures.forResponse(result)?.let { failure ->
        response.close()
        throw failure
      }
      val declaredLength = result.header("Content-Length")?.toLongOrNull()
      if (method != "HEAD" && declaredLength != null && declaredLength > bodyLimit) {
        response.close()
        throw sizeMismatch()
      }
      val body = LimitedBody(response.body.source(), bodyLimit)
      return HttpResponse(result.statusCode, headers, body, result.requestUrl)
    }
    throw UpdateFailure.HttpError(HTTP_LOOP_STATUS)
  }

  private suspend fun executeCall(request: Request): Response {
    val call = client.newCall(request)
    return try {
      runInterruptible(Dispatchers.IO) { call.execute() }
    } catch (failure: CancellationException) {
      call.cancel()
      throw failure
    } catch (failure: IOException) {
      call.cancel()
      throw failure
    }
  }

  internal fun withBodyLimit(limit: Long): OkHttpHttpTransport = OkHttpHttpTransport(
    validator = validator,
    client = client,
    bodyLimit = maxOf(bodyLimit, limit),
    maxRedirects = maxRedirects,
    ownsClient = false,
  )

  internal fun withValidator(validator: UrlValidator): OkHttpHttpTransport = OkHttpHttpTransport(
    validator = validator,
    client = client,
    bodyLimit = bodyLimit,
    maxRedirects = maxRedirects,
    ownsClient = false,
  )

  override fun close() {
    if (ownsClient) {
      client.dispatcher.executorService.shutdown()
      client.connectionPool.evictAll()
    }
  }

  private fun checkedUrl(rawUrl: String): HttpUrl {
    val url = rawUrl.toHttpUrlOrNull() ?: throw untrustedUrl()
    if (!url.scheme.equals("https", ignoreCase = true) || url.username.isNotEmpty() || url.password.isNotEmpty()) {
      throw untrustedUrl()
    }
    val canonical = url.toString()
    if (!validator.isAllowed(canonical)) throw untrustedUrl()
    return url
  }

  private fun stripHeadersForNewOrigin(headers: Map<String, String>, from: HttpUrl, to: HttpUrl): Map<String, String> {
    if (from.scheme == to.scheme && from.host == to.host && from.port == to.port) return headers
    val sensitive = setOf("authorization", "proxy-authorization", "cookie", "host", "range", "if-range")
    return headers.filterKeys { name -> name.lowercase() !in sensitive }
  }

  private class LimitedBody(
    private val source: BufferedSource,
    private val limit: Long,
  ) : HttpBody {
    private var readBytes = 0L
    private var closed = false

    override suspend fun read(target: ByteArray): Int = try {
      runInterruptible(Dispatchers.IO) {
        if (closed) return@runInterruptible -1
        if (target.isEmpty()) return@runInterruptible 0
        val count = source.read(target)
        if (count < 0) return@runInterruptible -1
        if (count > limit - readBytes) {
          close()
          throw sizeMismatch()
        }
        readBytes += count
        count
      }
    } catch (failure: CancellationException) {
      close()
      throw failure
    }

    override fun close() {
      if (!closed) {
        closed = true
        runCatching { source.close() }
      }
    }
  }

  private fun isRedirect(statusCode: Int): Boolean = statusCode in setOf(301, 302, 303, 307, 308)

  companion object {
    const val MAX_REDIRECTS = 5
    const val DEFAULT_METADATA_BYTES = 2L * 1024 * 1024
    private const val HTTP_LOOP_STATUS = 508

    private fun manualRedirectClient(client: OkHttpClient): OkHttpClient = client.newBuilder()
      .followRedirects(false)
      .followSslRedirects(false)
      .retryOnConnectionFailure(false)
      .build()

    private fun untrustedUrl(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)

    private fun sizeMismatch(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)
  }
}
