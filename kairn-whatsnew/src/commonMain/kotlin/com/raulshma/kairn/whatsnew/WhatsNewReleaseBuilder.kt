package com.raulshma.kairn.whatsnew

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.VersionComparators
import kotlin.time.Instant

internal object WhatsNewReleaseBuilder {
  fun build(
    currentVersion: AppVersion,
    previousVersion: AppVersion?,
    transition: WhatsNewTransition,
    releases: List<ReleaseInfo>,
    locale: String,
    config: WhatsNewConfig,
  ): WhatsNewBundle {
    val candidates = buildList {
      config.curated.forEach { release ->
        add(
          Candidate(
            version = release.version,
            title = release.title,
            highlights = release.highlights.map { it.copy(source = HighlightSource.CURATED) },
            publishedAt = release.publishedAt,
            prerelease = isPrerelease(release.version),
          ),
        )
      }
      config.bundled.forEach { release ->
        val parsed = WhatsNewMarkdownParser.parse(release, locale)
        add(
          Candidate(
            version = release.version,
            title = release.title,
            highlights = parsed.highlights.map { it.copy(source = HighlightSource.BUNDLED) },
            publishedAt = null,
            prerelease = isPrerelease(release.version),
          ),
        )
      }
      releases.forEach { release ->
        val parsed = WhatsNewMarkdownParser.parse(release.version, release.notes, locale)
        add(
          Candidate(
            version = release.version,
            title = null,
            highlights = parsed.highlights,
            publishedAt = release.publishedAt,
            prerelease = release.prerelease || isPrerelease(release.version),
          ),
        )
      }
    }.filter { candidate ->
      candidate.version <= currentVersion &&
        (previousVersion == null || candidate.version > previousVersion) &&
        (config.includePrereleases || !candidate.prerelease)
    }.sortedWith(compareBy { it.version })

    val groups = mutableListOf<MutableList<Candidate>>()
    candidates.forEach { candidate ->
      val group = groups.lastOrNull()?.takeIf { it.first().version == candidate.version }
      if (group == null) groups += mutableListOf(candidate) else group += candidate
    }

    var significanceBaseline = previousVersion
    val versions = groups.map { group ->
      val version = group.first().version
      // With no previous install there is no earlier baseline; the first known release is treated
      // as significant. Non-silent first installs may then present the complete known history.
      val significance = significanceBaseline?.let { significance(it, version) }
        ?: MinimumSignificance.MAJOR
      significanceBaseline = version
      WhatsNewVersion(
        version = version,
        significance = significance,
        title = group.firstNotNullOfOrNull { it.title },
        highlights = WhatsNewMarkdownParser.deduplicate(
          group.sortedBy { it.highlights.firstOrNull()?.source?.ordinal ?: HighlightSource.REMOTE.ordinal }
            .flatMap { it.highlights },
        ),
        publishedAt = group.firstNotNullOfOrNull { it.publishedAt },
      )
    }

    val significant = versions.filter { it.significance.rank >= config.minimumSignificance.rank }
    val highlights = WhatsNewMarkdownParser.deduplicate(
      significant.flatMap { it.highlights }.sortedBy { it.source.ordinal },
    )
    return WhatsNewBundle(
      fromVersion = previousVersion,
      toVersion = currentVersion,
      transition = transition,
      versions = versions,
      highlights = highlights,
    )
  }

  fun mergeHistory(existing: List<WhatsNewVersion>, added: List<WhatsNewVersion>): List<WhatsNewVersion> {
    val merged = LinkedHashMap<String, WhatsNewVersion>()
    fun key(version: AppVersion): String = version.normalized
    existing.forEach { merged[key(it.version)] = it }
    added.forEach { merged[key(it.version)] = it }
    return merged.values.sortedWith(compareBy { it.version })
  }

  private fun significance(from: AppVersion, to: AppVersion): MinimumSignificance {
    val old = VersionComparators.parse(from.normalized).core
    val new = VersionComparators.parse(to.normalized).core
    return when {
      new.getOrElse(0) { 0 } != old.getOrElse(0) { 0 } -> MinimumSignificance.MAJOR
      new.getOrElse(1) { 0 } != old.getOrElse(1) { 0 } -> MinimumSignificance.MINOR
      new.getOrElse(2) { 0 } != old.getOrElse(2) { 0 } -> MinimumSignificance.PATCH
      else -> MinimumSignificance.PRERELEASE
    }
  }

  private fun isPrerelease(version: AppVersion): Boolean =
    VersionComparators.parse(version.normalized).prerelease.isNotEmpty()

  private data class Candidate(
    val version: AppVersion,
    val title: String?,
    val highlights: List<Highlight>,
    val publishedAt: Instant?,
    val prerelease: Boolean,
  )
}
