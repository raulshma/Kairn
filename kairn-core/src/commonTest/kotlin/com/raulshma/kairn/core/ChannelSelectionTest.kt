package com.raulshma.kairn.core

import com.raulshma.kairn.testing.testRelease
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ChannelSelectionTest {
  private val plainPrerelease = testRelease("1.0.0").copy(
    tagName = "v1.0.0",
    prerelease = true,
    name = "Nightly build",
    assets = listOf(
      ReleaseAsset(id = "1", name = "app-nightly.apk", downloadUrl = "https://example.com/app-nightly.apk", sizeBytes = 10),
    ),
  )

  @Test fun defaultChannelsUseTheAlphaBetaConventions() {
    assertFalse(ChannelMatching.matches(plainPrerelease, ReleaseChannel.STABLE))
    assertFalse(ChannelMatching.matches(plainPrerelease, ReleaseChannel.ALPHA))
    assertFalse(ChannelMatching.matches(plainPrerelease, ReleaseChannel.BETA))
    assertTrue(ChannelMatching.matches(plainPrerelease, ReleaseChannel.ALL))
    assertTrue(
      ChannelMatching.matches(
        plainPrerelease.copy(version = AppVersion.parse("1.0.0-beta.1"), prerelease = true),
        ReleaseChannel.BETA,
      ),
    )
  }

  @Test fun legacyVersionPatternOverridesTheDefaultRule() {
    assertTrue(ChannelMatching.matches(plainPrerelease, ReleaseChannel.STABLE, pattern = ".*"))
    assertFalse(ChannelMatching.matches(plainPrerelease, ReleaseChannel.STABLE, pattern = "beta"))
  }

  @Test fun selectorCombinesPrereleaseTagVersionNameAndAssetSignals() {
    val selector = ChannelSelector(
      includePrereleases = true,
      tagPattern = "^v",
      versionPattern = "^1\\.",
      releaseNamePattern = "Nightly",
      assetNamePattern = "nightly\\.apk$",
    )
    assertTrue(ChannelMatching.matches(plainPrerelease, ReleaseChannel.ALPHA, mapOf(ReleaseChannel.ALPHA to selector)))
    assertFalse(
      ChannelMatching.matches(
        plainPrerelease.copy(name = "Stable build"),
        ReleaseChannel.ALPHA,
        mapOf(ReleaseChannel.ALPHA to selector),
      ),
    )
    assertFalse(
      ChannelMatching.matches(
        plainPrerelease.copy(prerelease = false),
        ReleaseChannel.ALPHA,
        mapOf(ReleaseChannel.ALPHA to selector),
      ),
    )
  }

  @Test fun channelSelectorForOneChannelDoesNotChangeAnother() {
    val selectors = mapOf(ReleaseChannel.ALPHA to ChannelSelector(includePrereleases = true))
    assertTrue(ChannelMatching.matches(plainPrerelease, ReleaseChannel.ALPHA, selectors))
    assertFalse(ChannelMatching.matches(plainPrerelease, ReleaseChannel.STABLE, selectors))
  }

  @Test fun customFilterTakesPrecedenceOverDeclarativeRules() {
    val filter = ChannelFilter { _, channel -> channel == ReleaseChannel.BETA }
    assertTrue(
      ChannelMatching.matches(
        plainPrerelease,
        ReleaseChannel.BETA,
        mapOf(ReleaseChannel.BETA to ChannelSelector(includePrereleases = false)),
        filter = filter,
      ),
    )
    assertFalse(ChannelMatching.matches(plainPrerelease, ReleaseChannel.ALPHA, filter = filter))
  }

  @Test fun malformedPatternsAreRejectedAtConfigurationTime() {
    assertFailsWith<IllegalArgumentException> { ChannelSelector(tagPattern = "[") }
  }
}
