package com.raulshma.kairn.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.raulshma.kairn.core.DownloadProgress
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdatePhase
import com.raulshma.kairn.core.UpdateUrgency
import com.raulshma.kairn.core.VerificationStage

@Composable
fun UpdateOverlay(
  phase: UpdatePhase,
  visible: Boolean,
  modifier: Modifier = Modifier,
  onDismiss: () -> Unit = {},
  onCheck: () -> Unit = {},
  onDownload: (ReleaseInfo) -> Unit = {},
  onInstall: () -> Unit = {},
  onRequestPermission: () -> Unit = {},
  onRetry: () -> Unit = {},
  onCancel: () -> Unit = {},
  onSnooze: (ReleaseInfo) -> Unit = {},
  onSkip: (ReleaseInfo) -> Unit = {},
  releaseNotes: @Composable ((ReleaseInfo) -> Unit)? = null,
) {
  var mandatoryReleaseId by rememberSaveable { mutableStateOf<String?>(null) }
  val release = phase.releaseOrNull
  val mandatory = when (phase) {
    is UpdatePhase.Available ->
      phase.urgency == UpdateUrgency.MANDATORY || phase.release.mandatory || !phase.canSkip
    else -> release?.let { it.mandatory || mandatoryReleaseId == it.id } == true
  }
  if (phase is UpdatePhase.Available) {
    val lockedId = phase.release.id.takeIf { mandatory }
    if (mandatoryReleaseId != lockedId) mandatoryReleaseId = lockedId
  } else if (release == null && mandatoryReleaseId != null) {
    mandatoryReleaseId = null
  }
  val dismissible = !mandatory

  AdaptiveUpdateContainer(
    visible = visible,
    dismissible = dismissible,
    onDismiss = onDismiss,
    modifier = modifier,
  ) {
    UpdateHeader(title = updateTitle(phase), dismissible = dismissible, onDismiss = onDismiss)
    Spacer(Modifier.height(20.dp))
    when (phase) {
      is UpdatePhase.Disabled -> UpdateInformationCard(formatDisabledReason(phase.reason))

      is UpdatePhase.Idle -> {
        UpdateBodyText(
          phase.lastCheckedAt?.let { "Last checked: ${formatTimestamp(it)}" }
            ?: "No update check has completed yet.",
        )
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Check for updates", onCheck)
      }

      is UpdatePhase.Checking -> {
        UpdateBodyText(formatCheckTrigger(phase.trigger))
        IndeterminateProgress("Checking for updates")
      }

      is UpdatePhase.UpToDate -> {
        UpdateInformationCard("Version ${phase.current.normalized} is up to date.")
        phase.checkedAt.takeIf(String::isNotBlank)?.let {
          UpdateBodyText("Last checked: ${formatTimestamp(it)}")
        }
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Check again", onCheck)
      }

      is UpdatePhase.Available -> {
        UrgencyLabel(phase.urgency)
        Spacer(Modifier.height(12.dp))
        ReleaseSummary(phase.release, phase.asset)
        if (mandatory) {
          Spacer(Modifier.height(12.dp))
          MandatoryNotice(
            required = phase.urgency == UpdateUrgency.MANDATORY || phase.release.mandatory,
          )
        }
        releaseNotes?.let { notes ->
          ReleaseNotesSection(phase.release, notes)
        }
        Spacer(Modifier.height(20.dp))
        PrimaryAction("Download update") { onDownload(phase.release) }
        if (phase.canSkip && !mandatory) {
          Spacer(Modifier.height(8.dp))
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            OutlinedButton(
              onClick = { onSnooze(phase.release) },
              modifier = Modifier.weight(1f),
            ) { Text("Snooze") }
            TextButton(
              onClick = { onSkip(phase.release) },
              modifier = Modifier.weight(1f),
            ) { Text("Skip version") }
          }
        }
      }

      is UpdatePhase.Downloading -> {
        ReleaseSummary(phase.release, phase.asset)
        Spacer(Modifier.height(16.dp))
        DownloadProgressContent(phase.progress)
        if (!mandatory) {
          Spacer(Modifier.height(16.dp))
          OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text("Cancel download")
          }
        }
      }

      is UpdatePhase.Verifying -> {
        ReleaseSummary(phase.release, phase.asset)
        Spacer(Modifier.height(16.dp))
        val step = VerificationStage.entries.indexOf(phase.stage) + 1
        UpdateBodyText("Checking ${formatVerificationStage(phase.stage)} · Step $step of ${VerificationStage.entries.size}")
        IndeterminateProgress("Verifying ${formatVerificationStage(phase.stage)}")
        if (!mandatory) {
          Spacer(Modifier.height(16.dp))
          OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text("Cancel update")
          }
        }
      }

      is UpdatePhase.PermissionRequired -> {
        ReleaseSummary(phase.release)
        Spacer(Modifier.height(12.dp))
        UpdateBodyText(
          "The download is verified. Allow this app to ${formatPermission(phase.permission)}, " +
            "then continue installation.",
        )
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Open permission settings", onRequestPermission)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onInstall, modifier = Modifier.fillMaxWidth()) {
          Text("I allowed it · Continue")
        }
      }

      is UpdatePhase.ReadyToInstall -> {
        ReleaseSummary(phase.release)
        Spacer(Modifier.height(12.dp))
        UpdateBodyText(
          "Version ${phase.release.version.normalized} is verified and ready to install. " +
            "Installation has not started yet.",
        )
        UpdateBodyText(phase.artifact.stored.ref.fileName)
        Spacer(Modifier.height(16.dp))
        PrimaryAction("Install update", onInstall)
      }

      is UpdatePhase.Installing -> {
        ReleaseSummary(phase.release)
        Spacer(Modifier.height(16.dp))
        UpdateBodyText("Follow the system installer prompts and keep the app open until installation finishes.")
        IndeterminateProgress("Installing update")
      }

      is UpdatePhase.Failed -> {
        val message = formatUpdateFailure(phase.failure)
        UpdateErrorCard(message)
        UpdateBodyText("Update ${formatStage(phase.stage)} failed.")
        phase.release?.let { failedRelease ->
          Spacer(Modifier.height(12.dp))
          ReleaseSummary(failedRelease)
          releaseNotes?.let { notes -> ReleaseNotesSection(failedRelease, notes) }
        }
        if (phase.retryable) {
          Spacer(Modifier.height(16.dp))
          PrimaryAction("Retry", onRetry)
        }
      }
    }
  }
}

@Composable
private fun UpdateHeader(title: String, dismissible: Boolean, onDismiss: () -> Unit) {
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
    if (dismissible) {
      TextButton(onClick = onDismiss) { Text("Close") }
    }
  }
}

@Composable
private fun UpdateBodyText(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 8.dp),
  )
}

@Composable
private fun PrimaryAction(text: String, onClick: () -> Unit) {
  Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(text) }
}

@Composable
internal fun UpdateInformationCard(text: String) {
  Surface(
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerHighest,
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.padding(16.dp),
    )
  }
}

@Composable
private fun UpdateErrorCard(message: String) {
  Surface(
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.errorContainer,
  ) {
    Text(
      text = message,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onErrorContainer,
      modifier = Modifier.padding(16.dp),
    )
  }
}

@Composable
private fun MandatoryNotice(required: Boolean) {
  Surface(
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.errorContainer,
  ) {
    Text(
      text = if (required) {
        "This update is required and cannot be skipped or dismissed."
      } else {
        "This update cannot be skipped or dismissed."
      },
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onErrorContainer,
      modifier = Modifier.padding(16.dp),
    )
  }
}

@Composable
private fun UrgencyLabel(urgency: UpdateUrgency) {
  val mandatory = urgency == UpdateUrgency.MANDATORY
  Surface(
    shape = MaterialTheme.shapes.small,
    color = if (mandatory) {
      MaterialTheme.colorScheme.errorContainer
    } else {
      MaterialTheme.colorScheme.secondaryContainer
    },
  ) {
    Text(
      text = formatUrgency(urgency),
      style = MaterialTheme.typography.labelLarge,
      color = if (mandatory) {
        MaterialTheme.colorScheme.onErrorContainer
      } else {
        MaterialTheme.colorScheme.onSecondaryContainer
      },
      modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
    )
  }
}

@Composable
private fun ReleaseSummary(release: ReleaseInfo, asset: ReleaseAsset? = null) {
  Column {
    Text("Version ${release.version.normalized}", style = MaterialTheme.typography.titleMedium)
    if (release.prerelease) {
      Text(
        text = "Pre-release",
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier.padding(top = 2.dp),
      )
    }
    asset?.let {
      Text(
        text = "${it.name} · ${formatBytes(it.sizeBytes)} · ${it.format.name}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

@Composable
private fun ReleaseNotesSection(
  release: ReleaseInfo,
  content: @Composable (ReleaseInfo) -> Unit,
) {
  Spacer(Modifier.height(20.dp))
  Text(
    text = "Release notes",
    style = MaterialTheme.typography.titleSmall,
    modifier = Modifier.semantics { heading() },
  )
  Spacer(Modifier.height(8.dp))
  content(release)
}

@Composable
private fun DownloadProgressContent(progress: DownloadProgress) {
  val knownTotal = progress.totalBytes > 0L
  val detail = if (knownTotal) {
    "${formatPercent(progress.fraction)} · ${formatBytes(progress.bytesRead)} of ${formatBytes(progress.totalBytes)}"
  } else {
    "${formatBytes(progress.bytesRead)} downloaded · Total size unknown"
  }
  val progressModifier = Modifier.fillMaxWidth().semantics {
    contentDescription = "Download progress: $detail"
    if (knownTotal) {
      progressBarRangeInfo = ProgressBarRangeInfo(progress.fraction, 0f..1f)
      stateDescription = formatPercent(progress.fraction)
    }
  }
  if (knownTotal) {
    LinearProgressIndicator(
      progress = { progress.fraction },
      modifier = progressModifier,
    )
  } else {
    LinearProgressIndicator(modifier = progressModifier)
  }
  Row(
    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Text(
      text = if (knownTotal) formatPercent(progress.fraction) else "Downloading",
      style = MaterialTheme.typography.labelLarge,
    )
    Text(
      text = "${formatBytes(progress.bytesRead)} / ${if (knownTotal) formatBytes(progress.totalBytes) else "unknown"}",
      style = MaterialTheme.typography.labelLarge,
    )
  }
  formatSpeed(progress.bytesPerSecond)?.let { speed ->
    UpdateBodyText("Speed: $speed")
  }
  formatEta(progress.etaSeconds)?.let { eta ->
    UpdateBodyText("Time remaining: $eta")
  }
  if (progress.resumed) UpdateBodyText("Download resumed")
}

@Composable
private fun IndeterminateProgress(description: String) {
  Spacer(Modifier.height(20.dp))
  LinearProgressIndicator(
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
  )
  Spacer(Modifier.height(8.dp))
}

private fun updateTitle(phase: UpdatePhase): String = when (phase) {
  is UpdatePhase.Disabled -> "Updates unavailable"
  is UpdatePhase.Idle -> "Software update"
  is UpdatePhase.Checking -> "Checking for updates"
  is UpdatePhase.UpToDate -> "You're up to date"
  is UpdatePhase.Available -> "Update available"
  is UpdatePhase.Downloading -> "Downloading update"
  is UpdatePhase.Verifying -> "Verifying update"
  is UpdatePhase.PermissionRequired -> "Permission required"
  is UpdatePhase.ReadyToInstall -> "Ready to install"
  is UpdatePhase.Installing -> "Installing update"
  is UpdatePhase.Failed -> "Update failed"
}
