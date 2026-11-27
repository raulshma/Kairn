package com.raulshma.kairn.core

import com.raulshma.kairn.testing.FakeArtifactDownloader
import com.raulshma.kairn.testing.FakeArtifactStore
import com.raulshma.kairn.testing.FakeClock
import com.raulshma.kairn.testing.FakeHttpTransport
import com.raulshma.kairn.testing.FakePlatform
import com.raulshma.kairn.testing.FakeReleaseSource
import com.raulshma.kairn.testing.FakeStorage
import com.raulshma.kairn.testing.testRelease
import com.raulshma.kairn.testing.testStoredArtifact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateControllerTest {
  private class Fixture(
    scope: TestScope,
    release: ReleaseInfo = testRelease(),
    disabledReason: DisabledReason? = null,
  ) {
    val source = FakeReleaseSource(listOf(release))
    val storage = FakeStorage()
    val platform = FakePlatform()
    val downloader = FakeArtifactDownloader().apply { stored = testStoredArtifact(release) }
    val store = FakeArtifactStore()
    val clock = FakeClock()
    val controller = UpdateKit.create {
      currentVersion = AppVersion.parse("1.0.0", 1)
      versionCode = 1
      installationId = "test-installation"
      this.source = this@Fixture.source
      http = FakeHttpTransport()
      this.storage = this@Fixture.storage
      this.platform = this@Fixture.platform
      this.downloader = this@Fixture.downloader
      artifactStore = store
      this.clock = this@Fixture.clock
      this.scope = scope.backgroundScope
      this.disabledReason = disabledReason
    }
  }

  @Test fun checkDownloadVerifyAndInstallGoldenPath() = runTest {
    val fixture = Fixture(this)
    val available = fixture.source.releases.single()
    fixture.controller.checkForUpdates()
    assertIs<UpdatePhase.Available>(fixture.controller.state.value)
    fixture.controller.download(available)
    val ready = assertIs<UpdatePhase.ReadyToInstall>(fixture.controller.state.value)
    assertEquals(ready.artifact, fixture.platform.audited)
    fixture.controller.install()
    assertIs<UpdatePhase.Idle>(fixture.controller.state.value)
    assertEquals(1, fixture.platform.installs)
    assertTrue(fixture.store.deleted.contains(ready.artifact.stored))
    assertEquals(fixture.clock.now().toString(), fixture.storage.snapshot.value[StorageKeys.LAST_SUCCESSFUL_CHECK])
  }

  @Test fun concurrentChecksAreCoalesced() = runTest {
    val fixture = Fixture(this)
    fixture.source.gate = CompletableDeferred()
    val first = async { fixture.controller.checkForUpdates() }
    val second = async { fixture.controller.checkForUpdates(CheckTrigger.STARTUP) }
    runCurrent()
    fixture.source.gate!!.complete(Unit)
    first.await()
    second.await()
    assertEquals(1, fixture.source.calls)
  }

  @Test fun failedCheckDoesNotAdvanceCadenceAndCanRetry() = runTest {
    val fixture = Fixture(this)
    fixture.source.failure = UpdateFailure.NetworkUnavailable
    fixture.controller.checkForUpdates()
    val failed = assertIs<UpdatePhase.Failed>(fixture.controller.state.value)
    assertEquals(UpdateFailure.NetworkUnavailable, failed.failure)
    assertTrue(failed.retryable)
    assertNull(fixture.storage.snapshot.value[StorageKeys.LAST_SUCCESSFUL_CHECK])
    fixture.source.failure = null
    fixture.controller.retry()
    assertIs<UpdatePhase.Available>(fixture.controller.state.value)
  }

  @Test fun missingDigestNeverReachesInstall() = runTest {
    val release = testRelease(digest = null)
    val fixture = Fixture(this, release)
    fixture.controller.checkForUpdates()
    fixture.controller.download(release)
    val failed = assertIs<UpdatePhase.Failed>(fixture.controller.state.value)
    assertEquals(VerificationFailureReason.MISSING_DIGEST, assertIs<UpdateFailure.VerificationFailed>(failed.failure).reason)
    assertEquals(0, fixture.platform.installs)
  }

  @Test fun digestMismatchDeletesArtifactAndReportsVerificationStage() = runTest {
    val release = testRelease()
    val fixture = Fixture(this, release)
    val invalid = testStoredArtifact(release).copy(digest = "b".repeat(64))
    fixture.downloader.stored = invalid
    fixture.controller.checkForUpdates()

    fixture.controller.download(release)

    val failed = assertIs<UpdatePhase.Failed>(fixture.controller.state.value)
    assertEquals(UpdateStage.VERIFY, failed.stage)
    assertEquals(VerificationFailureReason.DIGEST_MISMATCH, assertIs<UpdateFailure.VerificationFailed>(failed.failure).reason)
    assertTrue(fixture.store.deleted.contains(invalid))
    assertEquals(0, fixture.platform.installs)
  }

  @Test fun platformAuditRejectionDeletesArtifactAndReportsVerificationStage() = runTest {
    val release = testRelease()
    val fixture = Fixture(this, release)
    val stored = fixture.downloader.stored!!
    fixture.platform.auditFailure = UpdateFailure.VerificationFailed(VerificationFailureReason.SIGNING_CERTIFICATE_MISMATCH)
    fixture.controller.checkForUpdates()

    fixture.controller.download(release)

    val failed = assertIs<UpdatePhase.Failed>(fixture.controller.state.value)
    assertEquals(UpdateStage.VERIFY, failed.stage)
    assertEquals(VerificationFailureReason.SIGNING_CERTIFICATE_MISMATCH, assertIs<UpdateFailure.VerificationFailed>(failed.failure).reason)
    assertTrue(fixture.store.deleted.contains(stored))
    assertEquals(0, fixture.platform.installs)
  }

  @Test fun insufficientStorageFailsBeforeDownload() = runTest {
    val fixture = Fixture(this)
    fixture.store.available = 1
    fixture.controller.checkForUpdates()
    fixture.controller.download(fixture.source.releases.single())
    assertIs<UpdateFailure.InsufficientStorage>(assertIs<UpdatePhase.Failed>(fixture.controller.state.value).failure)
    assertEquals(0, fixture.downloader.calls)
  }

  @Test fun permissionResumeAndInstallFailureRetry() = runTest {
    val fixture = Fixture(this)
    fixture.platform.installAllowed = false
    fixture.controller.checkForUpdates()
    fixture.controller.download(fixture.source.releases.single())
    fixture.controller.install()
    assertIs<UpdatePhase.PermissionRequired>(fixture.controller.state.value)
    fixture.platform.installAllowed = true
    fixture.controller.requestInstallPermission()
    assertIs<UpdatePhase.ReadyToInstall>(fixture.controller.state.value)
    fixture.platform.installResult = InstallResult.Failure(UpdateFailure.InstallError(1))
    fixture.controller.install()
    assertEquals(UpdateStage.INSTALL, assertIs<UpdatePhase.Failed>(fixture.controller.state.value).stage)
    fixture.platform.installResult = InstallResult.Success
    fixture.controller.retry()
    assertEquals(2, fixture.platform.installs)
  }

  @Test fun cancellationDoesNotBecomeFailure() = runTest {
    val fixture = Fixture(this)
    fixture.downloader.gate = CompletableDeferred()
    fixture.controller.checkForUpdates()
    val job = async { fixture.controller.download(fixture.source.releases.single()) }
    runCurrent()
    fixture.controller.cancel()
    assertFailsWith<CancellationException> { job.await() }
    assertIs<UpdatePhase.Idle>(fixture.controller.state.value)
  }

  @Test fun pendingArtifactRestoresOnlyAfterAudit() = runTest {
    val release = testRelease()
    val fixture = Fixture(this, release)
    fixture.store.pendingArtifact = testStoredArtifact(release)
    fixture.controller.initialize()
    assertIs<UpdatePhase.ReadyToInstall>(fixture.controller.state.value)
    assertEquals(fixture.store.pendingArtifact, fixture.store.revalidated)
  }

  @Test fun corruptedPendingArtifactIsDeleted() = runTest {
    val release = testRelease()
    val fixture = Fixture(this, release)
    val stored = testStoredArtifact(release)
    fixture.store.pendingArtifact = stored
    fixture.store.revalidationFailure = UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
    fixture.controller.initialize()
    assertEquals(UpdateStage.VERIFY, assertIs<UpdatePhase.Failed>(fixture.controller.state.value).stage)
    assertTrue(fixture.store.deleted.contains(stored))
  }

  @Test fun disabledControllerNeverTouchesUpdatePorts() = runTest {
    val fixture = Fixture(this, disabledReason = DisabledReason.DISTRIBUTION_MANAGED)
    val expected = UpdatePhase.Disabled(DisabledReason.DISTRIBUTION_MANAGED)
    assertEquals(expected, fixture.controller.state.value)

    fixture.controller.initialize()
    fixture.controller.checkForUpdates()
    fixture.controller.download(fixture.source.releases.single())
    fixture.controller.install()
    fixture.controller.requestInstallPermission()
    fixture.controller.retry()
    fixture.controller.cancel()

    assertEquals(expected, fixture.controller.state.value)
    assertEquals(0, fixture.source.calls)
    assertEquals(0, fixture.downloader.calls)
    assertEquals(0, fixture.platform.installs)
    assertTrue(fixture.storage.snapshot.value.values.isEmpty())
  }

  @Test fun automaticCadenceSuppressionDoesNotFetch() = runTest {
    val fixture = Fixture(this)
    fixture.storage.write(StorageSnapshot(mapOf(StorageKeys.LAST_SUCCESSFUL_CHECK to fixture.clock.now().toString())))
    fixture.controller.checkForUpdates(CheckTrigger.STARTUP)
    assertEquals(0, fixture.source.calls)
    assertIs<UpdatePhase.Idle>(fixture.controller.state.value)
  }
}
