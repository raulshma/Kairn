package com.raulshma.kairn.android

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Looper
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ArtifactRef
import com.raulshma.kairn.core.ArtifactSession
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.VerifiedArtifact
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AndroidUpdatePlatformTest {
  @get:Rule val temporaryFolder = TemporaryFolder()

  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val packageManager: PackageManager get() = context.packageManager
  private val signerA = Signature("signer-a".toByteArray())
  private val signerB = Signature("signer-b".toByteArray())
  private val signerC = Signature("signer-c".toByteArray())

  @Test
  fun `audit accepts matching package version and installed signer`() = runBlocking {
    val fixture = fixture()
    install(HOST, 1, signerA)
    archive(fixture, HOST, 2, signerA)

    platform().audit(fixture.artifact, fixture.release)
  }

  @Test
  fun `audit accepts a pinned current signer`() = runBlocking {
    val fixture = fixture()
    archive(fixture, HOST, 2, signerA)

    platform(pins = setOf(sha256(signerA))).audit(fixture.artifact, fixture.release)
  }

  @Test
  fun `audit accepts rotation rooted at the installed signer`() = runBlocking {
    val fixture = fixture()
    install(HOST, 1, signerA)
    archive(fixture, HOST, 2, signerB, history = listOf(signerA))

    platform().audit(fixture.artifact, fixture.release)
  }

  @Test
  fun `audit accepts rotation rooted at a legacy pin`() = runBlocking {
    val fixture = fixture()
    archive(fixture, HOST, 2, signerB, history = listOf(signerA))

    platform(pins = setOf(sha256(signerA))).audit(fixture.artifact, fixture.release)
  }

  @Test
  fun `audit rejects unrelated current and rotation certificates`() {
    val fixture = fixture()
    install(HOST, 1, signerA)
    archive(fixture, HOST, 2, signerB, history = listOf(signerC))

    assertVerification(VerificationFailureReason.SIGNING_CERTIFICATE_MISMATCH) {
      platform(pins = setOf(sha256(signerA))).audit(fixture.artifact, fixture.release)
    }
  }

  @Test
  fun `audit falls back to legacy signatures when signing info is absent`() = runBlocking {
    val fixture = fixture()
    install(HOST, 1, signerA)
    val archiveInfo = packageInfo(HOST, 2, signerA).apply {
      signingInfo = null
      signatures = arrayOf(signerA)
    }
    archive(fixture, archiveInfo)

    platform().audit(fixture.artifact, fixture.release)
  }

  @Test
  fun `audit rejects missing signatures`() {
    val fixture = fixture()
    archive(fixture, packageInfo(HOST, 2))

    assertVerification(VerificationFailureReason.INVALID_SIGNATURE) {
      platform(pins = setOf(sha256(signerA))).audit(fixture.artifact, fixture.release)
    }
  }

  @Test
  fun `audit rejects another package`() {
    val fixture = fixture()
    archive(fixture, OTHER, 2, signerA)

    assertVerification(VerificationFailureReason.PACKAGE_ID_MISMATCH) {
      platform(pins = setOf(sha256(signerA))).audit(fixture.artifact, fixture.release)
    }
  }

  @Test
  fun `audit rejects equal and lower long version codes`() {
    val fixture = fixture()
    install(HOST, 2, signerA)
    archive(fixture, HOST, 2, signerA)

    assertVerification(VerificationFailureReason.DOWNGRADE_BLOCKED) {
      platform().audit(fixture.artifact, fixture.release)
    }

    archive(fixture, HOST, 1, signerA)
    assertVerification(VerificationFailureReason.DOWNGRADE_BLOCKED) {
      platform().audit(fixture.artifact, fixture.release)
    }
  }

  @Test
  fun `audit compares version codes above the legacy int range`() {
    val fixture = fixture()
    install(HOST, 0x1_0000_0001L, signerA)
    archive(fixture, HOST, 0x1_0000_0000L, signerA)

    assertVerification(VerificationFailureReason.DOWNGRADE_BLOCKED) {
      platform().audit(fixture.artifact, fixture.release)
    }
  }

  @Test
  fun `audit rejects modified artifact bytes`() {
    val fixture = fixture()
    fixture.file.appendBytes("tampered".toByteArray())

    assertVerification(VerificationFailureReason.SIZE_MISMATCH) {
      platform(pins = setOf(sha256(signerA))).audit(fixture.artifact, fixture.release)
    }
  }

  @Test
  fun `install commits a full session and configures exact package and size`() = runBlocking {
    val fixture = fixture()
    install(HOST, 1, signerA)
    archive(fixture, HOST, 2, signerA)
    shadowOf(packageManager).setCanRequestPackageInstalls(true)

    val platform = platform()
    val params = platform.newSessionParams(fixture.artifact.stored.sizeBytes)
    assertEquals(
      PackageInstaller.SessionParams.MODE_FULL_INSTALL,
      sessionParamField(params, "mode"),
    )
    assertEquals(HOST, sessionParamField(params, "appPackageName"))
    assertEquals(fixture.file.length(), sessionParamField(params, "sizeBytes"))

    val install = async(Dispatchers.Default) { platform.install(fixture.artifact, fixture.release) }
    withTimeout(10_000) {
      while (!install.isCompleted) {
        shadowOf(Looper.getMainLooper()).idle()
        yield()
      }
    }
    val result = install.await()

    assertEquals(InstallResult.Success, result)
    val session = packageManager.packageInstaller.mySessions.single()
    assertEquals(HOST, session.appPackageName)
    assertTrue(platform.installState.value is AndroidInstallState.Completed)
  }

  @Test
  fun `status pending intent is mutable explicit and receiver is not exported`() {
    val pendingIntent = platform().statusReceiverPendingIntent(42)
    assertFalse(shadowOf(pendingIntent).isImmutable)
    val intent = shadowOf(pendingIntent).savedIntent
    assertEquals(ComponentName(context, UpdateStatusReceiver::class.java), intent.component)
    assertEquals(context.packageName, intent.`package`)
    assertEquals(AndroidUpdatePlatform.INSTALL_STATUS_ACTION, intent.action)
    assertEquals(42, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))

    val receiver = packageManager.getReceiverInfo(intent.component!!, 0)
    assertFalse(receiver.exported)
  }

  @Test
  @Config(sdk = [31])
  fun `status pending intent is explicitly mutable on API 31 and later`() {
    val pendingIntent = platform().statusReceiverPendingIntent(42)

    assertFalse(shadowOf(pendingIntent).isImmutable)
    assertTrue(shadowOf(pendingIntent).flags and PendingIntent.FLAG_MUTABLE != 0)
    assertEquals(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, shadowOf(pendingIntent).flags)
  }

  @Test
  fun `initialize cleans artifacts with the installed host version`() = runBlocking {
    val installed = install(HOST, 42, signerA)
    installed.versionName = "1.2.3"
    shadowOf(packageManager).installPackage(installed)
    val store = RecordingArtifactStore()

    platform(store = store).initialize()

    assertEquals(AppVersion.parse("1.2.3", 42), store.cleanedWith)
  }

  @Test
  fun `initialize is a no-op when the host is not installed`() = runBlocking {
    val store = RecordingArtifactStore()

    platform(store = store).initialize()

    assertNull(store.cleanedWith)
  }

  private fun sessionParamField(params: PackageInstaller.SessionParams, name: String): Any =
    requireNotNull(params.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(params))

  private fun platform(
    pins: Set<String> = emptySet(),
    store: ArtifactStore? = null,
  ) = AndroidUpdatePlatform(context, HOST, pins, artifactStore = store)

  private fun fixture(): Fixture {
    val file = temporaryFolder.newFile("update-${System.nanoTime()}.apk")
    ZipOutputStream(file.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
      zip.write(byteArrayOf(3, 0, 0, 0))
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("classes.dex"))
      zip.write("dex\n035\u0000".toByteArray())
      zip.closeEntry()
    }
    val asset = ReleaseAsset(
      id = "apk",
      name = file.name,
      downloadUrl = "https://example.com/${file.name}",
      sizeBytes = file.length(),
      digest = sha256(file.readBytes()),
      format = PackageFormat.APK,
    )
    val release = ReleaseInfo("release", AppVersion.parse("2.0.0", 2), "v2.0.0", assets = listOf(asset))
    val stored = StoredArtifact(
      ref = ArtifactRef(asset.id, release.version, file.name),
      release = release,
      path = file.absolutePath,
      sizeBytes = file.length(),
      digest = asset.digest!!,
      validatorTag = "test",
    )
    return Fixture(file, VerifiedArtifact(stored), release)
  }

  private fun archive(
    fixture: Fixture,
    packageName: String,
    versionCode: Long,
    signer: Signature,
    history: List<Signature> = emptyList(),
  ) = archive(fixture, packageInfo(packageName, versionCode, signer, history))

  private fun archive(fixture: Fixture, info: PackageInfo) {
    shadowOf(packageManager).setPackageArchiveInfo(fixture.file.absolutePath, info)
  }

  private fun install(
    packageName: String,
    versionCode: Long,
    signer: Signature?,
  ): PackageInfo {
    val info = packageInfo(packageName, versionCode, signer)
    info.applicationInfo = ApplicationInfo().apply { this.packageName = packageName }
    shadowOf(packageManager).installPackage(info)
    return info
  }

  private fun packageInfo(
    packageName: String,
    versionCode: Long,
    signer: Signature? = null,
    history: List<Signature> = emptyList(),
  ) = PackageInfo().apply {
    this.packageName = packageName
    versionName = "1.0.0"
    setLongVersionCode(versionCode)
    signingInfo = SigningInfo().also { info ->
      val shadow = shadowOf(info)
      shadow.setSignatures(listOfNotNull(signer).toTypedArray())
      shadow.setPastSigningCertificates(history.toTypedArray())
    }
  }

  private fun assertVerification(
    reason: VerificationFailureReason,
    block: suspend () -> Unit,
  ) {
    val failure = assertThrows(UpdateFailure.VerificationFailed::class.java) {
      runBlocking { block() }
    }
    assertEquals(reason, failure.reason)
  }

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun sha256(signature: Signature): String = sha256(signature.toByteArray())

  private data class Fixture(
    val file: File,
    val artifact: VerifiedArtifact,
    val release: ReleaseInfo,
  )

  private class RecordingArtifactStore : ArtifactStore {
    var cleanedWith: AppVersion? = null

    override suspend fun availableBytes(): Long = Long.MAX_VALUE
    override suspend fun begin(
      asset: ReleaseAsset,
      expectedSize: Long,
      validatorTag: String,
    ): ArtifactSession = error("Not used")

    override suspend fun pending(): StoredArtifact? = null
    override suspend fun revalidate(artifact: StoredArtifact) = Unit
    override suspend fun delete(artifact: StoredArtifact) = Unit
    override suspend fun cleanup(currentVersion: AppVersion) {
      cleanedWith = currentVersion
    }
  }
}

private const val HOST = "com.raulshma.kairn.host"
private const val OTHER = "com.raulshma.kairn.other"
