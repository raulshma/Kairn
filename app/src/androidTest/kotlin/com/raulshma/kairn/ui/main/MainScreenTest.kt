package com.raulshma.kairn.ui.main

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.raulshma.kairn.ui.theme.KairnTheme
import org.junit.Rule
import org.junit.Test

class MainScreenTest {
  @get:Rule val composeTestRule = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun showsUpdateAndReleaseHistorySurfaces() {
    composeTestRule.setContent {
      KairnTheme { MainScreen() }
    }

    composeTestRule.waitUntil(timeoutMillis = 5_000) {
      composeTestRule.onAllNodes(androidx.compose.ui.test.hasText("Strict, verified self-updates"))
        .fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText("Strict, verified self-updates").assertExists()
    composeTestRule.onNodeWithText("Software update").assertExists()
    composeTestRule.onNodeWithText("Release history").assertExists()
  }
}
