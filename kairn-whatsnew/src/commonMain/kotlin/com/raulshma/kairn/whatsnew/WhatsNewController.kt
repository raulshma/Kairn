package com.raulshma.kairn.whatsnew

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Headless coordinator for cumulative release notes. Refresh never acknowledges presentable
 * content: the host must call [markSeen] after successful presentation, or [dismiss] after a
 * successful dismissal. Silent policy decisions (first install, downgrade, insignificant bumps)
 * synchronize their markers as part of a successful refresh.
 */
class WhatsNewController(
  private val storage: WhatsNewStorage,
  private val config: WhatsNewConfig = WhatsNewConfig(),
) {
  private val mutex = Mutex()
  private val _state = MutableStateFlow(WhatsNewState())
  private val _history = MutableStateFlow<List<WhatsNewVersion>>(emptyList())

  val state: StateFlow<WhatsNewState> = _state.asStateFlow()
  val historyFlow: StateFlow<List<WhatsNewVersion>> = _history.asStateFlow()
  val pending: WhatsNewBundle? get() = _state.value.pending
  val lastSeenVersion: AppVersion? get() = _state.value.lastSeenVersion

  /** Restores a pending bundle cached by an earlier successful refresh. */
  suspend fun initialize(): WhatsNewState = mutex.withLock {
    try {
      val snapshot = storage.read()
      publishSnapshot(snapshot, snapshot.cachedBundle?.transition)
      _state.value = _state.value.copy(isRefreshing = false, failure = null)
      _state.value
    } catch (failure: CancellationException) {
      throw failure
    } catch (failure: Throwable) {
      recordFailure(failure)
      _state.value
    }
  }

  /**
   * Builds and persists the result for [currentVersion]. Failures are exposed through
   * [WhatsNewState.failure] and leave the seen marker, history, and existing pending cache intact.
   */
  suspend fun refresh(
    currentVersion: AppVersion,
    releases: List<ReleaseInfo>,
    locale: String,
  ): WhatsNewState = mutex.withLock {
    _state.value = _state.value.copy(isRefreshing = true, failure = null)
    try {
      val snapshot = storage.read()
      val transition = transitionBetween(snapshot.lastSeenVersion, currentVersion)
      val bundle = if (transition == WhatsNewTransition.UPGRADE ||
        transition == WhatsNewTransition.FIRST_INSTALL
      ) {
        WhatsNewReleaseBuilder.build(
          currentVersion = currentVersion,
          previousVersion = snapshot.lastSeenVersion.takeIf { transition == WhatsNewTransition.UPGRADE },
          transition = transition,
          releases = releases,
          locale = locale,
          config = config,
        )
      } else {
        null
      }

      val updated = storage.transaction { latest ->
        val next = when (transition) {
          WhatsNewTransition.FIRST_INSTALL -> {
            val currentBundle = requireNotNull(bundle)
            val presentable = !config.silentFirstInstall && currentBundle.highlights.isNotEmpty()
            WhatsNewSnapshot(
              lastSeenVersion = if (presentable) latest.lastSeenVersion else currentVersion,
              history = if (presentable) {
                WhatsNewReleaseBuilder.mergeHistory(latest.history, currentBundle.versions)
              } else {
                latest.history
              },
              cachedBundle = currentBundle.takeIf { presentable },
            )
          }

          WhatsNewTransition.DOWNGRADE -> latest.copy(
            lastSeenVersion = currentVersion,
            cachedBundle = null,
          )

          WhatsNewTransition.SAME_INSTALL -> latest

          WhatsNewTransition.UPGRADE -> {
            val currentBundle = requireNotNull(bundle)
            val presentable = currentBundle.highlights.isNotEmpty() &&
              (latest.lastSeenVersion == null || latest.lastSeenVersion < currentVersion)
            latest.copy(
              lastSeenVersion = latest.lastSeenVersion.takeIf { presentable } ?: currentVersion,
              history = WhatsNewReleaseBuilder.mergeHistory(latest.history, currentBundle.versions),
              cachedBundle = currentBundle.takeIf { presentable },
            )
          }
        }
        next to next
      }
      publishSnapshot(updated, transition)
      _state.value = _state.value.copy(isRefreshing = false, failure = null)
      _state.value
    } catch (failure: CancellationException) {
      _state.value = _state.value.copy(isRefreshing = false)
      throw failure
    } catch (failure: Throwable) {
      recordFailure(failure)
      _state.value
    }
  }

  /** Acknowledges pending content only after the host has successfully presented it. */
  suspend fun markSeen() {
    acknowledgePending()
  }

  /**
   * Acknowledges exactly the bundle that was presented. Pass this overload when a refresh may
   * have replaced pending content while it was on screen, so newer content remains pending.
   */
  suspend fun markSeen(presented: WhatsNewBundle) {
    acknowledgePending(presented)
  }

  /** A successful dismissal is also an acknowledgment; no separate snooze policy is implied. */
  suspend fun dismiss() {
    acknowledgePending()
  }

  /** Dismisses exactly the presented bundle without acknowledging a newer pending refresh. */
  suspend fun dismiss(presented: WhatsNewBundle) {
    acknowledgePending(presented)
  }

  /** Resolves an opaque highlight action against callbacks registered by the host only. */
  fun resolveAction(actionId: String?): WhatsNewAction? {
    val id = actionId?.takeIf { it.isNotBlank() } ?: return null
    val callback = config.actions[id] ?: return null
    return WhatsNewAction(id, callback)
  }

  private suspend fun acknowledgePending(presented: WhatsNewBundle? = null) = mutex.withLock {
    val bundle = presented ?: _state.value.pending ?: return@withLock
    try {
      val updated = storage.transaction { snapshot ->
        val next = snapshot.copy(
          lastSeenVersion = snapshot.lastSeenVersion?.let { marker ->
            if (marker < bundle.toVersion) bundle.toVersion else marker
          } ?: bundle.toVersion,
          cachedBundle = snapshot.cachedBundle?.takeUnless { it.toVersion == bundle.toVersion },
        )
        next to next
      }
      publishSnapshot(updated, bundle.transition)
      _state.value = _state.value.copy(failure = null)
    } catch (failure: CancellationException) {
      throw failure
    } catch (failure: Throwable) {
      recordFailure(failure)
    }
  }

  private fun publishSnapshot(snapshot: WhatsNewSnapshot, transition: WhatsNewTransition?) {
    _history.value = snapshot.history
    _state.value = WhatsNewState(
      pending = snapshot.cachedBundle,
      history = snapshot.history,
      lastSeenVersion = snapshot.lastSeenVersion,
      transition = transition,
    )
  }

  private fun recordFailure(failure: Throwable) {
    _state.value = _state.value.copy(isRefreshing = false, failure = failure)
  }

  private fun transitionBetween(
    lastSeenVersion: AppVersion?,
    currentVersion: AppVersion,
  ): WhatsNewTransition = when {
    lastSeenVersion == null -> WhatsNewTransition.FIRST_INSTALL
    currentVersion < lastSeenVersion -> WhatsNewTransition.DOWNGRADE
    currentVersion > lastSeenVersion -> WhatsNewTransition.UPGRADE
    else -> WhatsNewTransition.SAME_INSTALL
  }
}
