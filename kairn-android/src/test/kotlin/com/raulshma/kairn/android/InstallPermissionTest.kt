package com.raulshma.kairn.android

import android.content.Context
import android.net.Uri
import android.provider.Settings
import com.raulshma.kairn.core.UpdateFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class InstallPermissionTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()

  @Test
  @Config(sdk = [34])
  fun `api 26 plus permission state launch and resume use the app settings page`() = runBlocking {
    shadowOf(context.packageManager).setCanRequestPackageInstalls(false)
    val platform = AndroidUpdatePlatform(context, HOST)

    assertFalse(platform.canInstall())
    platform.requestInstallPermission()

    val intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
    assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
    assertEquals(Uri.parse("package:$HOST"), intent.data)
    assertFalse(platform.resumeInstallPermission())

    shadowOf(context.packageManager).setCanRequestPackageInstalls(true)
    assertTrue(platform.resumeInstallPermission())
  }

  @Test
  @Config(sdk = [24])
  fun `api 24 and 25 use the legacy unknown sources setting`() = runBlocking {
    Settings.Secure.putInt(context.contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0)
    val platform = AndroidUpdatePlatform(context, HOST)

    assertFalse(platform.canInstall())
    platform.requestInstallPermission()
    assertEquals(
      Settings.ACTION_SECURITY_SETTINGS,
      shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity.action,
    )

    Settings.Secure.putInt(context.contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 1)
    assertTrue(platform.canInstall())
  }

  @Test
  @Config(sdk = [28])
  fun `invalid certificate pins fail as invalid configuration`() {
    val failure = assertThrows(UpdateFailure.InvalidConfiguration::class.java) {
      AndroidUpdatePlatform(context, HOST, setOf("not-a-sha-256"))
    }

    assertTrue(failure.detail.contains("Invalid pinned SHA-256"))
  }

  private companion object {
    const val HOST = "com.raulshma.kairn.host"
  }
}
