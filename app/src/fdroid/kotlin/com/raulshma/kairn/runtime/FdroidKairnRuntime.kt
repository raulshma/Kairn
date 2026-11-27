package com.raulshma.kairn.runtime

import android.content.Context
import android.os.Build
import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.ReleaseNotes
import com.raulshma.kairn.core.UpdateController
import com.raulshma.kairn.noop.NoopUpdateEngine
import com.raulshma.kairn.storage.datastore.DataStoreUpdateStorage
import com.raulshma.kairn.storage.datastore.DataStoreWhatsNewStorage
import com.raulshma.kairn.whatsnew.MinimumSignificance
import com.raulshma.kairn.whatsnew.WhatsNewConfig
import com.raulshma.kairn.whatsnew.WhatsNewController
import com.raulshma.kairn.whatsnew.WhatsNewState
import java.io.File

fun createKairnRuntime(context: Context): KairnSampleRuntime = FdroidKairnRuntime.get(context.applicationContext)

class FdroidKairnRuntime private constructor(
  override val updates: UpdateController,
  override val whatsNew: WhatsNewController,
  override val currentVersion: AppVersion,
) : KairnSampleRuntime {
  override val distributionManaged = true

  override suspend fun initialize() {
    updates.initialize()
    whatsNew.initialize()
  }

  override suspend fun refreshWhatsNew(locale: String): WhatsNewState =
    whatsNew.refresh(currentVersion, sampleReleases, locale)

  override suspend fun resumeInstallation() {
    updates.requestInstallPermission()
  }

  companion object {
    @Volatile private var instance: FdroidKairnRuntime? = null

    fun get(context: Context): FdroidKairnRuntime = instance ?: synchronized(this) {
      instance ?: create(context).also { instance = it }
    }

    private fun create(context: Context): FdroidKairnRuntime {
      val installed = context.packageManager.getPackageInfo(context.packageName, 0)
      val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) installed.longVersionCode else installed.versionCode.toLong()
      val currentVersion = AppVersion.parse(installed.versionName ?: versionCode.toString(), versionCode)
      val stateDirectory = File(context.filesDir, "kairn-state")
      val storage = DataStoreUpdateStorage.create(stateDirectory)
      val whatsNewStorage = DataStoreWhatsNewStorage.create(stateDirectory)
      val updates = NoopUpdateEngine.create(currentVersion, storage)
      return FdroidKairnRuntime(
        updates,
        WhatsNewController(whatsNewStorage, WhatsNewConfig(minimumSignificance = MinimumSignificance.PATCH)),
        currentVersion,
      )
    }
  }
}

private val sampleReleases = listOf(
  ReleaseInfo(
    id = "sample-1.0.0",
    version = AppVersion.parse("1.0.0"),
    tagName = "v1.0.0",
    notes = ReleaseNotes("## Features\n- Offline What's New history\n- Distribution-managed update status"),
  ),
  ReleaseInfo(
    id = "sample-1.0.1",
    version = AppVersion.parse("1.0.1"),
    tagName = "v1.0.1",
    notes = ReleaseNotes("## Improvements\n- Side-by-side F-Droid sample\n## Fixes\n- Preserved release history across launches"),
  ),
)
