package com.raulshma.kairn.whatsnew

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Framework-independent persistence for the seen marker, per-version history, and pending cache.
 * Implementations must apply [transaction] atomically so a seen marker cannot be committed without
 * its corresponding history/cache update.
 */
interface WhatsNewStorage {
  val snapshots: Flow<WhatsNewSnapshot>

  suspend fun read(): WhatsNewSnapshot

  suspend fun <T> transaction(block: (WhatsNewSnapshot) -> Pair<WhatsNewSnapshot, T>): T
}

/** Useful in memory, in tests, and for hosts that persist the emitted snapshot themselves. */
class InMemoryWhatsNewStorage(initial: WhatsNewSnapshot = WhatsNewSnapshot()) : WhatsNewStorage {
  private val mutex = Mutex()
  private val state = MutableStateFlow(initial)

  override val snapshots: StateFlow<WhatsNewSnapshot> = state.asStateFlow()

  override suspend fun read(): WhatsNewSnapshot = mutex.withLock { state.value }

  override suspend fun <T> transaction(block: (WhatsNewSnapshot) -> Pair<WhatsNewSnapshot, T>): T =
    mutex.withLock {
      val (updated, result) = block(state.value)
      state.value = updated
      result
    }
}
