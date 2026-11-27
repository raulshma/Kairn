package com.raulshma.kairn.noop

import com.raulshma.kairn.core.DisabledReason
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdatePlatform
import com.raulshma.kairn.core.VerifiedArtifact

/** An update platform for builds whose updates are managed outside Kairn. */
public class NoopUpdatePlatform(
  public val disabledReason: DisabledReason = DisabledReason.DISTRIBUTION_MANAGED,
) : UpdatePlatform {
  override suspend fun audit(artifact: VerifiedArtifact, release: ReleaseInfo) = Unit

  override fun canInstall(): Boolean = false

  override suspend fun requestInstallPermission() = Unit

  override suspend fun install(artifact: VerifiedArtifact, release: ReleaseInfo): InstallResult =
    InstallResult.Failure(
      UpdateFailure.InvalidConfiguration("Updates are disabled for this build ($disabledReason)"),
    )
}
