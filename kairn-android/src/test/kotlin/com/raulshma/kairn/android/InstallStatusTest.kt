package com.raulshma.kairn.android

import android.content.Intent
import android.content.pm.PackageInstaller
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.UpdateFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InstallStatusTest {
  @Test
  fun `pending user action retains the confirmation intent`() {
    val confirmation = Intent("com.android.packageinstaller.CONFIRM_INSTALL")

    val outcome = mapInstallOutcome(
      7,
      PackageInstaller.STATUS_PENDING_USER_ACTION,
      null,
      confirmation,
    )

    assertEquals(AndroidInstallOutcome.PendingUserAction(7, confirmation), outcome)
    assertNull(outcome.toInstallResult())
  }

  @Test
  fun `success and user abort map to core terminal results`() {
    val success = mapInstallOutcome(7, PackageInstaller.STATUS_SUCCESS, null, null)
    val cancelled = mapInstallOutcome(7, PackageInstaller.STATUS_FAILURE_ABORTED, null, null)

    assertSame(InstallResult.Success, success.toInstallResult())
    assertSame(InstallResult.Cancelled, cancelled.toInstallResult())
  }

  @Test
  fun `timeout maps to the typed timeout failure`() {
    val outcome = mapInstallOutcome(7, PackageInstaller.STATUS_FAILURE_TIMEOUT, null, null)

    assertEquals(UpdateFailure.Timeout, (outcome as AndroidInstallOutcome.Failure).failure)
  }

  @Test
  fun `every other terminal failure retains its platform status`() {
    val statuses = listOf(
      PackageInstaller.STATUS_FAILURE,
      PackageInstaller.STATUS_FAILURE_BLOCKED,
      PackageInstaller.STATUS_FAILURE_CONFLICT,
      PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
      PackageInstaller.STATUS_FAILURE_INVALID,
      PackageInstaller.STATUS_FAILURE_STORAGE,
      999,
    )

    statuses.forEach { status ->
      val outcome = mapInstallOutcome(7, status, "install failed", null)
      val result = outcome.toInstallResult() as InstallResult.Failure
      val failure = result.failure as UpdateFailure.InstallError
      assertEquals(status, failure.platformCode)
      assertEquals("install failed", failure.platformMessage)
      assertTrue(outcome is AndroidInstallOutcome.Failure)
    }
  }
}
