package com.raulshma.kairn.http.okhttp

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ArtifactRef
import com.raulshma.kairn.core.ArtifactSession
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.VerificationFailureReason
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileArtifactStoreTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun resumesPartialAcrossStoreInstances() = runBlocking {
    val directory = tempDirectory()
    val bytes = ByteArray(100) { (it % 19).toByte() }
    val asset = asset(bytes)
    val firstStore = FileArtifactStore(directory)
    val first = firstStore.begin(asset, bytes.size.toLong(), "tag")
    first.append(bytes, 0, 40)
    val resumable = first as ResumableArtifactSession
    resumable.updateEtag("\"v1\"")
    resumable.retainPartial()
    assertNull(firstStore.pending())

    val secondStore = FileArtifactStore(directory)
    val resumed = secondStore.begin(asset, bytes.size.toLong(), "tag")
    assertEquals(40, resumed.offset)
    assertEquals("\"v1\"", resumed.resumeEtag)
    resumed.append(bytes, 40, bytes.size - 40)
    val stored = resumed.commit(bytes.size.toLong(), sha256Hex(bytes), "\"v1\"", testRelease(asset))

    assertContentEquals(bytes, File(stored.path).readBytes())
    assertEquals(stored, secondStore.pending())
    assertTrue(directory.listFiles { file -> file.name.endsWith(".part") }.orEmpty().isEmpty())
  }

  @Test
  fun fullPartialRestartsInsteadOfSendingAnUnusableRange() = runBlocking {
    val directory = tempDirectory()
    val bytes = ByteArray(32) { 4 }
    val asset = asset(bytes)
    val firstStore = FileArtifactStore(directory)
    val first = firstStore.begin(asset, bytes.size.toLong(), "tag") as ResumableArtifactSession
    first.append(bytes, 0, bytes.size)
    first.updateEtag("\"v1\"")
    first.retainPartial()

    val restarted = FileArtifactStore(directory).begin(asset, bytes.size.toLong(), "tag")

    assertEquals(0L, restarted.offset)
    assertNull(restarted.resumeEtag)
    restarted.abort()
  }

  @Test
  fun abortRemovesPartialAndSidecar() = runBlocking {
    val directory = tempDirectory()
    val bytes = ByteArray(32)
    val store = FileArtifactStore(directory)
    val session = store.begin(asset(bytes), bytes.size.toLong(), "tag")
    session.append(bytes, 0, 10)

    session.abort()

    assertTrue(directory.listFiles().orEmpty().isEmpty())
    assertNull(store.pending())
  }

  @Test
  fun invalidCommitDigestFailsClosedAndCleansPartial() = runBlocking {
    val directory = tempDirectory()
    val bytes = ByteArray(32)
    val asset = asset(bytes)
    val store = FileArtifactStore(directory)
    val session = store.begin(asset, bytes.size.toLong(), "tag")
    session.append(bytes, 0, bytes.size)

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      session.commit(bytes.size.toLong(), "bad", null, testRelease(asset))
    }

    assertEquals(VerificationFailureReason.INVALID_DIGEST, failure.reason)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun mismatchedCommitDigestCleansPartial() = runBlocking {
    val directory = tempDirectory()
    val bytes = ByteArray(32)
    val asset = asset(bytes)
    val store = FileArtifactStore(directory)
    val session = store.begin(asset, bytes.size.toLong(), "tag")
    session.append(bytes, 0, bytes.size)

    val failure = assertFailsWith<UpdateFailure.VerificationFailed> {
      session.commit(bytes.size.toLong(), "0".repeat(64), null, testRelease(asset))
    }

    assertEquals(VerificationFailureReason.DIGEST_MISMATCH, failure.reason)
    assertTrue(directory.listFiles().orEmpty().isEmpty())
  }

  @Test
  fun cleanupDeletesCurrentAndOlderArtifactsButRetainsNewer() = runBlocking {
    val directory = tempDirectory()
    val store = FileArtifactStore(directory)
    val oldBytes = ByteArray(16) { 1 }
    val newBytes = ByteArray(16) { 2 }
    val old = commit(store, oldBytes, "1.0.0")
    val newer = commit(store, newBytes, "2.0.0")

    store.cleanup(AppVersion.parse("1.0.0"))

    assertFalse(File(old.path).exists())
    assertTrue(File(newer.path).exists())
    assertEquals(newer.path, assertNotNull(store.pending()).path)
  }

  @Test
  fun pendingDiscardsTamperedCompletedArtifact() = runBlocking {
    val directory = tempDirectory()
    val store = FileArtifactStore(directory)
    val stored = commit(store, ByteArray(32) { 5 }, "1.0.0")
    val file = File(stored.path)
    file.writeBytes(ByteArray(file.length().toInt()) { 6 })

    assertNull(store.pending())

    assertFalse(file.exists())
    assertFalse(File(stored.path + ".artifact.json").exists())
  }

  @Test
  fun deleteRejectsPathsOutsideStore() = runBlocking {
    val directory = tempDirectory()
    val store = FileArtifactStore(directory)
    val outside = File(directory.parentFile, "outside.apk").apply { writeBytes(ByteArray(4)) }
    val artifact = StoredArtifact(
      ref = ArtifactRef("id", AppVersion.parse("1.0.0"), "outside.apk"),
      release = testRelease(asset(ByteArray(4))),
      path = outside.path,
      sizeBytes = 4,
      digest = sha256Hex(ByteArray(4)),
      validatorTag = "tag",
    )

    assertFailsWith<IllegalStateException> { store.delete(artifact) }
    assertTrue(outside.exists())
    outside.delete()
    Unit
  }

  @Test
  fun commitMovesVerifiedFileAndDeleteRemovesMetadata() = runBlocking {
    val directory = tempDirectory()
    val store = FileArtifactStore(directory)
    val stored = commit(store, ByteArray(64) { 3 }, "1.0.0")
    val sidecar = File(stored.path + ".artifact.json")
    assertTrue(sidecar.exists())
    assertFalse(File(stored.path + ".part").exists())

    store.delete(stored)

    assertFalse(File(stored.path).exists())
    assertFalse(sidecar.exists())
    assertNull(store.pending())
  }

  private suspend fun commit(store: FileArtifactStore, bytes: ByteArray, version: String): StoredArtifact {
    val asset = asset(bytes, id = "asset-$version")
    val release = testRelease(asset, version)
    val session: ArtifactSession = store.begin(asset, bytes.size.toLong(), "tag")
    session.append(bytes, 0, bytes.size)
    return session.commit(bytes.size.toLong(), sha256Hex(bytes), null, release)
  }

  private fun asset(bytes: ByteArray, id: String = "asset"): ReleaseAsset = ReleaseAsset(
    id = id,
    name = "update.apk",
    downloadUrl = "https://localhost/$id",
    sizeBytes = bytes.size.toLong(),
    digest = sha256Hex(bytes),
  )

  private fun tempDirectory(): File = temporaryFolder.newFolder()
}
