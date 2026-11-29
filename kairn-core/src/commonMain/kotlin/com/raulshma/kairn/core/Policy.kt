package com.raulshma.kairn.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

data class PolicyConfig(
  val channel: ReleaseChannel = ReleaseChannel.STABLE,
  /** Legacy shorthand: regex over the normalized version, overriding the default channel rule. */
  val channelPattern: String? = null,
  /** Per-channel declarative rules. Take precedence over [channelPattern]. */
  val channelSelectors: Map<ReleaseChannel, ChannelSelector> = emptyMap(),
  /** Programmatic override evaluated before every other channel rule. */
  val channelFilter: ChannelFilter? = null,
  val minCheckInterval: Duration = 12.hours,
  val snoozeDuration: Duration = 3.days,
  val versionComparator: VersionComparator = VersionComparators.SemVer,
  val useVersionCode: Boolean = false,
)

data class PolicyInput(
  val environment: UpdateEnvironment,
  val releases: List<ReleaseInfo>,
  val config: PolicyConfig,
  val trigger: CheckTrigger,
  val now: String,
  val nowInstant: kotlin.time.Instant,
  val lastSuccessfulCheckAt: String?,
  val skippedVersions: Set<String>,
  val snoozedVersion: String?,
  val snoozeUntil: String?,
)

sealed interface PolicyDecision {
  data object UpToDate : PolicyDecision
  data class Available(val release: ReleaseInfo, val asset: ReleaseAsset, val urgency: UpdateUrgency, val canSkip: Boolean) : PolicyDecision
  data object Suppressed : PolicyDecision
}

fun interface UpdatePolicy {
  fun evaluate(input: PolicyInput): PolicyDecision
}

class DefaultUpdatePolicy(
  private val assetMatcher: AssetMatcher = AssetMatcher.Builder().build(),
) : UpdatePolicy {
  override fun evaluate(input: PolicyInput): PolicyDecision {
    if (input.trigger != CheckTrigger.MANUAL && input.lastSuccessfulCheckAt != null) {
      val last = kotlin.time.Instant.parse(input.lastSuccessfulCheckAt)
      if (input.nowInstant - last < input.config.minCheckInterval) return PolicyDecision.Suppressed
    }

    val candidates = input.releases
      .filter { compareVersions(input.config, it.version, input.environment.currentVersion) > 0 }
      .filter { matchesChannel(it, input.config) }
      .filter { rolloutAllows(it, input.environment.installationId) }
      .sortedWith { left, right -> compareVersions(input.config, right.version, left.version) }

    for (release in candidates) {
      val asset = assetMatcher.select(release.assets, input.environment) ?: continue
      val unsupported = release.minSupportedVersion?.let { compareVersions(input.config, input.environment.currentVersion, it) < 0 } == true
      val deadlineReached = release.mandatoryDeadline?.let { input.nowInstant >= it } == true
      val mandatory = release.mandatory || unsupported || deadlineReached
      if (!mandatory) {
        if (release.version.normalized == input.snoozedVersion && input.snoozeUntil != null &&
          input.nowInstant < kotlin.time.Instant.parse(input.snoozeUntil)
        ) continue
        if (release.version.normalized in input.skippedVersions) continue
      }
      return PolicyDecision.Available(
        release = release,
        asset = asset,
        urgency = if (mandatory) UpdateUrgency.MANDATORY else UpdateUrgency.RECOMMENDED,
        canSkip = !mandatory,
      )
    }
    return PolicyDecision.UpToDate
  }

  private fun matchesChannel(release: ReleaseInfo, config: PolicyConfig): Boolean =
    ChannelMatching.matches(
      release = release,
      channel = config.channel,
      selectors = config.channelSelectors,
      pattern = config.channelPattern,
      filter = config.channelFilter,
    )

  private fun rolloutAllows(release: ReleaseInfo, installationId: String): Boolean {
    val percentage = release.rolloutPercentage.coerceIn(0, 100)
    if (percentage == 100) return true
    val input = "$installationId:${release.version.normalized}".encodeToByteArray()
    var hash = 0xcbf29ce484222325UL
    for (byte in input) {
      hash = hash xor (byte.toULong() and 0xffUL)
      hash *= 0x100000001b3UL
    }
    return (hash % 100UL).toInt() < percentage
  }

  private fun compareVersions(config: PolicyConfig, left: AppVersion, right: AppVersion): Int =
    if (config.useVersionCode) VersionComparators.VersionCode.compare(left, right) else config.versionComparator.compare(left, right)
}
