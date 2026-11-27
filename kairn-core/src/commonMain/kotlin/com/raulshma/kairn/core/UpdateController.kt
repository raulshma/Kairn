package com.raulshma.kairn.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class UpdateController internal constructor(
  private val config: UpdateKitConfig,
  private val scope: CoroutineScope,
) : CoroutineScope by scope {
  private val _state = MutableStateFlow<UpdatePhase>(
    config.disabledReason?.let(UpdatePhase::Disabled) ?: UpdatePhase.Idle(),
  )
  val state: StateFlow<UpdatePhase> = _state.asStateFlow()

  private val operationMutex = Mutex()
  private val checkMutex = Mutex()
  private var checkInFlight: Deferred<Unit>? = null
  private var downloadJob: Job? = null
  private var verifiedArtifact: VerifiedArtifact? = null

  suspend fun initialize() {
    if (isDisabled()) return
    operationMutex.withLock {
      _state.value = UpdatePhase.Idle(config.storage.read()[StorageKeys.LAST_SUCCESSFUL_CHECK])
      try {
        config.artifactStore.cleanup(config.environment.currentVersion)
        config.artifactStore.pending()?.let { stored ->
          val asset = stored.release.assets.firstOrNull { it.id == stored.ref.assetId }
          if (asset == null) {
            config.artifactStore.delete(stored)
          } else {
            config.artifactStore.revalidate(stored)
            ArtifactVerifier.verify(stored, asset)
            config.platform.audit(VerifiedArtifact(stored), stored.release)
            _state.value = UpdatePhase.ReadyToInstall(stored.release, VerifiedArtifact(stored))
            verifiedArtifact = VerifiedArtifact(stored)
          }
        }
      } catch (failure: CancellationException) {
        throw failure
      } catch (failure: Throwable) {
        config.artifactStore.pending()?.let { config.artifactStore.delete(it) }
        handleFailure(failure, UpdateStage.VERIFY)
      }
    }
  }

  suspend fun checkForUpdates(trigger: CheckTrigger = CheckTrigger.MANUAL) {
    if (isDisabled()) return
    val job = checkMutex.withLock {
      checkInFlight ?: scope.async(start = CoroutineStart.LAZY) { performCheck(trigger) }
        .also { checkInFlight = it; it.start() }
    }
    try {
      job.await()
    } finally {
      checkMutex.withLock {
        if (checkInFlight === job) checkInFlight = null
      }
    }
  }

  private suspend fun performCheck(trigger: CheckTrigger) = operationMutex.withLock {
    _state.value = UpdatePhase.Checking(trigger)
    try {
      val snapshot = config.storage.read()
      val now = config.clock.now()
      val lastSuccessfulCheck = snapshot[StorageKeys.LAST_SUCCESSFUL_CHECK]
      if (trigger != CheckTrigger.MANUAL && lastSuccessfulCheck != null &&
        now - kotlin.time.Instant.parse(lastSuccessfulCheck) < config.policyConfig.minCheckInterval
      ) {
        _state.value = UpdatePhase.Idle(lastSuccessfulCheck)
        return@withLock
      }
      val decision = config.policy.evaluate(
        PolicyInput(
          environment = config.environment,
          releases = config.source.fetch(config.policyConfig.channel),
          config = config.policyConfig,
          trigger = trigger,
          now = now.toString(),
          nowInstant = now,
          lastSuccessfulCheckAt = snapshot[StorageKeys.LAST_SUCCESSFUL_CHECK],
          skippedVersions = snapshot[StorageKeys.SKIPPED_VERSIONS]?.split('\u001F')?.filter(String::isNotEmpty)?.toSet().orEmpty(),
          snoozedVersion = snapshot[StorageKeys.SNOOZED_VERSION],
          snoozeUntil = snapshot[StorageKeys.SNOOZE_UNTIL],
        ),
      )
      when (decision) {
        PolicyDecision.UpToDate -> {
          persistSuccessfulCheck(now.toString())
          _state.value = UpdatePhase.UpToDate(config.environment.currentVersion, now.toString())
        }
        is PolicyDecision.Available -> {
          persistSuccessfulCheck(now.toString())
          _state.value = UpdatePhase.Available(decision.release, decision.asset, decision.urgency, decision.canSkip)
        }
        PolicyDecision.Suppressed -> _state.value = UpdatePhase.Idle(snapshot[StorageKeys.LAST_SUCCESSFUL_CHECK])
      }
    } catch (failure: CancellationException) {
      throw failure
    } catch (failure: Throwable) {
      handleFailure(failure, UpdateStage.CHECK)
    }
  }

  suspend fun download(release: ReleaseInfo) {
    if (isDisabled()) return
    val job = scope.async(start = CoroutineStart.LAZY) { performDownload(release) }
    downloadJob = job
    job.start()
    try {
      job.await()
    } finally {
      if (downloadJob === job) downloadJob = null
    }
  }

  private suspend fun performDownload(release: ReleaseInfo) = operationMutex.withLock {
    val asset = (state.value as? UpdatePhase.Available)?.asset?.takeIf { candidate -> release.assets.any { it.id == candidate.id } }
      ?: config.assetMatcher.select(release.assets, config.environment)
      ?: return@withLock fail(UpdateFailure.NoCompatibleAsset(release), UpdateStage.DOWNLOAD, release)
    _state.value = UpdatePhase.Downloading(release, asset, DownloadProgress(0, asset.sizeBytes))
    var downloadedArtifact: StoredArtifact? = null
    try {
      val required = (asset.sizeBytes.toDouble() * config.security.storageMargin).toLong()
      val available = config.artifactStore.availableBytes()
      if (required > available) {
        fail(UpdateFailure.InsufficientStorage(required, available), UpdateStage.DOWNLOAD, release)
        return@withLock
      }
      _state.value = UpdatePhase.Verifying(release, asset, VerificationStage.SIZE)
      var lastProgressAt = TimeSource.Monotonic.markNow()
      var lastProgressBytes = 0L
      val stored = config.downloader.download(
        DownloadRequest(release, asset, config.urlValidator, config.validatorTag, config.security.maxArtifactBytes),
      ) { progress ->
        val nowMark = TimeSource.Monotonic.markNow()
        val onePercent = (asset.sizeBytes / 100).coerceAtLeast(1)
        if (nowMark - lastProgressAt >= 100.milliseconds || progress.bytesRead - lastProgressBytes >= onePercent || progress.bytesRead == asset.sizeBytes) {
          lastProgressAt = nowMark
          lastProgressBytes = progress.bytesRead
          _state.value = UpdatePhase.Downloading(release, asset, progress)
        }
      }
      downloadedArtifact = stored
      _state.value = UpdatePhase.Verifying(release, asset, VerificationStage.DIGEST)
      ArtifactVerifier.verify(stored, asset)
      val verified = VerifiedArtifact(stored)
      config.platform.audit(verified, release)
      verifiedArtifact = verified
      _state.value = UpdatePhase.ReadyToInstall(release, verified)
    } catch (failure: CancellationException) {
      throw failure
    } catch (failure: Throwable) {
      val stage = if (downloadedArtifact != null || failure is UpdateFailure.VerificationFailed) {
        UpdateStage.VERIFY
      } else {
        UpdateStage.DOWNLOAD
      }
      downloadedArtifact?.let { artifact ->
        withContext(NonCancellable) { runCatching { config.artifactStore.delete(artifact) } }
      }
      handleFailure(failure, stage, release)
    }
  }

  suspend fun install() {
    if (isDisabled()) return
    val ready = state.value as? UpdatePhase.ReadyToInstall
      ?: (state.value as? UpdatePhase.Failed)
        ?.takeIf { it.stage == UpdateStage.INSTALL || it.stage == UpdateStage.PERMISSION }
        ?.let { verifiedArtifact?.let { artifact -> UpdatePhase.ReadyToInstall(artifact.stored.release, artifact) } }
      ?: return
    operationMutex.withLock {
      if (!config.platform.canInstall()) {
        _state.value = UpdatePhase.PermissionRequired(ready.release, ready.artifact)
        return
      }
      _state.value = UpdatePhase.Installing(ready.release)
      try {
        when (val result = config.platform.install(ready.artifact, ready.release)) {
          InstallResult.Success -> {
            config.artifactStore.delete(ready.artifact.stored)
            verifiedArtifact = null
            _state.value = UpdatePhase.Idle()
          }
          InstallResult.Cancelled -> fail(UpdateFailure.InstallCancelledByUser, UpdateStage.INSTALL, ready.release)
          is InstallResult.Failure -> fail(result.failure, UpdateStage.INSTALL, ready.release)
        }
      } catch (failure: CancellationException) {
        throw failure
      } catch (failure: Throwable) {
        handleFailure(failure, UpdateStage.INSTALL, ready.release)
      }
    }
  }

  suspend fun requestInstallPermission() {
    if (isDisabled()) return
    val pending = state.value as? UpdatePhase.PermissionRequired ?: return
    try {
      config.platform.requestInstallPermission()
      if (config.platform.canInstall()) {
        _state.value = UpdatePhase.ReadyToInstall(pending.release, pending.artifact)
      }
    } catch (failure: CancellationException) {
      throw failure
    } catch (failure: Throwable) {
      handleFailure(failure, UpdateStage.PERMISSION, pending.release)
    }
  }

  suspend fun retry() {
    when (val current = state.value) {
      is UpdatePhase.Failed -> when (current.stage) {
        UpdateStage.CHECK -> checkForUpdates()
        UpdateStage.DOWNLOAD -> current.release?.let { download(it) }
        UpdateStage.VERIFY -> current.release?.let { download(it) }
        UpdateStage.PERMISSION, UpdateStage.INSTALL -> install()
      }
      else -> Unit
    }
  }

  fun cancel() {
    if (isDisabled()) return
    downloadJob?.cancel()
    _state.value = UpdatePhase.Idle()
  }

  suspend fun snooze(release: ReleaseInfo, duration: Duration = snoozeDuration) {
    if (isDisabled()) return
    val until = config.clock.now() + duration
    config.storage.transaction { snapshot ->
      snapshot.with(StorageKeys.SNOOZED_VERSION, release.version.normalized)
        .with(StorageKeys.SNOOZE_UNTIL, until.toString()) to Unit
    }
    _state.value = UpdatePhase.Idle()
  }

  suspend fun skip(release: ReleaseInfo) {
    if (isDisabled()) return
    config.storage.transaction { snapshot ->
      val existing = snapshot[StorageKeys.SKIPPED_VERSIONS]?.split('\u001F').orEmpty()
      val updated = (existing + release.version.normalized).distinct().joinToString("\u001F")
      snapshot.with(StorageKeys.SKIPPED_VERSIONS, updated) to Unit
    }
    _state.value = UpdatePhase.Idle()
  }

  private suspend fun persistSuccessfulCheck(now: String) {
    config.storage.transaction { snapshot -> snapshot.with(StorageKeys.LAST_SUCCESSFUL_CHECK, now) to Unit }
  }

  private fun handleFailure(failure: Throwable, stage: UpdateStage, release: ReleaseInfo? = null) {
    val typed = failure as? UpdateFailure ?: UpdateFailure.UnknownError(failure.message)
    val retryable = typed is UpdateFailure.NetworkUnavailable || typed is UpdateFailure.Timeout ||
      typed is UpdateFailure.HttpError || typed is UpdateFailure.RateLimited
    fail(typed, stage, release, retryable)
  }

  private fun fail(failure: UpdateFailure, stage: UpdateStage, release: ReleaseInfo?, retryable: Boolean = false) {
    _state.value = UpdatePhase.Failed(failure, stage, retryable, release)
  }

  private val snoozeDuration: Duration get() = config.policyConfig.snoozeDuration

  private fun isDisabled(): Boolean = config.disabledReason != null

  fun dispose() {
    scope.cancel()
  }
}

object StorageKeys {
  const val LAST_SUCCESSFUL_CHECK = "last_successful_check"
  const val SKIPPED_VERSIONS = "skipped_versions"
  const val SNOOZED_VERSION = "snoozed_version"
  const val SNOOZE_UNTIL = "snooze_until"
  const val INSTALLATION_ID = "installation_id"
  const val WHATS_NEW_SEEN = "whats_new_seen"
  const val WHATS_NEW_CACHE = "whats_new_cache"
  const val GITHUB_ETAG = "github_etag"
  const val GITHUB_LAST_MODIFIED = "github_last_modified"
  const val GITHUB_CACHE = "github_cache"
}
