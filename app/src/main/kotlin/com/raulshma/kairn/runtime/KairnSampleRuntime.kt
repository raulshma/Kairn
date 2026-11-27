package com.raulshma.kairn.runtime

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.UpdateController
import com.raulshma.kairn.whatsnew.WhatsNewController
import com.raulshma.kairn.whatsnew.WhatsNewState

interface KairnSampleRuntime {
  val currentVersion: AppVersion
  val updates: UpdateController
  val whatsNew: WhatsNewController
  val distributionManaged: Boolean

  suspend fun initialize()
  suspend fun refreshWhatsNew(locale: String): WhatsNewState
  suspend fun resumeInstallation()
}
