package com.raulshma.kairn.android

import android.app.Application
import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class UpdateOwnershipTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()

  @Test
  @Config(sdk = [34])
  fun `ownership is requested on api 34 only when enabled and permitted`() {
    shadowOf(context as Application).grantPermissions("android.permission.ENFORCE_UPDATE_OWNERSHIP")
    val enabled = AndroidUpdatePlatform(context, HOST, requestUpdateOwnership = true)
      .newSessionParams(123)
    val disabled = AndroidUpdatePlatform(context, HOST, requestUpdateOwnership = false)
      .newSessionParams(123)

    assertTrue(ownershipRequested(enabled))
    assertFalse(ownershipRequested(disabled))
  }

  @Test
  @Config(sdk = [34])
  fun `ownership policy does not request ownership without enforcement permission`() {
    val params = AndroidUpdatePlatform(context, HOST, requestUpdateOwnership = true)
      .newSessionParams(123)

    assertFalse(ownershipRequested(params))
  }

  @Test
  @Config(sdk = [33])
  fun `ownership policy does not call the api 34 method on older devices`() {
    val params = AndroidUpdatePlatform(context, HOST, requestUpdateOwnership = true)
      .newSessionParams(123)

    assertFalse(ownershipRequested(params))
  }

  private fun ownershipRequested(params: android.content.pm.PackageInstaller.SessionParams): Boolean {
    val field = params.javaClass.getField("installFlags")
    // PackageInstaller encodes update ownership as install flag 0x02000000.
    return field.getInt(params) and 0x02000000 != 0
  }

  private companion object {
    const val HOST = "com.raulshma.kairn.host"
  }
}
