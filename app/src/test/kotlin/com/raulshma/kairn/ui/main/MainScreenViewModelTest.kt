package com.raulshma.kairn.ui.main

import androidx.lifecycle.viewModelScope
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.UpdatePhase
import com.raulshma.kairn.noop.NoopUpdateEngine
import com.raulshma.kairn.runtime.KairnSampleRuntime
import com.raulshma.kairn.testing.FakeStorage
import com.raulshma.kairn.whatsnew.InMemoryWhatsNewStorage
import com.raulshma.kairn.whatsnew.WhatsNewConfig
import com.raulshma.kairn.whatsnew.WhatsNewController
import com.raulshma.kairn.whatsnew.WhatsNewState
import com.raulshma.kairn.whatsnew.WhatsNewTransition
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class MainScreenViewModelTest {
  @Before
  fun setUp() {
    Dispatchers.setMain(StandardTestDispatcher())
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun initialStateUsesRuntimeVersionAndDisabledUpdatePhase() = runTest {
    val runtime = FakeRuntime()
    val viewModel = MainScreenViewModel(runtime)

    val state = viewModel.uiState.value
    assertEquals("1.0.0", state.currentVersion.normalized)
    assertTrue(state.update is UpdatePhase.Disabled)
    assertTrue(state.distributionManaged)
    assertTrue(state.isInitializing)
    viewModel.viewModelScope.cancel()
  }

  @Test
  fun initializationRefreshesSilentFirstInstallWhatsNew() = runTest {
    val runtime = FakeRuntime()
    val viewModel = MainScreenViewModel(runtime)

    runCurrent()

    val state = viewModel.uiState.value
    assertTrue(runtime.initialized)
    assertFalse(state.isInitializing)
    assertEquals(WhatsNewTransition.FIRST_INSTALL, state.whatsNew.transition)
    assertNull(state.whatsNew.pending)
    assertTrue(state.whatsNew.history.isEmpty())
    viewModel.viewModelScope.cancel()
  }
}

private class FakeRuntime : KairnSampleRuntime {
  override val currentVersion = AppVersion.parse("1.0.0", 1)
  override val updates = NoopUpdateEngine.create(currentVersion, FakeStorage())
  override val whatsNew = WhatsNewController(InMemoryWhatsNewStorage(), WhatsNewConfig())
  override val distributionManaged = true
  var initialized = false

  override suspend fun initialize() {
    initialized = true
  }

  override suspend fun refreshWhatsNew(locale: String): WhatsNewState =
    whatsNew.refresh(currentVersion, emptyList(), locale)

  override suspend fun resumeInstallation() = Unit
}
