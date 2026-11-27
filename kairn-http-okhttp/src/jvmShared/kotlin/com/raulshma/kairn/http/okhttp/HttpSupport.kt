package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateFailure.RateLimited
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal object HttpFailures {
  fun forResponse(response: HttpResponse): UpdateFailure? = when {
    response.statusCode == 429 -> RateLimited(retryAfter(response))
    response.statusCode == 403 && isRateExhausted(response) -> RateLimited(retryAfter(response))
    else -> null
  }

  private fun isRateExhausted(response: HttpResponse): Boolean =
    response.header("X-RateLimit-Remaining")?.trim()?.toLongOrNull() == 0L

  private fun retryAfter(response: HttpResponse): kotlin.time.Duration? {
    response.header("Retry-After")?.trim()?.takeIf(String::isNotEmpty)?.let { value ->
      value.toLongOrNull()?.let { seconds ->
        return if (seconds >= 0) seconds.seconds else null
      }
      val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
      format.timeZone = TimeZone.getTimeZone("GMT")
      format.isLenient = false
      runCatching { format.parse(value)?.time }.getOrNull()?.let { date ->
        return (date - System.currentTimeMillis()).coerceAtLeast(0L).milliseconds
      }
    }
    response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.let { resetEpochSeconds ->
      val nowEpochSeconds = System.currentTimeMillis() / 1_000L
      val delay = if (resetEpochSeconds > nowEpochSeconds) resetEpochSeconds - nowEpochSeconds else 0L
      return delay.seconds
    }
    return null
  }
}
