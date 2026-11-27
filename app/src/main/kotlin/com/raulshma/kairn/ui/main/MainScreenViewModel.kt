package com.raulshma.kairn.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.CheckTrigger
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UpdatePhase
import com.raulshma.kairn.runtime.KairnSampleRuntime
import com.raulshma.kairn.whatsnew.WhatsNewBundle
import com.raulshma.kairn.whatsnew.WhatsNewState
import java.util.Locale
import kotlin.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainScreenViewModel(private val runtime: KairnSampleRuntime) : ViewModel() {
  private val _uiState = MutableStateFlow(
    MainScreenUiState(
      currentVersion = runtime.currentVersion,
      update = runtime.updates.state.value,
      whatsNew = WhatsNewState(),
      distributionManaged = runtime.distributionManaged,
      isInitializing = true,
    ),
  )
  val uiState: StateFlow<MainScreenUiState> = _uiState.asStateFlow()

  init {
    viewModelScope.launch {
      runtime.updates.state.collect { phase -> _uiState.update { it.copy(update = phase) } }
    }
    viewModelScope.launch {
      runtime.whatsNew.state.collect { state -> _uiState.update { it.copy(whatsNew = state) } }
    }
    viewModelScope.launch {
      runtime.initialize()
      refreshWhatsNew()
      _uiState.update { it.copy(isInitializing = false) }
      if (!runtime.distributionManaged) {
        delay(1_200)
        runtime.updates.checkForUpdates(CheckTrigger.STARTUP)
      }
    }
  }

  fun checkForUpdates() {
    viewModelScope.launch { runtime.updates.checkForUpdates(CheckTrigger.MANUAL) }
  }

  fun download(release: ReleaseInfo) {
    viewModelScope.launch { runtime.updates.download(release) }
  }

  fun install() {
    viewModelScope.launch { runtime.updates.install() }
  }

  fun requestInstallPermission() {
    viewModelScope.launch { runtime.updates.requestInstallPermission() }
  }

  fun retry() {
    viewModelScope.launch { runtime.updates.retry() }
  }

  fun cancel() {
    runtime.updates.cancel()
  }

  fun snooze(release: ReleaseInfo, duration: Duration) {
    viewModelScope.launch { runtime.updates.snooze(release, duration) }
  }

  fun skip(release: ReleaseInfo) {
    viewModelScope.launch { runtime.updates.skip(release) }
  }

  fun refreshWhatsNew() {
    viewModelScope.launch { runtime.refreshWhatsNew(Locale.getDefault().toLanguageTag()) }
  }

  fun markWhatsNewSeen(bundle: WhatsNewBundle) {
    viewModelScope.launch { runtime.whatsNew.markSeen(bundle) }
  }

  fun dismissWhatsNew(bundle: WhatsNewBundle) {
    viewModelScope.launch { runtime.whatsNew.dismiss(bundle) }
  }

  fun resolveWhatsNewAction(actionId: String) {
    val action = runtime.whatsNew.resolveAction(actionId) ?: return
    viewModelScope.launch { action.callback() }
  }

  fun onResume() {
    viewModelScope.launch { runtime.resumeInstallation() }
  }
}

data class MainScreenUiState(
  val currentVersion: AppVersion,
  val update: UpdatePhase,
  val whatsNew: WhatsNewState,
  val distributionManaged: Boolean,
  val isInitializing: Boolean,
)
