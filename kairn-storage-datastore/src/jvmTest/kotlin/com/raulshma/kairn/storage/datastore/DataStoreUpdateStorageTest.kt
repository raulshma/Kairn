package com.raulshma.kairn.storage.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.raulshma.kairn.core.StorageSnapshot
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout

class DataStoreUpdateStorageTest {
  private lateinit var temporaryDirectory: File

  @BeforeTest
  fun setUp() {
    temporaryDirectory = Files.createTempDirectory("kairn-update-storage-").toFile()
  }

  @AfterTest
  fun tearDown() {
    temporaryDirectory.deleteRecursively()
  }

  @Test
  fun persistsSnapshotsAcrossRecreatedStorageInstances() {
    val directory = File(temporaryDirectory, "app-private/files")
    val expected = StorageSnapshot(
      mapOf(
        "last_successful_check" to "2026-11-28T12:00:00Z",
        "github_cache" to "{\"tag_name\":\"v2.0.0\"}",
      ),
    )

    runTest {
      val storage = createStorage(directory)
      storage.write(expected)
      assertEquals(expected, storage.read())
    }

    runTest {
      val reopened = createStorage(directory)
      assertEquals(expected, reopened.read())
    }
  }

  @Test
  fun preferencesConstructorReadsOnlyStringValues() = runTest {
    val dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope) {
      File(temporaryDirectory, "caller.preferences_pb")
    }
    dataStore.updateData { preferences ->
      preferences.toMutablePreferences().apply {
        this[stringPreferencesKey("text")] = "value"
        this[intPreferencesKey("not_part_of_snapshot")] = 42
      }
    }

    val storage = DataStoreUpdateStorage(dataStore)

    assertEquals(StorageSnapshot(mapOf("text" to "value")), storage.read())
  }

  @Test
  fun transactionsCommitAndReturnTheirResult() = runTest {
    val storage = createStorage()

    val result = storage.transaction { snapshot ->
      snapshot
        .with("installation_id", "installation-1")
        .with("snoozed_version", "2.0.0") to "committed"
    }

    assertEquals("committed", result)
    assertEquals(
      StorageSnapshot(
        mapOf(
          "installation_id" to "installation-1",
          "snoozed_version" to "2.0.0",
        ),
      ),
      storage.read(),
    )
  }

  @Test
  fun failedTransactionsDoNotChangeTheSnapshot() = runTest {
    val storage = createStorage()
    val initial = StorageSnapshot(mapOf("key" to "original"))
    storage.write(initial)

    assertFailsWith<IllegalStateException> {
      storage.transaction { snapshot ->
        snapshot.with("key", "uncommitted")
        throw IllegalStateException("abort transaction")
      }
    }

    assertEquals(initial, storage.read())
  }

  @Test
  fun nullRemovesEntriesAndWriteReplacesTheSnapshot() = runTest {
    val storage = createStorage()
    storage.write(StorageSnapshot(mapOf("keep" to "yes", "remove" to "old")))

    val result = storage.transaction { snapshot ->
      snapshot.with("remove", null).with("empty", "") to "removed"
    }

    assertEquals("removed", result)
    assertEquals(StorageSnapshot(mapOf("keep" to "yes", "empty" to "")), storage.read())

    storage.write(StorageSnapshot(mapOf("keep" to "replacement")))
    assertEquals(StorageSnapshot(mapOf("keep" to "replacement")), storage.read())
  }

  @Test
  fun concurrentTransactionsDoNotLoseUpdates() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val storage = DataStoreUpdateStorage.create(temporaryDirectory, scope)
      val updateCount = 200

      withTimeout(30_000) {
        coroutineScope {
          List(updateCount) {
            launch(Dispatchers.Default) {
              storage.transaction { snapshot ->
                val count = snapshot["counter"]?.toIntOrNull() ?: 0
                snapshot.with("counter", (count + 1).toString()) to Unit
              }
            }
          }.joinAll()
        }
      }

      assertEquals(StorageSnapshot(mapOf("counter" to updateCount.toString())), storage.read())
    } finally {
      scope.cancel()
      scope.coroutineContext.job.join()
    }
  }

  private fun TestScope.createStorage(directory: File = temporaryDirectory): DataStoreUpdateStorage =
    DataStoreUpdateStorage.create(directory, backgroundScope)
}
