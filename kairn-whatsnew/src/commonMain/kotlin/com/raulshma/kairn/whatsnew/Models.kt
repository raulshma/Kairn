package com.raulshma.kairn.whatsnew

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseNotes
import kotlin.time.Instant
import kotlinx.serialization.Serializable

/** Broad categories understood by every WhatsNew presenter. */
enum class HighlightCategory { FEATURE, IMPROVEMENT, FIX, SECURITY, BREAKING, OTHER }

/** The relationship between the previously seen and currently running versions. */
enum class WhatsNewTransition { UPGRADE, SAME_INSTALL, DOWNGRADE, FIRST_INSTALL }

/** Minimum release bump that may be presented. More significant bumps always qualify. */
enum class MinimumSignificance(val rank: Int) {
  PRERELEASE(0),
  PATCH(1),
  MINOR(2),
  MAJOR(3),
}

/** Identifies where a highlight came from; remote content never supplies executable actions. */
enum class HighlightSource { CURATED, BUNDLED, REMOTE }

/**
 * Plain-text presentation content. [actionId] is only an opaque key resolved by the host's
 * action registry; it is never a URL or a callback supplied by release notes.
 */
@Serializable
data class Highlight(
  val category: HighlightCategory,
  val text: String,
  val actionId: String? = null,
  val source: HighlightSource = HighlightSource.REMOTE,
)

/** A single release after localized Markdown has been parsed and made safe for presentation. */
@Serializable
data class ParsedReleaseEntry(
  val version: AppVersion,
  val title: String? = null,
  val highlights: List<Highlight> = emptyList(),
  val publishedAt: Instant? = null,
)

/** Persistable details for one version in a cumulative bundle or history. */
@Serializable
data class WhatsNewVersion(
  val version: AppVersion,
  val significance: MinimumSignificance,
  val title: String? = null,
  val highlights: List<Highlight> = emptyList(),
  val publishedAt: Instant? = null,
)

/**
 * All versions in the applicable range, plus globally deduplicated highlights that meet the
 * configured significance threshold. Versions are ordered from oldest to newest.
 */
@Serializable
data class WhatsNewBundle(
  val fromVersion: AppVersion?,
  val toVersion: AppVersion,
  val transition: WhatsNewTransition,
  val versions: List<WhatsNewVersion> = emptyList(),
  val highlights: List<Highlight> = emptyList(),
)

/** Trusted, host-authored release content. Its highlights take precedence over all other sources. */
data class CuratedRelease(
  val version: AppVersion,
  val title: String? = null,
  val highlights: List<Highlight> = emptyList(),
  val publishedAt: Instant? = null,
)

/** Release notes shipped with the application, optionally localized through [ReleaseNotes]. */
data class BundledRelease(
  val version: AppVersion,
  val notes: ReleaseNotes,
  val title: String? = null,
)

/**
 * Host-only callbacks. They are deliberately not serializable and never enter storage or parsed
 * release content.
 */
data class WhatsNewAction(
  val id: String,
  val callback: suspend () -> Unit,
)

data class WhatsNewConfig(
  val minimumSignificance: MinimumSignificance = MinimumSignificance.MINOR,
  val curated: List<CuratedRelease> = emptyList(),
  val bundled: List<BundledRelease> = emptyList(),
  val actions: Map<String, suspend () -> Unit> = emptyMap(),
  val includePrereleases: Boolean = false,
  val silentFirstInstall: Boolean = true,
)

data class WhatsNewState(
  val pending: WhatsNewBundle? = null,
  val history: List<WhatsNewVersion> = emptyList(),
  val lastSeenVersion: AppVersion? = null,
  val transition: WhatsNewTransition? = null,
  val isRefreshing: Boolean = false,
  val failure: Throwable? = null,
)

/** Atomic state owned by a [WhatsNewStorage] implementation. */
@Serializable
data class WhatsNewSnapshot(
  val lastSeenVersion: AppVersion? = null,
  val history: List<WhatsNewVersion> = emptyList(),
  val cachedBundle: WhatsNewBundle? = null,
)
