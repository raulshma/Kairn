package com.raulshma.kairn.ui.update

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.raulshma.kairn.core.UpdatePhase

@Composable
fun UpdateSettingsRow(
  phase: UpdatePhase,
  onOpenUpdate: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  val status = updateStatus(phase)
  val failed = phase is UpdatePhase.Failed
  val statusColor = if (failed) {
    MaterialTheme.colorScheme.error
  } else {
    MaterialTheme.colorScheme.onSurfaceVariant
  }
  Surface(
    onClick = onOpenUpdate,
    enabled = enabled,
    modifier = modifier
      .fillMaxWidth()
      .semantics(mergeDescendants = true) { role = Role.Button },
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation = 1.dp,
  ) {
    ListItem(
      headlineContent = { Text("Software update") },
      supportingContent = { Text(status, color = statusColor) },
      trailingContent = {
        when (phase) {
          is UpdatePhase.Downloading -> CircularProgressIndicator(
            progress = { phase.progress.fraction },
            modifier = Modifier.size(24.dp).semantics { contentDescription = status },
            strokeWidth = 2.dp,
          )
          is UpdatePhase.Checking,
          is UpdatePhase.Verifying,
          is UpdatePhase.Installing,
          -> CircularProgressIndicator(
            modifier = Modifier.size(24.dp).semantics { contentDescription = status },
            strokeWidth = 2.dp,
          )
          else -> Unit
        }
      },
    )
  }
}
