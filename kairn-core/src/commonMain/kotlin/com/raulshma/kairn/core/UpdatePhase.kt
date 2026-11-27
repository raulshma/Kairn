package com.raulshma.kairn.core

import kotlin.time.Duration

sealed class UpdateFailure(message: String? = null) : Throwable(message) {
  data object NetworkUnavailable : UpdateFailure()
  data object Timeout : UpdateFailure()
  data class HttpError(val statusCode: Int) : UpdateFailure()
  data class RateLimited(val retryAfter: Duration?) : UpdateFailure()
  data class NoCompatibleAsset(val release: ReleaseInfo) : UpdateFailure()
  data class InsufficientStorage(val requiredBytes: Long, val availableBytes: Long) : UpdateFailure()
  data class VerificationFailed(val reason: VerificationFailureReason) : UpdateFailure()
  data object InstallCancelledByUser : UpdateFailure()
  data class InstallError(val platformCode: Int, val platformMessage: String? = null) : UpdateFailure(platformMessage)
  data class InvalidConfiguration(val detail: String) : UpdateFailure(detail)
  data class StorageError(val detail: String) : UpdateFailure(detail)
  data class UnknownError(val detail: String?) : UpdateFailure(detail)
}

enum class VerificationFailureReason {
  MISSING_DIGEST,
  INVALID_DIGEST,
  SIZE_MISMATCH,
  DIGEST_MISMATCH,
  INVALID_SIGNATURE,
  PACKAGE_ID_MISMATCH,
  DOWNGRADE_BLOCKED,
  SIGNING_CERTIFICATE_MISMATCH,
  UNTRUSTED_URL,
}

enum class UpdateStage { CHECK, DOWNLOAD, VERIFY, PERMISSION, INSTALL }

enum class VerificationStage { SIZE, DIGEST, PACKAGE_ID, VERSION, SIGNING_CERTIFICATE }

enum class InstallPermission { UNKNOWN_SOURCES }

enum class DisabledReason { DISTRIBUTION_MANAGED, DISABLED_BY_POLICY, EXTERNALLY_MANAGED }

sealed interface UpdatePhase {
  data class Disabled(val reason: DisabledReason) : UpdatePhase
  data class Idle(val lastCheckedAt: String? = null) : UpdatePhase
  data class Checking(val trigger: CheckTrigger) : UpdatePhase
  data class UpToDate(val current: AppVersion, val checkedAt: String) : UpdatePhase
  data class Available(
    val release: ReleaseInfo,
    val asset: ReleaseAsset,
    val urgency: UpdateUrgency,
    val canSkip: Boolean,
  ) : UpdatePhase
  data class Downloading(
    val release: ReleaseInfo,
    val asset: ReleaseAsset,
    val progress: DownloadProgress,
  ) : UpdatePhase
  data class Verifying(
    val release: ReleaseInfo,
    val asset: ReleaseAsset,
    val stage: VerificationStage,
  ) : UpdatePhase
  data class PermissionRequired(
    val release: ReleaseInfo,
    val artifact: VerifiedArtifact,
    val permission: InstallPermission = InstallPermission.UNKNOWN_SOURCES,
  ) : UpdatePhase
  data class ReadyToInstall(val release: ReleaseInfo, val artifact: VerifiedArtifact) : UpdatePhase
  data class Installing(val release: ReleaseInfo, val sessionId: String? = null) : UpdatePhase
  data class Failed(
    val failure: UpdateFailure,
    val stage: UpdateStage,
    val retryable: Boolean,
    val release: ReleaseInfo? = null,
  ) : UpdatePhase
}
