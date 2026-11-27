package com.raulshma.kairn.noop

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ArtifactRef
import com.raulshma.kairn.core.DisabledReason
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.VerifiedArtifact
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class NoopUpdatePlatformTest {
  private val release = ReleaseInfo(
    id = "release-2",
    version = AppVersion.parse("2.0.0", 2),
    tagName = "v2.0.0",
  )
  private val artifact = VerifiedArtifact(
    StoredArtifact(
      ref = ArtifactRef("asset-2", release.version, "update.bin"),
      release = release,
      path = "unused",
      sizeBytes = 1,
      digest = "test-digest",
      validatorTag = "test",
    ),
  )

  @Test fun distributionManagedBuildIsDisabledByDefault() = runTest {
    val platform = NoopUpdatePlatform()

    assertEquals(DisabledReason.DISTRIBUTION_MANAGED, platform.disabledReason)
    assertFalse(platform.canInstall())
  }

  @Test fun auditAndPermissionRequestAreNoOps() = runTest {
    val platform = NoopUpdatePlatform()

    platform.audit(artifact, release)
    platform.requestInstallPermission()

    assertFalse(platform.canInstall())
  }

  @Test fun installReturnsTypedDisabledConfigurationFailure() = runTest {
    val platform = NoopUpdatePlatform()

    val result = assertIs<InstallResult.Failure>(platform.install(artifact, release))
    val failure = assertIs<UpdateFailure.InvalidConfiguration>(result.failure)

    assertEquals("Updates are disabled for this build (DISTRIBUTION_MANAGED)", failure.detail)
    assertFalse(platform.canInstall())
  }

  @Test fun configuredDisabledReasonIsExposedAndReported() = runTest {
    DisabledReason.entries.forEach { reason ->
      val platform = NoopUpdatePlatform(reason)

      assertEquals(reason, platform.disabledReason)
      val result = assertIs<InstallResult.Failure>(platform.install(artifact, release))
      val failure = assertIs<UpdateFailure.InvalidConfiguration>(result.failure)
      assertTrue(failure.detail.contains(reason.name))
    }
  }
}
