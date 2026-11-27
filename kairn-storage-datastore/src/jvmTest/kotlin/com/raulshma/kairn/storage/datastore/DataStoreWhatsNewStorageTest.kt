package com.raulshma.kairn.storage.datastore

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.whatsnew.Highlight
import com.raulshma.kairn.whatsnew.HighlightCategory
import com.raulshma.kairn.whatsnew.MinimumSignificance
import com.raulshma.kairn.whatsnew.WhatsNewBundle
import com.raulshma.kairn.whatsnew.WhatsNewSnapshot
import com.raulshma.kairn.whatsnew.WhatsNewTransition
import com.raulshma.kairn.whatsnew.WhatsNewVersion
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

class DataStoreWhatsNewStorageTest {
  private lateinit var temporaryDirectory: File

  @BeforeTest
  fun setUp() {
    temporaryDirectory = Files.createTempDirectory("kairn-whatsnew-storage-").toFile()
  }

  @AfterTest
  fun tearDown() {
    temporaryDirectory.deleteRecursively()
  }

  @Test
  fun persistsSnapshotAndEmitsItAcrossRecreatedInstances() {
    val expected = snapshot()
    runTest {
      val storage = createStorage()
      val result = storage.transaction { it to "saved" }
      assertEquals("saved", result)
      storage.transaction {
        it.copy(
          lastSeenVersion = expected.lastSeenVersion,
          history = expected.history,
          cachedBundle = expected.cachedBundle,
        ) to Unit
      }
      assertEquals(expected, storage.snapshots.first())
    }
    runTest {
      assertEquals(expected, createStorage().read())
    }
  }

  @Test
  fun failedTransactionPreservesSnapshot() = runTest {
    val storage = createStorage()
    val expected = snapshot()
    storage.transaction { expected to Unit }

    assertFailsWith<IllegalStateException> {
      storage.transaction {
        it.copy(lastSeenVersion = AppVersion.parse("9.0.0"))
        throw IllegalStateException("abort")
      }
    }

    assertEquals(expected, storage.read())
    assertEquals(expected, storage.snapshots.first())
  }

  @Test
  fun updateAndWhatsNewStorageCanShareDirectory() = runTest {
    DataStoreUpdateStorage.create(temporaryDirectory, backgroundScope)
    val storage = createStorage()

    assertEquals(WhatsNewSnapshot(), storage.read())
  }

  private fun TestScope.createStorage(): DataStoreWhatsNewStorage =
    DataStoreWhatsNewStorage.create(temporaryDirectory, backgroundScope)

  private fun snapshot(): WhatsNewSnapshot {
    val previous = AppVersion.parse("1.0.0")
    val current = AppVersion.parse("1.1.0")
    val version = WhatsNewVersion(
      version = current,
      significance = MinimumSignificance.MINOR,
      highlights = listOf(Highlight(HighlightCategory.FEATURE, "Adaptive UI")),
    )
    return WhatsNewSnapshot(
      lastSeenVersion = previous,
      history = listOf(version),
      cachedBundle = WhatsNewBundle(previous, current, WhatsNewTransition.UPGRADE, listOf(version)),
    )
  }
}
