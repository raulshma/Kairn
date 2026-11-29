package com.raulshma.kairn.core

/**
 * A declarative rule for deciding whether a release belongs to a channel.
 *
 * Every configured signal must match (AND). Signals left null are not considered. This lets a
 * host select releases by GitHub's prerelease flag, tag naming, version naming, the human
 * release name, or asset naming, without or with the built-in alpha/beta conventions.
 */
data class ChannelSelector(
  val includePrereleases: Boolean? = null,
  val tagPattern: String? = null,
  val versionPattern: String? = null,
  val releaseNamePattern: String? = null,
  val assetNamePattern: String? = null,
) {
  init {
    listOf(tagPattern, versionPattern, releaseNamePattern, assetNamePattern).forEach { pattern ->
      if (pattern != null) {
        runCatching { Regex(pattern) }.onFailure {
          throw IllegalArgumentException("Invalid channel pattern: $pattern", it)
        }
      }
    }
  }

  fun matches(release: ReleaseInfo): Boolean =
    (includePrereleases == null || release.prerelease == includePrereleases) &&
      (tagPattern == null || Regex(tagPattern).containsMatchIn(release.tagName)) &&
      (versionPattern == null || Regex(versionPattern).containsMatchIn(release.version.normalized)) &&
      (releaseNamePattern == null || release.name?.let { Regex(releaseNamePattern).containsMatchIn(it) } == true) &&
      (assetNamePattern == null || release.assets.any { Regex(assetNamePattern).containsMatchIn(it.name) })
}

/** Full programmatic override: when supplied, it replaces all declarative matching. */
fun interface ChannelFilter {
  fun matches(release: ReleaseInfo, channel: ReleaseChannel): Boolean
}

/** Shared channel matching so the GitHub source and the update policy agree. */
object ChannelMatching {
  fun matches(
    release: ReleaseInfo,
    channel: ReleaseChannel,
    selectors: Map<ReleaseChannel, ChannelSelector> = emptyMap(),
    pattern: String? = null,
    filter: ChannelFilter? = null,
  ): Boolean {
    if (filter != null) return filter.matches(release, channel)
    val selector = selectors[channel] ?: pattern?.let(::versionOnly)
    if (selector != null) return selector.matches(release)
    return when (channel) {
      ReleaseChannel.ALL -> true
      ReleaseChannel.STABLE -> !release.prerelease
      ReleaseChannel.BETA -> !release.prerelease || release.version.normalized.contains("beta", ignoreCase = true)
      ReleaseChannel.ALPHA -> !release.prerelease ||
        release.version.normalized.contains("beta", ignoreCase = true) ||
        release.version.normalized.contains("alpha", ignoreCase = true)
    }
  }

  private fun versionOnly(pattern: String): ChannelSelector = ChannelSelector(versionPattern = pattern)
}
