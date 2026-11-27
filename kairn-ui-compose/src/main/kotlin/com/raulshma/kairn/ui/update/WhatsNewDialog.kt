package com.raulshma.kairn.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.raulshma.kairn.whatsnew.Highlight
import com.raulshma.kairn.whatsnew.HighlightCategory
import com.raulshma.kairn.whatsnew.WhatsNewBundle
import com.raulshma.kairn.whatsnew.WhatsNewVersion

@Composable
fun WhatsNewDialog(
  bundle: WhatsNewBundle?,
  visible: Boolean,
  modifier: Modifier = Modifier,
  history: List<WhatsNewVersion> = emptyList(),
  onMarkSeen: (WhatsNewBundle) -> Unit = {},
  onDismiss: (WhatsNewBundle) -> Unit = {},
  onAction: (String) -> Unit = {},
) {
  val presented = remember(visible, bundle) { bundle }
  val currentOnMarkSeen by rememberUpdatedState(onMarkSeen)
  var presentedSuccessfully by remember(presented, visible) { mutableStateOf(false) }
  var acknowledged by remember(presented, visible) { mutableStateOf(false) }

  LaunchedEffect(visible, presented) {
    if (visible && presented != null) {
      withFrameNanos { }
      presentedSuccessfully = true
      if (!acknowledged) {
        acknowledged = true
        currentOnMarkSeen(presented)
      }
    }
  }

  if (visible && presented != null) {
    DisposableEffect(presented) {
      onDispose {
        if (presentedSuccessfully && !acknowledged) {
          currentOnMarkSeen(presented)
        }
      }
    }
  }

  if (!visible || presented == null) return
  var historyMode by rememberSaveable { mutableStateOf(false) }
  val dismiss = {
    if (presentedSuccessfully && !acknowledged) {
      acknowledged = true
      currentOnMarkSeen(presented)
    }
    onDismiss(presented)
  }

  AdaptiveUpdateContainer(
    visible = true,
    dismissible = true,
    onDismiss = dismiss,
    modifier = modifier,
  ) {
    WhatsNewHeader(
      title = if (historyMode) "Release history" else "What's new",
      onDismiss = dismiss,
    )
    Spacer(Modifier.height(16.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FilterChip(
        selected = !historyMode,
        onClick = { historyMode = false },
        label = { Text("What's new") },
      )
      FilterChip(
        selected = historyMode,
        onClick = { historyMode = true },
        label = { Text("History") },
      )
    }
    Spacer(Modifier.height(16.dp))
    if (historyMode) {
      HistoryContent(history = history, onAction = onAction)
    } else {
      WhatsNewContent(bundle = presented, onAction = onAction)
    }
    Spacer(Modifier.height(20.dp))
    Button(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text("Done") }
  }
}

@Composable
private fun WhatsNewHeader(title: String, onDismiss: () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
      text = title,
      style = MaterialTheme.typography.headlineSmall,
      modifier = Modifier.weight(1f).semantics { heading() },
    )
    TextButton(onClick = onDismiss) { Text("Close") }
  }
}

@Composable
private fun WhatsNewContent(
  bundle: WhatsNewBundle,
  onAction: (String) -> Unit,
) {
  val versions = mergeVersions(bundle.versions)
  val highlights = deduplicateHighlights(
    bundle.highlights.ifEmpty { versions.flatMap { it.highlights } },
  )
  Text(
    text = versionSummary(bundle.fromVersion, bundle.toVersion),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  if (versions.isNotEmpty()) {
    Spacer(Modifier.height(16.dp))
    Text(
      text = "Versions included",
      style = MaterialTheme.typography.titleSmall,
      modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.height(6.dp))
    versions.forEach { version ->
      VersionLine(version)
    }
  }
  Spacer(Modifier.height(16.dp))
  if (highlights.isEmpty()) {
    UpdateInformationCard("No release highlights are available.")
  } else {
    highlights.forEach { highlight -> HighlightItem(highlight, onAction) }
  }
}

@Composable
private fun VersionLine(version: WhatsNewVersion) {
  Column(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
    Text(
      text = version.title ?: "Version ${version.version.normalized}",
      style = MaterialTheme.typography.titleSmall,
    )
    if (version.title != null) {
      Text(
        text = version.version.normalized,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    formatTimestamp(version.publishedAt)?.let { published ->
      Text(
        text = published,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun HistoryContent(
  history: List<WhatsNewVersion>,
  onAction: (String) -> Unit,
) {
  val versions = globallyDeduplicatedVersions(history)
  if (versions.isEmpty()) {
    UpdateInformationCard("No release history is available yet.")
    return
  }
  versions.forEach { version ->
    key(version.version.normalized) {
      Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
      ) {
        Column(modifier = Modifier.padding(16.dp)) {
          VersionLine(version)
          version.highlights.forEach { highlight -> HighlightItem(highlight, onAction) }
        }
      }
    }
  }
}

@Composable
private fun HighlightItem(
  highlight: Highlight,
  onAction: (String) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
    CategoryLabel(highlight.category)
    Spacer(Modifier.height(6.dp))
    Text(text = highlight.text, style = MaterialTheme.typography.bodyMedium)
    val actionId = highlight.actionId?.takeIf(String::isNotBlank)
    if (actionId != null) {
      TextButton(
        onClick = { onAction(actionId) },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        modifier = Modifier.padding(top = 2.dp),
      ) { Text("More details") }
    }
  }
}

@Composable
private fun CategoryLabel(category: HighlightCategory) {
  val container = when (category) {
    HighlightCategory.BREAKING -> MaterialTheme.colorScheme.errorContainer
    HighlightCategory.SECURITY -> MaterialTheme.colorScheme.tertiaryContainer
    else -> MaterialTheme.colorScheme.secondaryContainer
  }
  val content = when (category) {
    HighlightCategory.BREAKING -> MaterialTheme.colorScheme.onErrorContainer
    HighlightCategory.SECURITY -> MaterialTheme.colorScheme.onTertiaryContainer
    else -> MaterialTheme.colorScheme.onSecondaryContainer
  }
  Surface(shape = MaterialTheme.shapes.small, color = container) {
    Text(
      text = categoryLabel(category),
      style = MaterialTheme.typography.labelMedium,
      color = content,
      modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
    )
  }
}
