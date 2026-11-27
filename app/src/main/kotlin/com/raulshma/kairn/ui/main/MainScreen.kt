package com.raulshma.kairn.ui.main

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raulshma.kairn.R
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.UpdatePhase
import com.raulshma.kairn.runtime.createKairnRuntime
import com.raulshma.kairn.ui.theme.KairnTheme
import com.raulshma.kairn.ui.update.UpdateOverlay
import com.raulshma.kairn.ui.update.UpdateSettingsRow
import com.raulshma.kairn.ui.update.WhatsNewDialog
import com.raulshma.kairn.whatsnew.WhatsNewBundle
import com.raulshma.kairn.whatsnew.WhatsNewVersion
import kotlin.time.Duration.Companion.days

@Composable
fun MainScreen(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val runtime = remember(context) { createKairnRuntime(context) }
  val screenViewModel: MainScreenViewModel = viewModel { MainScreenViewModel(runtime) }
  MainScreenContent(modifier = modifier, viewModel = screenViewModel)
}

@Composable
private fun MainScreenContent(
  modifier: Modifier,
  viewModel: MainScreenViewModel,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var updateVisible by rememberSaveable { mutableStateOf(false) }
  var whatsNewVisible by rememberSaveable { mutableStateOf(false) }
  var presentedWhatsNew by remember { mutableStateOf<WhatsNewBundle?>(null) }
  val lifecycleOwner = LocalLifecycleOwner.current

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) viewModel.onResume()
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(uiState.update) {
    when (uiState.update) {
      is UpdatePhase.Available,
      is UpdatePhase.PermissionRequired,
      is UpdatePhase.ReadyToInstall,
      is UpdatePhase.Failed,
      -> updateVisible = true
      is UpdatePhase.Idle,
      is UpdatePhase.UpToDate,
      is UpdatePhase.Disabled,
      -> updateVisible = false
      else -> Unit
    }
  }

  LaunchedEffect(uiState.whatsNew.pending, updateVisible) {
    val pending = uiState.whatsNew.pending
    if (pending != null && !updateVisible) {
      presentedWhatsNew = pending
      whatsNewVisible = true
    }
  }

  Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    if (uiState.isInitializing) {
      Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        CircularProgressIndicator()
        Text("Preparing Kairn…", modifier = Modifier.padding(top = 16.dp))
      }
    } else {
      SampleContent(
        state = uiState,
        onOpenUpdate = { updateVisible = true },
        onCheck = viewModel::checkForUpdates,
        onOpenWhatsNew = {
          uiState.whatsNew.pending?.let { presentedWhatsNew = it }
          whatsNewVisible = true
        },
      )
    }
  }

  UpdateOverlay(
    phase = uiState.update,
    visible = updateVisible,
    onDismiss = { updateVisible = false },
    onCheck = viewModel::checkForUpdates,
    onDownload = viewModel::download,
    onInstall = viewModel::install,
    onRequestPermission = viewModel::requestInstallPermission,
    onRetry = viewModel::retry,
    onCancel = viewModel::cancel,
    onSnooze = { release -> viewModel.snooze(release, 3.days) },
    onSkip = viewModel::skip,
    releaseNotes = { release -> ReleaseNotesText(release) },
  )

  WhatsNewDialog(
    bundle = presentedWhatsNew,
    visible = whatsNewVisible && presentedWhatsNew != null && !updateVisible,
    history = uiState.whatsNew.history,
    onMarkSeen = viewModel::markWhatsNewSeen,
    onDismiss = { bundle ->
      viewModel.dismissWhatsNew(bundle)
      presentedWhatsNew = null
      whatsNewVisible = false
    },
    onAction = viewModel::resolveWhatsNewAction,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SampleContent(
  state: MainScreenUiState,
  onOpenUpdate: () -> Unit,
  onCheck: () -> Unit,
  onOpenWhatsNew: () -> Unit,
) {
  Scaffold(
    topBar = {
      CenterAlignedTopAppBar(
        title = { Text(stringResource(R.string.app_name)) },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.primaryContainer,
          titleContentColor = MaterialTheme.colorScheme.primary,
        ),
      )
    },
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .verticalScroll(rememberScrollState())
        .padding(20.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Text("Strict, verified self-updates", style = MaterialTheme.typography.headlineSmall)
      Text(
        "Installed version ${state.currentVersion.normalized}",
        style = MaterialTheme.typography.bodyLarge,
      )
      if (state.distributionManaged) {
        Card(modifier = Modifier.fillMaxWidth()) {
          Text(
            "This build is managed by your app distributor. Software updates and install permission are disabled; What's New remains available.",
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
          )
        }
      }
      UpdateSettingsRow(phase = state.update, onOpenUpdate = onOpenUpdate)
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!state.distributionManaged) {
          Button(onClick = onCheck) { Text("Check for updates") }
        }
        OutlinedButton(
          onClick = onOpenWhatsNew,
          enabled = state.whatsNew.pending != null,
        ) { Text("What's New") }
      }
      state.whatsNew.failure?.let { failure ->
        Text(
          "What's New could not refresh: ${failure.message.orEmpty()}",
          color = MaterialTheme.colorScheme.error,
          style = MaterialTheme.typography.bodySmall,
        )
      }
      Text("Release history", style = MaterialTheme.typography.titleLarge)
      if (state.whatsNew.history.isEmpty()) {
        Text("No release history is available yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else {
        state.whatsNew.history.forEach { version -> HistoryCard(version) }
      }
    }
  }
}

@Composable
private fun HistoryCard(version: WhatsNewVersion) {
  Card(modifier = Modifier.fillMaxWidth()) {
    Column(modifier = Modifier.padding(16.dp)) {
      Text(version.title ?: "Version ${version.version.normalized}", style = MaterialTheme.typography.titleMedium)
      version.highlights.forEach { highlight ->
        Text(
          "${highlight.category.name.lowercase().replaceFirstChar(Char::titlecase)}: ${highlight.text}",
          modifier = Modifier.padding(top = 6.dp),
          style = MaterialTheme.typography.bodyMedium,
        )
      }
    }
  }
}

@Composable
private fun ReleaseNotesText(release: ReleaseInfo) {
  val locale = LocalConfiguration.current.locales[0]
  val notes = release.notes
  val text = notes?.localized?.get(locale.toLanguageTag())
    ?: notes?.localized?.get(locale.language)
    ?: notes?.localized?.get("en")
    ?: notes?.markdown
  if (text.isNullOrBlank()) {
    Text("No release notes were provided.", color = MaterialTheme.colorScheme.onSurfaceVariant)
  } else {
    Text(text, style = MaterialTheme.typography.bodyMedium)
  }
}

@Preview(showBackground = true, showSystemUi = true)
@Composable
fun KairnSamplePreview() {
  KairnTheme {
    Surface {
      Text("Kairn update sample", modifier = Modifier.padding(24.dp))
    }
  }
}
