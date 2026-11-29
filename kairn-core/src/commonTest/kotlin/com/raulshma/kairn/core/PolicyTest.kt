package com.raulshma.kairn.core

import com.raulshma.kairn.testing.testRelease
import kotlin.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class PolicyTest {
  private val now = Instant.parse("2026-01-01T00:00:00Z")
  private val environment = UpdateEnvironment(AppVersion.parse("1.0.0", 10), installationId = "installation")

  private fun input(
    releases: List<ReleaseInfo>,
    config: PolicyConfig = PolicyConfig(),
    trigger: CheckTrigger = CheckTrigger.MANUAL,
    lastCheck: String? = null,
    skipped: Set<String> = emptySet(),
    snoozed: String? = null,
    snoozeUntil: String? = null,
  ) = PolicyInput(environment, releases, config, trigger, now.toString(), now, lastCheck, skipped, snoozed, snoozeUntil)

  @Test fun stableExcludesPrereleasesAndNoDowngrade() {
    val releases = listOf(testRelease("0.9.0"), testRelease("1.0.0"), testRelease("1.1.0-beta.1"), testRelease("1.1.0"))
    val decision = DefaultUpdatePolicy().evaluate(input(releases))
    assertEquals("1.1.0", assertIs<PolicyDecision.Available>(decision).release.version.raw)
  }

  @Test fun betaAndAlphaChannels() {
    val releases = listOf(testRelease("1.1.0-beta.1").copy(prerelease = true), testRelease("1.2.0-alpha.1").copy(prerelease = true))
    val beta = assertIs<PolicyDecision.Available>(DefaultUpdatePolicy().evaluate(input(releases, PolicyConfig(channel = ReleaseChannel.BETA))))
    assertEquals("1.1.0-beta.1", beta.release.version.raw)
    val alpha = assertIs<PolicyDecision.Available>(DefaultUpdatePolicy().evaluate(input(releases, PolicyConfig(channel = ReleaseChannel.ALPHA))))
    assertEquals("1.2.0-alpha.1", alpha.release.version.raw)
  }

  @Test fun versionCodeControlsOrdering() {
    val releases = listOf(
      testRelease("2.0.0").copy(version = AppVersion.parse("2.0.0", 9)),
      testRelease("1.5.0").copy(version = AppVersion.parse("1.5.0", 12)),
    )
    val decision = assertIs<PolicyDecision.Available>(DefaultUpdatePolicy().evaluate(input(releases, PolicyConfig(useVersionCode = true))))
    assertEquals("1.5.0", decision.release.version.raw)
  }

  @Test fun cadenceManualBypassAndFailuresDoNotAdvanceHandledByController() {
    val releases = listOf(testRelease("2.0.0"))
    val config = PolicyConfig(minCheckInterval = 12.hours)
    assertEquals(PolicyDecision.Suppressed, DefaultUpdatePolicy().evaluate(input(releases, config, CheckTrigger.STARTUP, now.toString())))
    assertIs<PolicyDecision.Available>(DefaultUpdatePolicy().evaluate(input(releases, config, CheckTrigger.MANUAL, now.toString())))
  }

  @Test fun skipAndSnoozeButNeverMandatory() {
    val release = testRelease("2.0.0")
    val policy = DefaultUpdatePolicy()
    assertEquals(PolicyDecision.UpToDate, policy.evaluate(input(listOf(release), skipped = setOf("2.0.0"))))
    assertEquals(PolicyDecision.UpToDate, policy.evaluate(input(listOf(release), snoozed = "2.0.0", snoozeUntil = "2026-01-02T00:00:00Z")))
    val mandatory = release.copy(mandatory = true)
    assertEquals(UpdateUrgency.MANDATORY, assertIs<PolicyDecision.Available>(policy.evaluate(input(listOf(mandatory), skipped = setOf("2.0.0")))).urgency)
    val unsupported = release.copy(minSupportedVersion = AppVersion.parse("1.1.0"))
    assertFalse(assertIs<PolicyDecision.Available>(policy.evaluate(input(listOf(unsupported)))).canSkip)
  }

  @Test fun allChannelIncludesPrereleasesWithoutAlphaBetaTokens() {
    val release = testRelease("1.1.0").copy(prerelease = true)
    val decision = DefaultUpdatePolicy().evaluate(input(listOf(release), PolicyConfig(channel = ReleaseChannel.ALL)))
    assertEquals("1.1.0", assertIs<PolicyDecision.Available>(decision).release.version.raw)
  }

  @Test fun policySupportsDeclarativeAndProgrammaticChannelRules() {
    val release = testRelease("1.1.0").copy(prerelease = true, tagName = "nightly-1.1.0")
    val config = PolicyConfig(
      channel = ReleaseChannel.ALPHA,
      channelSelectors = mapOf(ReleaseChannel.ALPHA to ChannelSelector(includePrereleases = true, tagPattern = "^nightly-")),
    )
    assertEquals("1.1.0", assertIs<PolicyDecision.Available>(DefaultUpdatePolicy().evaluate(input(listOf(release), config))).release.version.raw)

    val overridden = config.copy(channelFilter = ChannelFilter { _, _ -> false })
    assertEquals(PolicyDecision.UpToDate, DefaultUpdatePolicy().evaluate(input(listOf(release), overridden)))
  }

  @Test fun rolloutIsDeterministicAndBounded() {
    val release = testRelease("2.0.0").copy(rolloutPercentage = 50)
    val policy = DefaultUpdatePolicy()
    val results = (0 until 100).map { index ->
      policy.evaluate(input(listOf(release)).let { it.copy(environment = it.environment.copy(installationId = "id-$index")) })
    }
    assertEquals(results, (0 until 100).map { index ->
      policy.evaluate(input(listOf(release)).let { it.copy(environment = it.environment.copy(installationId = "id-$index")) })
    })
    assertTrue(results.count { it is PolicyDecision.Available } in 35..65)
    assertEquals(PolicyDecision.UpToDate, policy.evaluate(input(listOf(release.copy(rolloutPercentage = 0)))))
  }
}
