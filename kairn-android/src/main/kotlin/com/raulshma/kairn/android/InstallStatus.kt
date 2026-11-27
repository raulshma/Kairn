package com.raulshma.kairn.android

import android.content.Intent
import android.content.pm.PackageInstaller
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.UpdateFailure

/** The user-action and terminal outcomes emitted by Android's package installer. */
sealed interface AndroidInstallOutcome {
  data class PendingUserAction(
    val sessionId: Int,
    val confirmationIntent: Intent?,
  ) : AndroidInstallOutcome

  data object Success : AndroidInstallOutcome
  data object Cancelled : AndroidInstallOutcome
  data class Failure(val failure: UpdateFailure) : AndroidInstallOutcome
}

/** Observable install state, including the pending UI action that core's port cannot represent. */
sealed interface AndroidInstallState {
  data object Idle : AndroidInstallState
  data class Active(val sessionId: Int) : AndroidInstallState
  data class PendingUserAction(
    val sessionId: Int,
    val confirmationIntent: Intent?,
  ) : AndroidInstallState

  data class Completed(val result: InstallResult) : AndroidInstallState
}

internal fun mapInstallOutcome(
  sessionId: Int,
  status: Int,
  message: String?,
  confirmationIntent: Intent?,
): AndroidInstallOutcome = when (status) {
  PackageInstaller.STATUS_SUCCESS -> AndroidInstallOutcome.Success
  PackageInstaller.STATUS_PENDING_USER_ACTION -> AndroidInstallOutcome.PendingUserAction(sessionId, confirmationIntent)
  PackageInstaller.STATUS_FAILURE_ABORTED -> AndroidInstallOutcome.Cancelled
  PackageInstaller.STATUS_FAILURE_TIMEOUT -> AndroidInstallOutcome.Failure(UpdateFailure.Timeout)
  PackageInstaller.STATUS_FAILURE,
  PackageInstaller.STATUS_FAILURE_BLOCKED,
  PackageInstaller.STATUS_FAILURE_CONFLICT,
  PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
  PackageInstaller.STATUS_FAILURE_INVALID,
  PackageInstaller.STATUS_FAILURE_STORAGE,
  -> AndroidInstallOutcome.Failure(UpdateFailure.InstallError(status, message))
  else -> AndroidInstallOutcome.Failure(UpdateFailure.InstallError(status, message))
}

internal fun AndroidInstallOutcome.toInstallResult(): InstallResult? = when (this) {
  is AndroidInstallOutcome.PendingUserAction -> null
  AndroidInstallOutcome.Success -> InstallResult.Success
  AndroidInstallOutcome.Cancelled -> InstallResult.Cancelled
  is AndroidInstallOutcome.Failure -> InstallResult.Failure(failure)
}
