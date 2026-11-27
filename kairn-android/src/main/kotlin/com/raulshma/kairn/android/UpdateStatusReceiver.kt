package com.raulshma.kairn.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Internal-only receiver for PackageInstaller status and user-action intents. */
class UpdateStatusReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    AndroidUpdatePlatform.dispatchStatus(context, intent)
  }
}
