package com.raulshma.kairn.core

import kotlin.time.Instant
import kotlinx.serialization.Serializable

enum class ReleaseChannel { STABLE, BETA, ALPHA, ALL }

enum class CheckTrigger { STARTUP, RESUME, MANUAL, PERIODIC }

enum class UpdateUrgency { OPTIONAL, RECOMMENDED, MANDATORY }

enum class PackageFormat { APK, MSI, EXE, DMG, PKG, APPIMAGE, DEB, RPM }

enum class FormFactor { PHONE, TABLET, FOLDABLE, TV, DESKTOP }

@Serializable
data class ReleaseNotes(
  val markdown: String,
  val localized: Map<String, String> = emptyMap(),
)

@Serializable
data class ReleaseAsset(
  val id: String,
  val name: String,
  val downloadUrl: String,
  val sizeBytes: Long,
  val digest: String? = null,
  val contentType: String? = null,
  val format: PackageFormat = PackageFormat.APK,
  val labels: Set<String> = emptySet(),
)

@Serializable
data class ReleaseInfo(
  val id: String,
  val version: AppVersion,
  val tagName: String,
  val publishedAt: Instant? = null,
  val prerelease: Boolean = false,
  val notes: ReleaseNotes? = null,
  val assets: List<ReleaseAsset> = emptyList(),
  val rolloutPercentage: Int = 100,
  val minSupportedVersion: AppVersion? = null,
  val mandatory: Boolean = false,
  val mandatoryDeadline: Instant? = null,
  val htmlUrl: String? = null,
  /** Human-readable release title (GitHub's `name`), useful for channel naming rules. */
  val name: String? = null,
)

data class UpdateEnvironment(
  val currentVersion: AppVersion,
  val supportedFormats: Set<PackageFormat> = setOf(PackageFormat.APK),
  val supportedAbis: List<String> = emptyList(),
  val formFactor: FormFactor = FormFactor.PHONE,
  val locale: String = "en",
  val installationId: String,
)

data class DownloadProgress(
  val bytesRead: Long,
  val totalBytes: Long,
  val bytesPerSecond: Long = 0,
  val etaSeconds: Long? = null,
  val resumed: Boolean = false,
) {
  val fraction: Float get() = if (totalBytes > 0) (bytesRead.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

@Serializable
data class ArtifactRef(
  val assetId: String,
  val version: AppVersion,
  val fileName: String,
)

@Serializable
data class StoredArtifact(
  val ref: ArtifactRef,
  val release: ReleaseInfo,
  val path: String,
  val sizeBytes: Long,
  val digest: String,
  val validatorTag: String,
  val etag: String? = null,
)

data class VerifiedArtifact(
  val stored: StoredArtifact,
)
