package com.raulshma.kairn.ui.update

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun AdaptiveUpdateContainer(
  visible: Boolean,
  dismissible: Boolean,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
) {
  if (!visible) return
  val density = LocalDensity.current
  val windowSize = LocalWindowInfo.current.containerSize
  val windowWidth = with(density) { windowSize.width.toDp() }
  val windowHeight = with(density) { windowSize.height.toDp() }
  val maxContentHeight = if (windowHeight > 0.dp) windowHeight * 0.9f else 640.dp
  val guardedDismiss = { if (dismissible) onDismiss() }

  Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    when (selectUpdateUiMode(windowWidth)) {
      UpdateUiMode.DIALOG -> Dialog(
        onDismissRequest = guardedDismiss,
        properties = DialogProperties(
          usePlatformDefaultWidth = false,
          dismissOnBackPress = dismissible,
          dismissOnClickOutside = dismissible,
        ),
      ) {
        Surface(
          modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
          shape = MaterialTheme.shapes.extraLarge,
          tonalElevation = 6.dp,
        ) {
          Column(
            modifier = modifier
              .fillMaxWidth()
              .heightIn(max = maxContentHeight)
              .verticalScroll(rememberScrollState())
              .padding(24.dp),
            content = content,
          )
        }
      }

      UpdateUiMode.BOTTOM_SHEET -> {
        val sheetState = rememberModalBottomSheetState(
          skipPartiallyExpanded = true,
          confirmValueChange = { value -> value != SheetValue.Hidden || dismissible },
        )
        ModalBottomSheet(
          onDismissRequest = guardedDismiss,
          sheetState = sheetState,
          properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = dismissible,
            shouldDismissOnClickOutside = dismissible,
          ),
          dragHandle = if (dismissible) {
            { BottomSheetDefaults.DragHandle() }
          } else {
            null
          },
        ) {
          Column(
            modifier = modifier
              .fillMaxWidth()
              .navigationBarsPadding()
              .imePadding()
              .heightIn(max = maxContentHeight)
              .verticalScroll(rememberScrollState())
              .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            content = content,
          )
        }
      }
    }
  }
}
