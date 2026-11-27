package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ArtifactRef
import com.raulshma.kairn.core.ArtifactSession
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.ArtifactVerifier
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateFailure.InvalidConfiguration
import com.raulshma.kairn.core.UpdateFailure.VerificationFailed
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class FileArtifactStore(
  directory: File,
  private val storageMargin: Double = DEFAULT_STORAGE_MARGIN,
  private val maxArtifactBytes: Long = DEFAULT_MAX_ARTIFACT_BYTES,
  private val maxSidecarBytes: Long = DEFAULT_MAX_SIDECAR_BYTES,
) : ArtifactStore {
  constructor(directory: File, security: SecurityConfig) : this(
    directory = directory,
    storageMargin = security.storageMargin,
    maxArtifactBytes = security.maxArtifactBytes,
  )

  val directory: File = directory.absoluteFile.canonicalFile
  private val mutex = Mutex()
  private val activeSessions = mutableSetOf<String>()
  private val json = Json {
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = false
  }

  init {
    require(storageMargin.isFinite() && storageMargin >= 1.0)
    require(maxArtifactBytes > 0)
    require(maxSidecarBytes > 0)
    if (this.directory.exists()) {
      check(this.directory.isDirectory) { "Artifact directory is not a directory" }
    } else {
      check(this.directory.mkdirs()) { "Unable to create artifact directory" }
    }
    makePrivate(this.directory, isDirectory = true)
  }

  private fun makePrivate(file: File, isDirectory: Boolean) {
    check(file.setReadable(false, false)) { "Unable to restrict artifact read permissions" }
    check(file.setWritable(false, false)) { "Unable to restrict artifact write permissions" }
    check(file.setExecutable(false, false)) { "Unable to restrict artifact execute permissions" }
    check(file.setReadable(true, true)) { "Unable to grant owner read permission" }
    check(file.setWritable(true, true)) { "Unable to grant owner write permission" }
    if (isDirectory) check(file.setExecutable(true, true)) { "Unable to grant owner directory access" }
  }

  override suspend fun availableBytes(): Long = withContext(Dispatchers.IO) {
    mutex.withLock { directory.usableSpace.coerceAtLeast(0L) }
  }

  override suspend fun begin(
    asset: ReleaseAsset,
    expectedSize: Long,
    validatorTag: String,
  ): ArtifactSession = withContext(Dispatchers.IO) {
    mutex.withLock {
      val digest = normalizedDigest(asset.digest)
      if (expectedSize <= 0 || expectedSize != asset.sizeBytes) throw sizeMismatch()
      if (expectedSize > maxArtifactBytes) throw sizeMismatch()
      require(validatorTag.isNotBlank())

      val required = requiredStorageBytes(expectedSize, storageMargin)
      val available = directory.usableSpace.coerceAtLeast(0L)
      if (required > available) {
        throw UpdateFailure.InsufficientStorage(required, available)
      }

      val paths = pathsFor(asset, validatorTag, digest)
      check(!activeSessions.contains(paths.finalName)) { "Artifact session is already active" }
      val existing = readPartRecord(paths)
      val resumed = existing != null &&
        existing.offset in 1 until expectedSize &&
        existing.etag?.isSafeEtag() == true &&
        paths.part.isFile &&
        paths.part.length() == existing.offset

      val record = if (resumed) {
        existing
      } else {
        paths.partSidecar.deleteSafely()
        assertManaged(paths.part)
        FileOutputStream(paths.part, false).use { }
        makePrivate(paths.part, isDirectory = false)
        ArtifactRecord(
          assetId = asset.id,
          assetName = asset.name,
          fileName = paths.finalName,
          url = asset.downloadUrl,
          validatorTag = validatorTag,
          offset = 0,
          expectedSize = expectedSize,
          digest = digest,
        ).also { writeRecord(paths.partSidecar, it) }
      }
      activeSessions += paths.finalName
      FileSession(paths, record)
    }
  }

  override suspend fun pending(): StoredArtifact? = withContext(Dispatchers.IO) {
    mutex.withLock {
      directory.listFiles { file -> file.isFile && file.name.endsWith(FINAL_SIDECAR_SUFFIX) }
        ?.sortedByDescending(File::lastModified)
        ?.firstNotNullOfOrNull { sidecar ->
          val finalName = sidecar.name.removeSuffix(FINAL_SIDECAR_SUFFIX)
          val finalFile = File(directory, finalName)
          val record = runCatching { readRecord(sidecar) }.getOrNull()
          if (record == null || !record.completed || record.release == null || record.fileName != finalName) {
            deleteFiles(finalFile, sidecar, partFile(finalName), partSidecarFile(finalName))
            return@firstNotNullOfOrNull null
          }
          val stored = runCatching { verifiedStored(record, finalFile) }.getOrNull()
          if (stored == null) {
            deleteFiles(finalFile, sidecar, partFile(finalName), partSidecarFile(finalName))
            null
          } else {
            stored
          }
        }
    }
  }

  override suspend fun revalidate(artifact: StoredArtifact) = withContext(Dispatchers.IO) {
    mutex.withLock {
      val file = File(artifact.path)
      val sidecar = finalSidecarFile(file.name)
      try {
        assertManaged(file)
        val record = readRecord(sidecar)
        val stored = verifiedStored(record, file)
        if (stored.ref != artifact.ref || stored.digest != artifact.digest ||
          stored.sizeBytes != artifact.sizeBytes || stored.validatorTag != artifact.validatorTag
        ) {
          throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
        }
      } catch (failure: Throwable) {
        deleteFiles(file, sidecar, partFile(file.name), partSidecarFile(file.name))
        throw failure as? UpdateFailure
          ?: UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)
      }
    }
  }

  override suspend fun delete(artifact: StoredArtifact) = withContext(Dispatchers.IO) {
    mutex.withLock {
      val file = File(artifact.path)
      assertManaged(file)
      check(file.name.startsWith(ARTIFACT_PREFIX)) { "Artifact path is not managed by this store" }
      check(!file.name.endsWith(FINAL_SIDECAR_SUFFIX) && !file.name.endsWith(PART_SUFFIX)) {
        "Artifact path is not a final file"
      }
      deleteFiles(file, finalSidecarFile(file.name), partFile(file.name), partSidecarFile(file.name))
    }
  }

  override suspend fun cleanup(currentVersion: AppVersion) = withContext(Dispatchers.IO) {
    mutex.withLock {
      directory.listFiles { file -> file.isFile && file.name.endsWith(".tmp") }?.forEach(File::delete)
      directory.listFiles { file -> file.isFile && file.name.endsWith(FINAL_SIDECAR_SUFFIX) }
        ?.forEach { sidecar ->
          val record = runCatching { readRecord(sidecar) }.getOrNull()
          if (record == null || !record.completed || record.release == null || record.release.version <= currentVersion) {
            val finalName = sidecar.name.removeSuffix(FINAL_SIDECAR_SUFFIX)
            deleteFiles(File(directory, finalName), sidecar, partFile(finalName), partSidecarFile(finalName))
          }
        }
      Unit
    }
  }

  private suspend fun append(session: FileSession, buffer: ByteArray, offset: Int, length: Int) {
    mutex.withLock { session.appendLocked(buffer, offset, length) }
  }

  private suspend fun commit(
    session: FileSession,
    totalBytes: Long,
    digest: String,
    etag: String?,
    release: ReleaseInfo,
  ): StoredArtifact = mutex.withLock { session.commitLocked(totalBytes, digest, etag, release) }

  private suspend fun abort(session: FileSession) {
    mutex.withLock { session.abortLocked() }
  }

  private suspend fun updateEtag(session: FileSession, etag: String?) {
    mutex.withLock { session.updateEtagLocked(etag) }
  }

  private suspend fun retainPartial(session: FileSession) {
    mutex.withLock { session.retainPartialLocked() }
  }

  private suspend fun prefixDigest(session: FileSession): MessageDigest =
    mutex.withLock { session.prefixDigestLocked() }

  private fun readPartRecord(paths: ArtifactPaths): ArtifactRecord? {
    if (!paths.partSidecar.exists()) {
      paths.part.deleteSafely()
      return null
    }
    val record = runCatching { readRecord(paths.partSidecar) }.getOrNull()
    if (record == null || record.completed || !record.matches(paths)) {
      paths.part.deleteSafely()
      paths.partSidecar.deleteSafely()
      return null
    }
    if (record.offset !in 0..record.expectedSize || paths.part.length() != record.offset) {
      paths.part.deleteSafely()
      paths.partSidecar.deleteSafely()
      return null
    }
    return record
  }

  private fun readRecord(file: File): ArtifactRecord {
    assertManaged(file)
    check(file.isFile && file.length() <= maxSidecarBytes) { "Invalid artifact sidecar size" }
    val output = ByteArrayOutputStream()
    file.inputStream().use { input ->
      val buffer = ByteArray(ARTIFACT_BUFFER_SIZE)
      while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        if (output.size().toLong() + count > maxSidecarBytes) throw IOException("Artifact sidecar is too large")
        output.write(buffer, 0, count)
      }
    }
    return json.decodeFromString<ArtifactRecord>(output.toString(Charsets.UTF_8.name()))
  }

  private fun writeRecord(file: File, record: ArtifactRecord) {
    assertManaged(file)
    val encoded = json.encodeToString(record).encodeToByteArray()
    check(encoded.size <= maxSidecarBytes) { "Artifact sidecar exceeds the configured maximum" }
    val temporary = File(file.parentFile, file.name + ".tmp")
    assertManaged(temporary)
    temporary.deleteSafely()
    check(temporary.createNewFile()) { "Unable to create artifact sidecar" }
    makePrivate(temporary, isDirectory = false)
    try {
      FileOutputStream(temporary).use { output ->
        output.write(encoded)
        output.fd.sync()
      }
      check(temporary.renameTo(file)) { "Unable to atomically replace artifact sidecar" }
      makePrivate(file, isDirectory = false)
    } catch (failure: Throwable) {
      temporary.deleteSafely()
      throw failure
    }
  }

  private fun verifiedStored(record: ArtifactRecord, finalFile: File): StoredArtifact {
    val release = requireNotNull(record.release)
    val digest = normalizedDigest(record.digest)
    val asset = release.assets.firstOrNull { it.id == record.assetId } ?: throw InvalidConfiguration("Missing release asset")
    if (asset.sizeBytes != record.expectedSize || normalizedDigest(asset.digest) != digest || asset.downloadUrl != record.url) {
      throw InvalidConfiguration("Artifact sidecar does not match its release")
    }
    val paths = pathsFor(asset, record.validatorTag, digest)
    if (record.schemaVersion != 1 || paths.finalName != record.fileName || finalFile != paths.final ||
      !record.completed || record.offset != record.expectedSize || record.assetName != asset.name ||
      record.validatorTag.isBlank()
    ) {
      throw InvalidConfiguration("Invalid completed artifact record")
    }
    assertManaged(finalFile)
    check(finalFile.isFile && finalFile.length() == record.expectedSize) { throw sizeMismatch() }
    val actual = sha256File(finalFile)
    if (!ArtifactVerifier.constantTimeEquals(
        ArtifactVerifier.decodeDigest(actual)!!,
        ArtifactVerifier.decodeDigest(digest)!!,
      )
    ) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
    }
    makePrivate(finalFile, isDirectory = false)
    return StoredArtifact(
      ref = ArtifactRef(record.assetId, release.version, record.fileName),
      release = release,
      path = finalFile.path,
      sizeBytes = record.expectedSize,
      digest = digest,
      validatorTag = record.validatorTag,
      etag = record.etag?.takeIf(String::isSafeEtag),
    )
  }

  private fun pathsFor(asset: ReleaseAsset, validatorTag: String, digest: String): ArtifactPaths {
    val identity = listOf(asset.id, asset.name, asset.downloadUrl, validatorTag, asset.sizeBytes.toString(), digest)
      .joinToString("\u0000")
    val hash = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
      .joinToString("") { "%02x".format(it.toInt() and 0xff) }
      .take(32)
    val finalName = "$ARTIFACT_PREFIX${safeComponent(asset.id, "asset")}-$hash-${safeComponent(asset.name, "artifact")}"
    return ArtifactPaths(
      directory = directory,
      finalName = finalName,
      validatorTag = validatorTag,
      assetId = asset.id,
      assetName = asset.name,
      url = asset.downloadUrl,
      expectedSize = asset.sizeBytes,
      digest = digest,
      final = File(directory, finalName),
      part = partFile(finalName),
      partSidecar = partSidecarFile(finalName),
      finalSidecar = finalSidecarFile(finalName),
    )
  }

  private fun assertManaged(file: File) {
    val absolute = file.absoluteFile
    val canonical = file.canonicalFile
    check(absolute.parentFile?.canonicalFile == directory && canonical == absolute) {
      "Artifact path escapes the private store"
    }
  }

  private fun ArtifactRecord.matches(paths: ArtifactPaths): Boolean =
    schemaVersion == 1 &&
      !completed &&
      fileName == paths.finalName &&
      validatorTag == paths.validatorTag &&
      assetId == paths.assetId &&
      assetName == paths.assetName &&
      url == paths.url &&
      expectedSize == paths.expectedSize &&
      digest == paths.digest &&
      offset in 0..expectedSize

  private fun partFile(finalName: String): File = File(directory, "$finalName$PART_SUFFIX")

  private fun partSidecarFile(finalName: String): File = File(directory, "$finalName$PART_SUFFIX.json")

  private fun finalSidecarFile(finalName: String): File = File(directory, "$finalName$FINAL_SIDECAR_SUFFIX")

  private fun deleteFiles(vararg files: File) {
    files.forEach { file ->
      val absolute = file.absoluteFile
      // Delete only direct entries: unlinking a symlink never follows its target.
      if (absolute.parentFile?.canonicalFile == directory) file.delete()
    }
  }

  private fun File.deleteSafely() = deleteFiles(this)

  private inner class FileSession(
    private val paths: ArtifactPaths,
    private var record: ArtifactRecord,
  ) : ArtifactSession, ResumableArtifactSession {
    private var closed = false

    override val offset: Long get() = record.offset
    override val resumeEtag: String? get() = record.etag

    override suspend fun append(buffer: ByteArray, offset: Int, length: Int) {
      this@FileArtifactStore.append(this, buffer, offset, length)
    }

    override suspend fun commit(totalBytes: Long, digest: String, etag: String?, release: ReleaseInfo): StoredArtifact =
      this@FileArtifactStore.commit(this, totalBytes, digest, etag, release)

    override suspend fun abort() {
      this@FileArtifactStore.abort(this)
    }

    override suspend fun updateEtag(etag: String?) {
      this@FileArtifactStore.updateEtag(this, etag)
    }

    override suspend fun retainPartial() {
      this@FileArtifactStore.retainPartial(this)
    }

    override suspend fun prefixDigest(): MessageDigest = this@FileArtifactStore.prefixDigest(this)

    fun prefixDigestLocked(): MessageDigest {
      checkOpen()
      assertManaged(paths.part)
      check(paths.part.isFile && paths.part.length() == record.offset) { "Artifact partial file changed" }
      val digest = MessageDigest.getInstance("SHA-256")
      FileInputStream(paths.part).use { input ->
        val buffer = ByteArray(ARTIFACT_BUFFER_SIZE)
        var remaining = record.offset
        while (remaining > 0) {
          val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
          if (count < 0) throw sizeMismatch()
          if (count == 0) continue
          digest.update(buffer, 0, count)
          remaining -= count
        }
      }
      return digest
    }

    fun updateEtagLocked(etag: String?) {
      checkOpen()
      val updated = record.copy(etag = etag?.takeIf(String::isSafeEtag))
      writeRecord(paths.partSidecar, updated)
      record = updated
    }

    fun retainPartialLocked() {
      if (!closed) {
        closed = true
        activeSessions -= paths.finalName
      }
    }

    fun appendLocked(buffer: ByteArray, offset: Int, length: Int) {
      checkOpen()
      if (offset < 0 || length < 0 || offset > buffer.size || length > buffer.size - offset) {
        throw InvalidConfiguration("Invalid artifact buffer range")
      }
      if (length > record.expectedSize - record.offset) throw sizeMismatch()
      assertManaged(paths.part)
      check(paths.part.isFile && paths.part.length() == record.offset) { "Artifact partial file changed" }
      try {
        RandomAccessFile(paths.part, "rw").use { output ->
          output.seek(record.offset)
          output.write(buffer, offset, length)
          output.fd.sync()
        }
        val updated = record.copy(offset = record.offset + length)
        writeRecord(paths.partSidecar, updated)
        record = updated
      } catch (failure: Throwable) {
        abortLocked()
        throw failure
      }
    }

    fun commitLocked(totalBytes: Long, digest: String, etag: String?, release: ReleaseInfo): StoredArtifact {
      checkOpen()
      if (totalBytes != record.expectedSize || record.offset != totalBytes) throw sizeMismatch()
      val supplied = ArtifactVerifier.decodeDigest(digest) ?: run {
        abortLocked()
        throw invalidDigest()
      }
      val expected = ArtifactVerifier.decodeDigest(record.digest) ?: run {
        abortLocked()
        throw invalidDigest()
      }
      val asset = release.assets.firstOrNull { it.id == record.assetId } ?: throw InvalidConfiguration("Missing release asset")
      if (asset.sizeBytes != totalBytes || asset.name != record.assetName ||
        normalizedDigest(asset.digest) != record.digest || asset.downloadUrl != record.url
      ) {
        throw InvalidConfiguration("Artifact does not match its release")
      }
      assertManaged(paths.part)
      if (!paths.part.isFile || paths.part.length() != totalBytes) {
        abortLocked()
        throw sizeMismatch()
      }
      val actual = ArtifactVerifier.decodeDigest(sha256File(paths.part))!!
      if (!ArtifactVerifier.constantTimeEquals(supplied, actual)) {
        abortLocked()
        throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
      }
      if (!ArtifactVerifier.constantTimeEquals(expected, actual)) {
        abortLocked()
        throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
      }

      val finalEtag = etag?.takeIf(String::isSafeEtag) ?: record.etag?.takeIf(String::isSafeEtag)
      val completed = record.copy(etag = finalEtag, release = release, completed = true)
      if (paths.final.exists()) {
        val existing = runCatching { verifiedStored(completed, paths.final) }.getOrNull()
        if (existing != null) {
          abortLocked()
          return existing
        }
        deleteFiles(paths.final, paths.finalSidecar)
      }
      check(paths.part.renameTo(paths.final)) { "Unable to atomically move verified artifact" }
      try {
        makePrivate(paths.final, isDirectory = false)
        writeRecord(paths.finalSidecar, completed)
      } catch (failure: Throwable) {
        if (!paths.final.renameTo(paths.part)) paths.final.delete()
        paths.finalSidecar.deleteSafely()
        throw failure
      }
      paths.partSidecar.deleteSafely()
      closed = true
      activeSessions -= paths.finalName
      return StoredArtifact(
        ref = ArtifactRef(record.assetId, release.version, record.fileName),
        release = release,
        path = paths.final.path,
        sizeBytes = totalBytes,
        digest = record.digest,
        validatorTag = record.validatorTag,
        etag = finalEtag,
      )
    }

    fun abortLocked() {
      if (closed) return
      deleteFiles(paths.part, paths.partSidecar)
      closed = true
      activeSessions -= paths.finalName
    }

    private fun checkOpen() {
      check(!closed) { "Artifact session is closed" }
    }
  }

  private data class ArtifactPaths(
    val directory: File,
    val finalName: String,
    val validatorTag: String,
    val assetId: String,
    val assetName: String,
    val url: String,
    val expectedSize: Long,
    val digest: String,
    val final: File,
    val part: File,
    val partSidecar: File,
    val finalSidecar: File,
  )

  companion object {
    const val DEFAULT_STORAGE_MARGIN = 2.5
    const val DEFAULT_MAX_ARTIFACT_BYTES = 512L * 1024 * 1024
    const val DEFAULT_MAX_SIDECAR_BYTES = 1024L * 1024
    private const val ARTIFACT_PREFIX = "artifact-"
    private const val PART_SUFFIX = ".part"
    private const val FINAL_SIDECAR_SUFFIX = ".artifact.json"

    private fun safeComponent(value: String, fallback: String): String =
      value.trim()
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .trim('.', '_')
        .take(80)
        .ifEmpty { fallback }

    private fun normalizedDigest(value: String?): String {
      if (value == null) {
        throw UpdateFailure.VerificationFailed(VerificationFailureReason.MISSING_DIGEST)
      }
      val decoded = ArtifactVerifier.decodeDigest(value) ?: throw invalidDigest()
      return decoded.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sizeMismatch(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)

    private fun invalidDigest(): UpdateFailure =
      UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
  }
}

internal interface ResumableArtifactSession : ArtifactSession {
  suspend fun updateEtag(etag: String?)
  suspend fun retainPartial()
  suspend fun prefixDigest(): MessageDigest
}

@Serializable
private data class ArtifactRecord(
  val schemaVersion: Int = 1,
  val assetId: String,
  val assetName: String,
  val fileName: String,
  val url: String,
  val validatorTag: String,
  val etag: String? = null,
  val offset: Long = 0,
  val expectedSize: Long,
  val digest: String,
  val release: ReleaseInfo? = null,
  val completed: Boolean = false,
)
