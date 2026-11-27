package com.raulshma.kairn.ui.update

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.CheckTrigger
import com.raulshma.kairn.core.DisabledReason
import com.raulshma.kairn.core.InstallPermission
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdatePhase
import com.raulshma.kairn.core.UpdateStage
import com.raulshma.kairn.core.UpdateUrgency
import com.raulshma.kairn.core.VerificationFailureReason
import com.raulshma.kairn.core.VerificationStage
import com.raulshma.kairn.whatsnew.Highlight
import com.raulshma.kairn.whatsnew.HighlightCategory
import com.raulshma.kairn.whatsnew.WhatsNewVersion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.time.Instant

internal enum class UpdateUiMode { BOTTOM_SHEET, DIALOG }

internal fun selectUpdateUiMode(width: Dp): UpdateUiMode =
  if (width >= 600.dp) UpdateUiMode.DIALOG else UpdateUiMode.BOTTOM_SHEET

internal val UpdatePhase.releaseOrNull: ReleaseInfo?
  get() = when (this) {
    is UpdatePhase.Disabled -> null
    is UpdatePhase.Idle -> null
    is UpdatePhase.Checking -> null
    is UpdatePhase.UpToDate -> null
    is UpdatePhase.Available -> release
    is UpdatePhase.Downloading -> release
    is UpdatePhase.Verifying -> release
    is UpdatePhase.PermissionRequired -> release
    is UpdatePhase.ReadyToInstall -> release
    is UpdatePhase.Installing -> release
    is UpdatePhase.Failed -> release
  }

internal fun formatBytes(bytes: Long, locale: Locale = Locale.getDefault()): String {
  if (bytes <= 0L) return "0 B"
  if (bytes < 1_000L) return "$bytes B"
  val units = listOf("KB", "MB", "GB", "TB", "PB")
  var value = bytes.toDouble()
  var unit = units.first()
  for (candidate in units) {
    value /= 1_000.0
    unit = candidate
    if (value < 1_000.0) break
  }
  return String.format(locale, "%.1f %s", value, unit)
}

internal fun formatSpeed(bytesPerSecond: Long, locale: Locale = Locale.getDefault()): String? =
  bytesPerSecond.takeIf { it > 0L }?.let { "${formatBytes(it, locale)}/s" }

internal fun formatEta(seconds: Long?): String? {
  val value = seconds?.takeIf { it > 0L } ?: return null
  fun roundedUp(unit: Long): Long = (value - 1L) / unit + 1L
  return when {
    value < 60L -> "Under a minute"
    value < 3_600L -> "${roundedUp(60L)} min"
    value < 86_400L -> "${roundedUp(3_600L)} hr"
    else -> "${roundedUp(86_400L)} days"
  }
}

internal fun formatPercent(fraction: Float, locale: Locale = Locale.getDefault()): String =
  String.format(locale, "%d%%", (fraction.coerceIn(0f, 1f) * 100f).roundToInt())

internal fun formatTimestamp(value: String?): String? {
  val input = value?.takeIf { it.isNotBlank() } ?: return null
  val millis = runCatching { Instant.parse(input).toEpochMilliseconds() }.getOrNull()
    ?: return input
  return SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(millis))
}

internal fun formatTimestamp(value: Instant?): String? =
  value?.let { SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault()).format(Date(it.toEpochMilliseconds())) }

internal fun formatDisabledReason(reason: DisabledReason): String = when (reason) {
  DisabledReason.DISTRIBUTION_MANAGED -> "Updates are managed by your app distributor."
  DisabledReason.DISABLED_BY_POLICY -> "Updates are turned off by your organization."
  DisabledReason.EXTERNALLY_MANAGED -> "This app is managed outside the update system."
}

internal fun formatCheckTrigger(trigger: CheckTrigger): String = when (trigger) {
  CheckTrigger.STARTUP -> "Started when the app opened"
  CheckTrigger.RESUME -> "Started when the app resumed"
  CheckTrigger.MANUAL -> "Started at your request"
  CheckTrigger.PERIODIC -> "Started by the periodic update check"
}

internal fun formatUrgency(urgency: UpdateUrgency): String = when (urgency) {
  UpdateUrgency.OPTIONAL -> "Optional update"
  UpdateUrgency.RECOMMENDED -> "Recommended update"
  UpdateUrgency.MANDATORY -> "Required update"
}

internal fun formatVerificationStage(stage: VerificationStage): String = when (stage) {
  VerificationStage.SIZE -> "file size"
  VerificationStage.DIGEST -> "checksum"
  VerificationStage.PACKAGE_ID -> "package identity"
  VerificationStage.VERSION -> "version compatibility"
  VerificationStage.SIGNING_CERTIFICATE -> "signing certificate"
}

internal fun formatPermission(permission: InstallPermission): String = when (permission) {
  InstallPermission.UNKNOWN_SOURCES -> "install unknown apps"
}

internal fun formatStage(stage: UpdateStage): String = when (stage) {
  UpdateStage.CHECK -> "check"
  UpdateStage.DOWNLOAD -> "download"
  UpdateStage.VERIFY -> "verification"
  UpdateStage.PERMISSION -> "permission"
  UpdateStage.INSTALL -> "installation"
}

internal fun formatUpdateFailure(failure: UpdateFailure): String = when (failure) {
  UpdateFailure.NetworkUnavailable -> "No network connection. Connect to the internet and try again."
  UpdateFailure.Timeout -> "The update request timed out. Try again."
  is UpdateFailure.HttpError -> "The update server returned HTTP ${failure.statusCode}."
  is UpdateFailure.RateLimited -> {
    val retry = failure.retryAfter?.inWholeSeconds?.takeIf { it > 0L }?.let(::formatEta)
    if (retry == null) {
      "Update requests are temporarily rate limited. Try again later."
    } else {
      "Update requests are temporarily rate limited. Try again in $retry."
    }
  }
  is UpdateFailure.NoCompatibleAsset -> "No compatible update package is available for this device."
  is UpdateFailure.InsufficientStorage ->
    "Not enough storage. ${formatBytes(failure.requiredBytes)} required; " +
      "${formatBytes(failure.availableBytes)} available."
  is UpdateFailure.VerificationFailed -> formatVerificationFailure(failure.reason)
  UpdateFailure.InstallCancelledByUser -> "Installation was cancelled. No update was installed."
  is UpdateFailure.InstallError -> buildString {
    append("Installation failed with code ${failure.platformCode}.")
    failure.platformMessage?.trim()?.takeIf(String::isNotEmpty)?.let { append(' ').append(it) }
  }
  is UpdateFailure.InvalidConfiguration -> "Updates are not configured correctly: ${failure.detail}"
  is UpdateFailure.StorageError -> "The update could not be saved: ${failure.detail}"
  is UpdateFailure.UnknownError -> failure.detail?.trim()?.takeIf(String::isNotEmpty)
    ?: "The update failed for an unknown reason."
}

private fun formatVerificationFailure(reason: VerificationFailureReason): String = when (reason) {
  VerificationFailureReason.MISSING_DIGEST -> "The download is missing its required checksum."
  VerificationFailureReason.INVALID_DIGEST -> "The download has an invalid checksum."
  VerificationFailureReason.SIZE_MISMATCH -> "The downloaded file size does not match the expected size."
  VerificationFailureReason.DIGEST_MISMATCH -> "The downloaded file failed checksum verification."
  VerificationFailureReason.INVALID_SIGNATURE -> "The update package signature is invalid."
  VerificationFailureReason.PACKAGE_ID_MISMATCH -> "The update package belongs to a different app."
  VerificationFailureReason.DOWNGRADE_BLOCKED -> "This version is older than the installed app and cannot be installed."
  VerificationFailureReason.SIGNING_CERTIFICATE_MISMATCH -> "The update was signed by a different certificate."
  VerificationFailureReason.UNTRUSTED_URL -> "The update download URL is not trusted."
}

internal fun updateStatus(phase: UpdatePhase): String = when (phase) {
  is UpdatePhase.Disabled -> formatDisabledReason(phase.reason)
  is UpdatePhase.Idle -> phase.lastCheckedAt?.takeIf(String::isNotBlank)?.let { "Last checked: ${formatTimestamp(it)}" }
    ?: "No update check has completed yet"
  is UpdatePhase.Checking -> "Checking for updates"
  is UpdatePhase.UpToDate -> "Up to date · Version ${phase.current.normalized}"
  is UpdatePhase.Available -> "Update available · Version ${phase.release.version.normalized}"
  is UpdatePhase.Downloading -> "Downloading · ${formatPercent(phase.progress.fraction)}"
  is UpdatePhase.Verifying -> "Verifying · ${formatVerificationStage(phase.stage)}"
  is UpdatePhase.PermissionRequired -> "Permission required"
  is UpdatePhase.ReadyToInstall -> "Ready to install · Version ${phase.release.version.normalized}"
  is UpdatePhase.Installing -> "Installing update"
  is UpdatePhase.Failed -> "Update ${formatStage(phase.stage)} failed"
}

internal fun categoryLabel(category: HighlightCategory): String = when (category) {
  HighlightCategory.FEATURE -> "Feature"
  HighlightCategory.IMPROVEMENT -> "Improvement"
  HighlightCategory.FIX -> "Fix"
  HighlightCategory.SECURITY -> "Security"
  HighlightCategory.BREAKING -> "Breaking change"
  HighlightCategory.OTHER -> "Update"
}

internal fun deduplicateHighlights(highlights: List<Highlight>): List<Highlight> {
  val seen = mutableSetOf<String>()
  return highlights.filter { highlight -> seen.add(highlightDeduplicationKey(highlight.text)) }
}

internal fun mergeVersions(versions: List<WhatsNewVersion>): List<WhatsNewVersion> {
  val merged = LinkedHashMap<String, WhatsNewVersion>()
  versions.forEach { version ->
    val key = version.version.normalized
    val existing = merged[key]
    merged[key] = if (existing == null) {
      version.copy(highlights = deduplicateHighlights(version.highlights))
    } else {
      existing.copy(
        title = version.title ?: existing.title,
        highlights = deduplicateHighlights(existing.highlights + version.highlights),
        publishedAt = version.publishedAt ?: existing.publishedAt,
      )
    }
  }
  return merged.values.sortedWith(compareBy { it.version })
}

internal fun globallyDeduplicatedVersions(versions: List<WhatsNewVersion>): List<WhatsNewVersion> {
  val seen = mutableSetOf<String>()
  return mergeVersions(versions).map { version ->
    version.copy(highlights = version.highlights.filter { highlight ->
      seen.add(highlightDeduplicationKey(highlight.text))
    })
  }
}

internal fun versionSummary(from: AppVersion?, to: AppVersion): String =
  if (from == null) "Updates through ${to.normalized}" else "Updates from ${from.normalized} to ${to.normalized}"

private val Whitespace = Regex("\\s+")

private fun highlightDeduplicationKey(text: String): String =
  text.trim().replace(Whitespace, " ").lowercase()
