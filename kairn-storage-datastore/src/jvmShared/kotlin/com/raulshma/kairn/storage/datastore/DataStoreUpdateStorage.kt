package com.raulshma.kairn.storage.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.raulshma.kairn.core.StorageSnapshot
import com.raulshma.kairn.core.UpdateStorage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An [UpdateStorage] that persists each string-map entry as a string preference.
 * Non-string preferences are ignored when reading and replaced when writing.
 *
 * [write] replaces the complete snapshot. Use [transaction] for atomic read-modify-write
 * operations, including when several coroutines update the same storage instance.
 */
class DataStoreUpdateStorage(
  private val dataStore: DataStore<Preferences>,
) : UpdateStorage {
  private val mutex = Mutex()

  override suspend fun read(): StorageSnapshot = mutex.withLock {
    dataStore.data.first().toSnapshot()
  }

  override suspend fun write(snapshot: StorageSnapshot) {
    val values = snapshot.values.toMap()
    mutex.withLock {
      dataStore.updateData { values.toPreferences() }
    }
  }

  override suspend fun <T> transaction(block: (StorageSnapshot) -> Pair<StorageSnapshot, T>): T =
    mutex.withLock {
      var result: Result<T>? = null
      dataStore.updateData { preferences ->
        val (updated, transactionResult) = block(preferences.toSnapshot())
        result = Result.success(transactionResult)
        updated.values.toMap().toPreferences()
      }
      checkNotNull(result).getOrThrow()
    }

  private fun Preferences.toSnapshot(): StorageSnapshot = StorageSnapshot(
    asMap().mapNotNull { (key, value) ->
      (value as? String)?.let { key.name to it }
    }.toMap(),
  )

  private fun Map<String, String>.toPreferences(): Preferences =
    emptyPreferences().toMutablePreferences().apply {
      forEach { (name, value) -> this[stringPreferencesKey(name)] = value }
    }

  companion object {
    private const val FILE_NAME = "kairn-update-storage.preferences_pb"

    /**
     * Creates storage in [directory] with a long-lived IO scope.
     *
     * The caller must select an app-private directory. This file is managed exclusively by
     * Kairn; do not open another DataStore for it at the same time.
     */
    fun create(directory: File): DataStoreUpdateStorage =
      create(directory, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /**
     * Creates storage in an app-private [directory], using [scope] for DataStore's lifetime.
     * The directory is created when it does not exist.
     */
    fun create(directory: File, scope: CoroutineScope): DataStoreUpdateStorage {
      val appDirectory = directory.absoluteFile
      require(appDirectory.isDirectory || appDirectory.mkdirs()) {
        "Unable to create update storage directory: $appDirectory"
      }
      val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
        appDirectory.resolve(FILE_NAME)
      }
      return DataStoreUpdateStorage(dataStore)
    }
  }
}
