package com.raulshma.kairn.source.github

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.ReleaseNotes
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal data class GitHubAssetLocation(val name: String, val downloadUrl: String)

internal data class GitHubParsedRelease(
  val release: ReleaseInfo,
  val assetLocations: List<GitHubAssetLocation>,
)

internal data class GitHubReleasePage(
  val releases: List<GitHubParsedRelease>,
  val rawCount: Int,
)

@Serializable
private data class GitHubReleaseDto(
  val id: Long,
  @SerialName("tag_name") val tagName: String,
  val name: String? = null,
  @SerialName("published_at") val publishedAt: String? = null,
  val prerelease: Boolean = false,
  val draft: Boolean = false,
  val body: String? = null,
  @SerialName("html_url") val htmlUrl: String? = null,
  val assets: List<GitHubAssetDto> = emptyList(),
)

@Serializable
private data class GitHubAssetDto(
  val id: Long,
  val name: String,
  @SerialName("browser_download_url") val downloadUrl: String,
  val size: Long,
  val digest: String? = null,
  @SerialName("content_type") val contentType: String? = null,
  val label: String? = null,
)

private val GITHUB_JSON = Json { ignoreUnknownKeys = true }

internal fun parseGitHubReleasePage(encoded: String): GitHubReleasePage =
  parseGitHubDtos(GITHUB_JSON.decodeFromString(encoded))

internal fun parseGitHubLatest(encoded: String): GitHubReleasePage =
  parseGitHubDtos(listOf(GITHUB_JSON.decodeFromString(encoded)))

private fun parseGitHubDtos(dtos: List<GitHubReleaseDto>): GitHubReleasePage {
  val published = dtos.filterNot(GitHubReleaseDto::draft)
  val releases = published.map { dto ->
    if (dto.id <= 0 || dto.assets.map(GitHubAssetDto::id).any { it <= 0 }) {
      throw IllegalArgumentException("GitHub IDs must be positive")
    }
    val names = dto.assets.map(GitHubAssetDto::name)
    if (names.any { !isSafeAssetName(it) } || names.distinct().size != names.size) {
      throw IllegalArgumentException("Invalid or duplicate GitHub asset name")
    }
    val version = AppVersion.parse(dto.tagName)
    val assets = dto.assets.mapNotNull { asset -> asset.toReleaseAsset() }
    if (assets.map(ReleaseAsset::id).distinct().size != assets.size) {
      throw IllegalArgumentException("Duplicate GitHub asset ID")
    }
    GitHubParsedRelease(
      release = ReleaseInfo(
        id = dto.id.toString(),
        version = version,
        tagName = dto.tagName,
        publishedAt = dto.publishedAt?.let(Instant::parse),
        prerelease = dto.prerelease,
        notes = dto.body?.let { ReleaseNotes(it) },
        assets = assets,
        htmlUrl = dto.htmlUrl,
        name = dto.name,
      ),
      assetLocations = dto.assets.map { GitHubAssetLocation(it.name, it.downloadUrl) },
    )
  }
  if (releases.map { it.release.id }.distinct().size != releases.size ||
    releases.map { it.release.version.normalized }.distinct().size != releases.size
  ) {
    throw IllegalArgumentException("Duplicate GitHub release")
  }
  return GitHubReleasePage(releases, dtos.size)
}

private fun GitHubAssetDto.toReleaseAsset(): ReleaseAsset? {
  val format = packageFormat(name) ?: return null
  if (size <= 0 || downloadUrl.isBlank()) throw IllegalArgumentException("Invalid GitHub asset metadata")
  return ReleaseAsset(
    id = id.toString(),
    name = name,
    downloadUrl = downloadUrl,
    sizeBytes = size,
    digest = digest,
    contentType = contentType,
    format = format,
    labels = label?.trim()?.takeIf(String::isNotEmpty)?.let(::setOf).orEmpty(),
  )
}

internal fun isSafeAssetName(name: String): Boolean =
  name.isNotBlank() && name.none { it == '/' || it == '\\' || it.isISOControl() }

internal fun packageFormat(name: String): PackageFormat? = when (name.substringAfterLast('.').lowercase()) {
  "apk" -> PackageFormat.APK
  "msi" -> PackageFormat.MSI
  "exe" -> PackageFormat.EXE
  "dmg" -> PackageFormat.DMG
  "pkg" -> PackageFormat.PKG
  "appimage" -> PackageFormat.APPIMAGE
  "deb" -> PackageFormat.DEB
  "rpm" -> PackageFormat.RPM
  else -> null
}

internal fun normalizeSha256(value: String): String? {
  val trimmed = value.trim()
  val hex = when {
    trimmed.startsWith("sha256:", ignoreCase = true) -> trimmed.substring(7)
    else -> trimmed
  }
  if (hex.length != 64 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
  return hex.lowercase()
}

internal data class GitHubChecksumEntry(val fileName: String?, val digest: String)

/** Parses sha256sum/BSD SHA256 formats without normalizing or guessing the associated filename. */
internal fun parseChecksumEntries(encoded: String): List<GitHubChecksumEntry> {
  val entries = mutableListOf<GitHubChecksumEntry>()
  val bsd = Regex("^SHA256\\s+\\((.+)\\)\\s*=\\s*(\\S+)$", RegexOption.IGNORE_CASE)
  encoded.lineSequence().forEach { rawLine ->
    val line = rawLine.trim()
    if (line.isEmpty() || line.startsWith("#")) return@forEach
    bsd.matchEntire(line)?.let { match ->
      entries += GitHubChecksumEntry(match.groupValues[1], match.groupValues[2])
      return@forEach
    }
    val separator = line.indexOfFirst(Char::isWhitespace)
    if (separator < 0) {
      entries += GitHubChecksumEntry(null, line)
      return@forEach
    }
    val digest = line.substring(0, separator)
    var fileName = line.substring(separator).trimStart()
    if (fileName.startsWith("*")) fileName = fileName.removePrefix("*")
    if (fileName.isNotEmpty()) entries += GitHubChecksumEntry(fileName, digest)
  }
  return entries
}
