package com.raulshma.kairn.android

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.ArtifactVerifier
import com.raulshma.kairn.core.InstallResult
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdatePlatform
import com.raulshma.kairn.core.VerifiedArtifact
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.File
import java.io.FileInputStream
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Android self-update implementation. The host must only set [requestUpdateOwnership] after it
 * has proven that it is entitled to become the package's update owner; the platform additionally
 * restricts the request to Android 14 (API 34) and later.
 */
class AndroidUpdatePlatform(
  context: Context,
  private val packageName: String,
  pinnedCertificateSha256: Set<String> = emptySet(),
  private val requestUpdateOwnership: Boolean = false,
  private val artifactStore: ArtifactStore? = null,
) : UpdatePlatform {
  private val context: Context = context.applicationContext
  private val packageManager: PackageManager get() = context.packageManager

  private val pinnedCertificates: List<ByteArray> = pinnedCertificateSha256.map { pin ->
    ArtifactVerifier.decodeDigest(pin)
      ?: throw UpdateFailure.InvalidConfiguration("Invalid pinned SHA-256 certificate: $pin")
  }

  private val activeInstalls = ConcurrentHashMap<Int, ActiveInstall>()

  private val _installState = MutableStateFlow<AndroidInstallState>(AndroidInstallState.Idle)
  val installState: StateFlow<AndroidInstallState> = _installState.asStateFlow()

  init {
    require(packageName.isNotBlank()) { "packageName must not be blank" }
  }

  /** Purges stale artifacts when the platform is used directly instead of through UpdateController. */
  suspend fun initialize() {
    val store = artifactStore ?: return
    val installed = try {
      packageManager.getPackageInfo(packageName, 0)
    } catch (_: PackageManager.NameNotFoundException) {
      return
    }
    val versionCode = packageInfoLongVersionCode(installed)
    store.cleanup(AppVersion(installed.versionName ?: versionCode.toString(), versionCode))
  }

  override suspend fun audit(artifact: VerifiedArtifact, release: ReleaseInfo) = withContext(Dispatchers.IO) {
    val asset = release.assets.firstOrNull { it.id == artifact.stored.ref.assetId }
      ?: throw UpdateFailure.InvalidConfiguration("Release does not contain the stored artifact")
    if (asset.format != PackageFormat.APK) {
      throw UpdateFailure.InvalidConfiguration("Android updates require an APK asset")
    }
    if (artifact.stored.ref.version != release.version) {
      throw UpdateFailure.InvalidConfiguration("Stored artifact version does not match the release")
    }

    // Recheck the core size/digest contract and the bytes on disk before trusting archive metadata.
    ArtifactVerifier.verify(artifact.stored, asset)
    verifyFileDigest(artifact)
    val archive = readArchiveInfo(artifact.stored.path)
    if (archive.packageName != packageName) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.PACKAGE_ID_MISMATCH)
    }

    val installed = readInstalledInfo()
    if (installed != null && packageInfoLongVersionCode(archive) <= packageInfoLongVersionCode(installed)) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.DOWNGRADE_BLOCKED)
    }

    val archiveCertificates = certificates(archive)
    if (archiveCertificates.current.isEmpty()) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_SIGNATURE)
    }
    val installedCertificates = installed?.let(::certificates)
    if (installed != null && installedCertificates?.current?.isEmpty() != false) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_SIGNATURE)
    }
    if (!certificatesAreTrusted(archiveCertificates, installedCertificates)) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.SIGNING_CERTIFICATE_MISMATCH)
    }
  }

  override fun canInstall(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      packageManager.canRequestPackageInstalls()
    } else {
      Settings.Secure.getInt(
        context.contentResolver,
        Settings.Secure.INSTALL_NON_MARKET_APPS,
        0,
      ) == 1
    }
  }

  override suspend fun requestInstallPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:$packageName"),
      )
    } else {
      Intent(Settings.ACTION_SECURITY_SETTINGS)
    }
    launch(intent)
  }

  /** Re-evaluates the unknown-sources grant after the host resumes from system settings. */
  fun resumeInstallPermission(): Boolean = canInstall()

  /** Launches the confirmation UI supplied by PackageInstaller, if one has been received. */
  fun resumeInstall(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
    val pending = _installState.value as? AndroidInstallState.PendingUserAction ?: return false
    val confirmation = pending.confirmationIntent ?: return false
    return try {
      launch(confirmation)
      true
    } catch (_: android.content.ActivityNotFoundException) {
      false
    }
  }

  override suspend fun install(artifact: VerifiedArtifact, release: ReleaseInfo): InstallResult {
    if (!canInstall()) {
      val failure = UpdateFailure.InvalidConfiguration("Unknown-sources install permission is not granted")
      _installState.value = AndroidInstallState.Completed(InstallResult.Failure(failure))
      return InstallResult.Failure(failure)
    }

    // This is deliberately repeated here: callers can invoke the platform without the controller.
    audit(artifact, release)
    val installer = context.packageManager.packageInstaller
    val handler = Handler(Looper.getMainLooper())
    val result = CompletableDeferred<InstallResult>()
    val callback = object : PackageInstaller.SessionCallback() {
      override fun onActiveChanged(sessionId: Int, active: Boolean) = Unit
      override fun onBadgingChanged(sessionId: Int) = Unit
      override fun onCreated(sessionId: Int) = Unit
      override fun onProgressChanged(sessionId: Int, progress: Float) = Unit

      override fun onFinished(sessionId: Int, success: Boolean) {
        // Failure status details (and pending user-action intents) arrive at the explicit receiver.
        if (success) handleStatus(sessionId, PackageInstaller.STATUS_SUCCESS, null, null, result)
      }
    }

    var sessionId: Int? = null
    statusDispatchers[context.packageName] = WeakReference(this)
    installer.registerSessionCallback(callback, handler)
    try {
      val params = newSessionParams(artifact.stored.sizeBytes)
      sessionId = installer.createSession(params)
      val active = ActiveInstall(result)
      activeInstalls[sessionId] = active
      _installState.value = AndroidInstallState.Active(sessionId)

      installer.openSession(sessionId).use { session ->
        writeVerifiedApk(session, artifact)
        session.commit(statusReceiver(sessionId))
      }
      return result.await()
    } finally {
      sessionId?.let { id ->
        activeInstalls.remove(id)?.let { runCatching { installer.abandonSession(id) } }
      }
      installer.unregisterSessionCallback(callback)
      statusDispatchers[context.packageName]?.takeIf { it.get() === this }?.let {
        statusDispatchers.remove(context.packageName, it)
      }
    }
  }

  internal fun newSessionParams(size: Long): PackageInstaller.SessionParams =
    PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
      setAppPackageName(packageName)
      setSize(size)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        setInstallerPackageName(context.packageName)
        if (requestUpdateOwnership) requestUpdateOwnershipIfPermitted(this)
      }
    }

  @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
  @SuppressLint("MissingPermission")
  private fun requestUpdateOwnershipIfPermitted(params: PackageInstaller.SessionParams) {
    // Update ownership is signature-gated; a missing permission must retain normal user confirmation.
    if (context.checkSelfPermission(ENFORCE_UPDATE_OWNERSHIP_PERMISSION) != PackageManager.PERMISSION_GRANTED) return
    params.setRequestUpdateOwnership(true)
  }

  internal fun statusReceiver(sessionId: Int): IntentSender =
    statusReceiverPendingIntent(sessionId).intentSender

  internal fun statusReceiverPendingIntent(sessionId: Int): PendingIntent {
    val intent = Intent(context, UpdateStatusReceiver::class.java)
      .setAction(INSTALL_STATUS_ACTION)
      .setPackage(context.packageName)
      .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
    // PackageInstaller.Session.commit() populates status extras (including the user-action
    // intent) on this receiver, so API 31+ requires an explicitly mutable PendingIntent;
    // commit() rejects an immutable one with "status receiver should come from a mutable
    // PendingIntent". Before API 31 PendingIntents are mutable by default. The explicit
    // component/package and non-exported receiver keep this safe to hand to the installer.
    val mutabilityFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      PendingIntent.FLAG_MUTABLE
    } else {
      0
    }
    return PendingIntent.getBroadcast(
      context,
      sessionId,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or mutabilityFlag,
    )
  }

  private fun launch(intent: Intent) {
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
  }

  private fun readArchiveInfo(path: String): PackageInfo {
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      PackageManager.GET_SIGNING_CERTIFICATES
    } else {
      PackageManager.GET_SIGNATURES
    }
    return try {
      packageManager.getPackageArchiveInfo(path, flags)
        ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_SIGNATURE)
    } catch (failure: UpdateFailure) {
      throw failure
    } catch (_: RuntimeException) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_SIGNATURE)
    }
  }

  private fun readInstalledInfo(): PackageInfo? = try {
    packageManager.getPackageInfo(
      packageName,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
      } else {
        PackageManager.GET_SIGNATURES
      },
    )
  } catch (_: PackageManager.NameNotFoundException) {
    null
  }

  private fun certificates(info: PackageInfo): Certificates {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val signingInfo: SigningInfo? = info.signingInfo
      val current = signingInfo?.apkContentsSigners.orEmpty().map(::certificateDigest)
      if (current.isNotEmpty()) {
        return Certificates(
          current = current,
          history = signingInfo?.signingCertificateHistory.orEmpty().map(::certificateDigest),
        )
      }
    }
    // Legacy packages, and defensive fallback if a provider omits SigningInfo.
    return Certificates(info.signatures.orEmpty().map(::certificateDigest), emptyList())
  }

  private fun certificateDigest(signature: android.content.pm.Signature): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())

  private fun certificatesAreTrusted(candidate: Certificates, installed: Certificates?): Boolean {
    val installedCurrent = installed?.current.orEmpty()
    val anchors = installedCurrent + installed?.history.orEmpty() + pinnedCertificates
    if (candidate.current.all { certificateMatchesAny(it, anchors) }) return true

    // A single-signer rotation is accepted when its history is rooted at the currently installed
    // signer or a configured pin. Multiple-signer updates must match every current signer above.
    if (candidate.current.size != 1) return false
    val rootedAtInstalledSigner = installedCurrent.isNotEmpty() &&
      candidate.history.any { certificateMatchesAny(it, installedCurrent) }
    val rootedAtPin = candidate.history.any { certificateMatchesAny(it, pinnedCertificates) }
    return rootedAtInstalledSigner || rootedAtPin
  }

  private fun certificateMatchesAny(candidate: ByteArray, trusted: List<ByteArray>): Boolean =
    trusted.any { MessageDigest.isEqual(candidate, it) }

  private fun verifyFileDigest(artifact: VerifiedArtifact) {
    val file = File(artifact.stored.path)
    if (!file.isFile || file.length() != artifact.stored.sizeBytes) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)
    }
    val expected = ArtifactVerifier.decodeDigest(artifact.stored.digest)
      ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
      val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
      }
    }
    if (!ArtifactVerifier.constantTimeEquals(expected, digest.digest())) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
    }
  }

  private fun writeVerifiedApk(session: PackageInstaller.Session, artifact: VerifiedArtifact) {
    val file = File(artifact.stored.path)
    if (file.length() != artifact.stored.sizeBytes) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)
    }
    val expectedDigest = ArtifactVerifier.decodeDigest(artifact.stored.digest)
      ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
    val digest = MessageDigest.getInstance("SHA-256")
    var copied = 0L
    session.openWrite("kairn-update.apk", 0, artifact.stored.sizeBytes).use { output ->
      FileInputStream(file).use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          output.write(buffer, 0, read)
          digest.update(buffer, 0, read)
          copied += read
        }
      }
      if (copied != artifact.stored.sizeBytes) {
        throw UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)
      }
      session.fsync(output)
    }
    if (!ArtifactVerifier.constantTimeEquals(expectedDigest, digest.digest())) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
    }
  }

  private fun handleStatus(
    sessionId: Int,
    status: Int,
    message: String?,
    confirmationIntent: Intent?,
    deferred: CompletableDeferred<InstallResult>? = null,
  ) {
    val active = activeInstalls[sessionId] ?: return
    val outcome = mapInstallOutcome(sessionId, status, message, confirmationIntent)
    if (outcome is AndroidInstallOutcome.PendingUserAction) {
      val currentIntent = outcome.confirmationIntent ?: active.confirmationIntent
      active.confirmationIntent = currentIntent
      _installState.value = AndroidInstallState.PendingUserAction(sessionId, currentIntent)
      if (currentIntent != null) resumeInstall()
      return
    }
    if (!activeInstalls.remove(sessionId, active)) return
    val result = requireNotNull(outcome.toInstallResult())
    _installState.value = AndroidInstallState.Completed(result)
    (deferred ?: active.result).complete(result)
  }

  private data class Certificates(val current: List<ByteArray>, val history: List<ByteArray>)

  private class ActiveInstall(val result: CompletableDeferred<InstallResult>) {
    @Volatile var confirmationIntent: Intent? = null
  }

  internal companion object {
    internal const val INSTALL_STATUS_ACTION = "com.raulshma.kairn.android.INSTALL_STATUS"
    private const val ENFORCE_UPDATE_OWNERSHIP_PERMISSION = "android.permission.ENFORCE_UPDATE_OWNERSHIP"
    private val statusDispatchers = ConcurrentHashMap<String, WeakReference<AndroidUpdatePlatform>>()

    internal fun dispatchStatus(context: Context, intent: Intent) {
      if (intent.action != INSTALL_STATUS_ACTION || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) return
      val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
      if (sessionId < 0) return
      @Suppress("DEPRECATION")
      val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
      statusDispatchers[context.packageName]?.get()?.handleStatus(
        sessionId = sessionId,
        status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_INVALID),
        message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
        confirmationIntent = confirmation,
      )
    }
  }
}

/** PackageInfoCompat.getLongVersionCode equivalent, without an additional AndroidX dependency. */
internal fun packageInfoLongVersionCode(info: PackageInfo): Long =
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
    info.longVersionCode
  } else {
    ((info.versionCode.toLong() and 0xffffffffL) shl 32) or
      (legacyMajorVersionBits(info) and 0xffffffffL)
  }

private fun legacyMajorVersionBits(info: PackageInfo): Long = try {
  // API 37's public stubs no longer expose this legacy field; API 24-27 devices still have it.
  info.javaClass.getField("majorVersionBits").getInt(info).toLong() and 0xffffffffL
} catch (_: NoSuchFieldException) {
  0L
}
