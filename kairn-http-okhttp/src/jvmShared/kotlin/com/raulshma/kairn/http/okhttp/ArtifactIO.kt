package com.raulshma.kairn.http.okhttp

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.math.ceil

internal const val ARTIFACT_BUFFER_SIZE = 64 * 1024

internal data class ContentRange(val start: Long, val end: Long, val total: Long) {
  val length: Long get() = end - start + 1
}

internal fun parseContentRange(value: String?): ContentRange? {
  val match = value?.trim()?.let { CONTENT_RANGE.matchEntire(it) } ?: return null
  val start = match.groupValues[1].toLongOrNull() ?: return null
  val end = match.groupValues[2].toLongOrNull() ?: return null
  val total = match.groupValues[3].toLongOrNull() ?: return null
  if (start < 0 || end < start || total <= 0 || end >= total) return null
  return ContentRange(start, end, total)
}

private val CONTENT_RANGE = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

internal fun requiredStorageBytes(sizeBytes: Long, margin: Double): Long {
  require(sizeBytes >= 0)
  require(margin.isFinite() && margin >= 1.0)
  if (sizeBytes == 0L) return 0L
  return ceil(sizeBytes.toDouble() * margin).toLong().coerceAtMost(Long.MAX_VALUE)
}

internal fun sha256File(file: File): String {
  val digest = MessageDigest.getInstance("SHA-256")
  FileInputStream(file).use { input ->
    val buffer = ByteArray(ARTIFACT_BUFFER_SIZE)
    while (true) {
      val count = input.read(buffer)
      if (count < 0) break
      if (count == 0) continue
      digest.update(buffer, 0, count)
    }
  }
  return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun String.isSafeEtag(): Boolean =
  isNotEmpty() && length <= 1024 && none { it == '\r' || it == '\n' || it.code < 0x20 || it.code == 0x7f }
