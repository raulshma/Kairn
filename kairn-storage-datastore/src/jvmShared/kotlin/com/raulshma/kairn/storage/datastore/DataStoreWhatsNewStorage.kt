package com.raulshma.kairn.storage.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.raulshma.kairn.whatsnew.WhatsNewSnapshot
import com.raulshma.kairn.whatsnew.WhatsNewStorage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

class DataStoreWhatsNewStorage(
  private val dataStore: DataStore<Preferences>,
) : WhatsNewStorage {
  private val mutex = Mutex()

  override val snapshots: Flow<WhatsNewSnapshot> = dataStore.data.map { preferences ->
    decode(preferences[SNAPSHOT_KEY])
  }

  override suspend fun read(): WhatsNewSnapshot = mutex.withLock {
    decode(dataStore.data.first()[SNAPSHOT_KEY])
  }

  override suspend fun <T> transaction(block: (WhatsNewSnapshot) -> Pair<WhatsNewSnapshot, T>): T =
    mutex.withLock {
      var result: Result<T>? = null
      dataStore.updateData { preferences ->
        val (updated, transactionResult) = block(decode(preferences[SNAPSHOT_KEY]))
        result = Result.success(transactionResult)
        preferences.toMutablePreferences().apply {
          this[SNAPSHOT_KEY] = Json.encodeToString(updated)
        }
      }
      checkNotNull(result).getOrThrow()
    }

  private fun decode(value: String?): WhatsNewSnapshot =
    if (value == null) WhatsNewSnapshot() else Json.decodeFromString(value)

  companion object {
    private val SNAPSHOT_KEY = stringPreferencesKey("whatsnew_snapshot")
    private const val FILE_NAME = "kairn-whatsnew-storage.preferences_pb"

    fun create(directory: File): DataStoreWhatsNewStorage =
      create(directory, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    fun create(directory: File, scope: CoroutineScope): DataStoreWhatsNewStorage {
      val appDirectory = directory.absoluteFile
      require(appDirectory.isDirectory || appDirectory.mkdirs()) {
        "Unable to create What's New storage directory: $appDirectory"
      }
      val dataStore = PreferenceDataStoreFactory.create(scope = scope) {
        appDirectory.resolve(FILE_NAME)
      }
      return DataStoreWhatsNewStorage(dataStore)
    }
  }
}
