package com.raulshma.kairn.runtime

import android.content.Context
import android.os.Build
import com.raulshma.kairn.R
import com.raulshma.kairn.android.AndroidUpdatePlatform
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.HttpsHostValidator
import com.raulshma.kairn.core.PackageFormat
import com.raulshma.kairn.core.ReleaseChannel
import com.raulshma.kairn.core.ReleaseNotes
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.StorageKeys
import com.raulshma.kairn.core.UpdateController
import com.raulshma.kairn.core.UpdateKit
import com.raulshma.kairn.core.assetMatcher
import com.raulshma.kairn.http.okhttp.FileArtifactStore
import com.raulshma.kairn.http.okhttp.OkHttpArtifactDownloader
import com.raulshma.kairn.http.okhttp.OkHttpHttpTransport
import com.raulshma.kairn.source.github.GitHubReleaseSource
import com.raulshma.kairn.storage.datastore.DataStoreUpdateStorage
import com.raulshma.kairn.storage.datastore.DataStoreWhatsNewStorage
import com.raulshma.kairn.whatsnew.BundledRelease
import com.raulshma.kairn.whatsnew.MinimumSignificance
import com.raulshma.kairn.whatsnew.WhatsNewConfig
import com.raulshma.kairn.whatsnew.WhatsNewController
import com.raulshma.kairn.whatsnew.WhatsNewState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException

fun createKairnRuntime(context: Context): KairnSampleRuntime = StoreKairnRuntime.get(context)

class StoreKairnRuntime private constructor(
  override val updates: UpdateController,
  override val whatsNew: WhatsNewController,
  override val currentVersion: AppVersion,
  private val source: GitHubReleaseSource,
  private val platform: AndroidUpdatePlatform,
) : KairnSampleRuntime {
  override val distributionManaged = false

  override suspend fun initialize() {
    updates.initialize()
    whatsNew.initialize()
  }

  override suspend fun refreshWhatsNew(locale: String): WhatsNewState {
    val releases = try {
      source.fetch(ReleaseChannel.ALPHA)
    } catch (failure: CancellationException) {
      throw failure
    } catch (_: Exception) {
      emptyList()
    }
    return whatsNew.refresh(currentVersion, releases, locale)
  }

  override suspend fun resumeInstallation() {
    platform.resumeInstall()
    updates.requestInstallPermission()
  }

  companion object {
    @Volatile private var instance: StoreKairnRuntime? = null

    fun get(context: Context): StoreKairnRuntime = instance ?: synchronized(this) {
      instance ?: create(context.applicationContext).also { instance = it }
    }

    private fun create(context: Context): StoreKairnRuntime {
      val appContext = context.applicationContext
      val stateDirectory = File(appContext.filesDir, "kairn-state")
      val storage = DataStoreUpdateStorage.create(stateDirectory)
      val whatsNewStorage = DataStoreWhatsNewStorage.create(stateDirectory)
      val security = SecurityConfig()
      val validator = HttpsHostValidator(security.allowedDownloadHosts + "api.github.com")
      val http = OkHttpHttpTransport(validator, security.maxMetadataBytes)
      val source = GitHubReleaseSource(
        owner = appContext.getString(R.string.kairn_github_owner),
        repository = appContext.getString(R.string.kairn_github_repository),
        http = http,
        security = security,
        storage = storage,
      )
      val artifactStore = FileArtifactStore(File(appContext.filesDir, "kairn-artifacts"), security)
      val platform = AndroidUpdatePlatform(appContext, appContext.packageName, artifactStore = artifactStore)
      val installed = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
      val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) installed.longVersionCode else installed.versionCode.toLong()
      val currentVersion = AppVersion.parse(installed.versionName ?: versionCode.toString(), versionCode)
      val installationId = runBlockingInstallationId(storage)
      val updates = UpdateKit.create {
        this.currentVersion = currentVersion
        this.versionCode = versionCode
        this.installationId = installationId
        this.source = source
        this.http = http
        this.storage = storage
        this.platform = platform
        this.artifactStore = artifactStore
        this.downloader = OkHttpArtifactDownloader(http, artifactStore, security)
        this.security = security
        this.urlValidator = validator
        this.validatorTag = "sample-github-v1"
        this.matcher = assetMatcher {
          preferFormat(PackageFormat.APK)
          abiPreference(Build.SUPPORTED_ABIS.toList())
        }
        this.supportedAbis = Build.SUPPORTED_ABIS.toList()
        this.locale = appContext.resources.configuration.locales[0].toLanguageTag()
      }
      val whatsNew = WhatsNewController(
        whatsNewStorage,
        WhatsNewConfig(
          minimumSignificance = MinimumSignificance.PATCH,
          bundled = listOf(
            BundledRelease(
              version = AppVersion.parse("1.0.0"),
              notes = ReleaseNotes("## Features\n- Strict verified self-updates\n- Adaptive update and What's New UI"),
            ),
            BundledRelease(
              version = AppVersion.parse("1.0.1"),
              notes = ReleaseNotes("## Fixes\n- Resumable downloads and clearer recovery states"),
            ),
          ),
        ),
      )
      return StoreKairnRuntime(updates, whatsNew, currentVersion, source, platform)
    }
  }
}

private fun runBlockingInstallationId(storage: DataStoreUpdateStorage): String {
  var id = ""
  kotlinx.coroutines.runBlocking {
    id = storage.read()[StorageKeys.INSTALLATION_ID] ?: storage.transaction { snapshot ->
      val existing = snapshot[StorageKeys.INSTALLATION_ID]
      val generated = existing ?: UUID.randomUUID().toString()
      snapshot.with(StorageKeys.INSTALLATION_ID, generated) to generated
    }
  }
  return id
}
