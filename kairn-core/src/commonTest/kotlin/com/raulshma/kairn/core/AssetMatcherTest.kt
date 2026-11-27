package com.raulshma.kairn.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AssetMatcherTest {
  private val environment = UpdateEnvironment(
    currentVersion = AppVersion.parse("1.0.0"),
    supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
    formFactor = FormFactor.TABLET,
    installationId = "test",
  )

  private fun asset(name: String, labels: Set<String> = emptySet(), format: PackageFormat = PackageFormat.APK) =
    ReleaseAsset(name, name, "https://github.com/$name", 100, "a".repeat(64), format = format, labels = labels)

  @Test fun prefersAbiOrderThenUniversal() {
    val assets = listOf(asset("app-universal.apk", setOf("universal")), asset("app-armeabi-v7a.apk", setOf("armeabi-v7a")), asset("app-arm64-v8a.apk", setOf("arm64-v8a")))
    assertEquals("app-arm64-v8a.apk", AssetMatcher.Builder().build().select(assets, environment)?.name)
    assertEquals("app-armeabi-v7a.apk", AssetMatcher.Builder().fallbackUniversal(false).build().select(assets.take(2), environment)?.name)
  }

  @Test fun requiredTokensFormFactorAndExclusions() {
    val assets = listOf(asset("phone.apk"), asset("tablet-debug.apk", setOf("tablet")), asset("tablet.apk", setOf("tablet")))
    val matcher = AssetMatcher.Builder().requireTokenIf("tablet") { it.formFactor == FormFactor.TABLET }.excludePatterns("*-debug.apk").build()
    assertEquals("tablet.apk", matcher.select(assets, environment)?.name)
  }

  @Test fun rejectsUnsupportedFormatsAndInvalidSizes() {
    val assets = listOf(asset("app.exe", format = PackageFormat.EXE), asset("app.apk").copy(sizeBytes = 0))
    assertNull(AssetMatcher.Builder().build().select(assets, environment))
  }
}
