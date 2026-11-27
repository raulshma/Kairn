package com.raulshma.kairn.buildlogic

import java.util.zip.ZipFile
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction

abstract class VerifyFdroidCompliance : DefaultTask() {
  @get:InputFile
  abstract val apkPath: RegularFileProperty

  init {
    outputs.upToDateWhen { false }
  }

  @TaskAction
  fun verify() {
    val forbidden = listOf(
      "android.permission.REQUEST_INSTALL_PACKAGES",
      "android/content/pm/PackageInstaller",
      "com/raulshma/kairn/android/",
    )
    val required = listOf(
      "Lcom/raulshma/kairn/whatsnew/WhatsNewController;",
      "Lcom/raulshma/kairn/noop/NoopUpdateEngine;",
    )
    val apk = apkPath.get().asFile
    check(apk.isFile) { "F-Droid APK not found: $apk" }
    ZipFile(apk).use { zip ->
      val manifest = requireNotNull(zip.getEntry("AndroidManifest.xml")) { "F-Droid APK has no manifest" }
      val manifestText = zip.getInputStream(manifest).readBytes().toString(Charsets.ISO_8859_1)
      forbidden.forEach { token -> check(!manifestText.contains(token)) { "Forbidden installer token in F-Droid manifest: $token" } }

      val dexNames = zip.entries().asSequence().map { it.name }.filter { it.endsWith(".dex") }.toList()
      check(dexNames.isNotEmpty()) { "F-Droid APK has no DEX artifacts" }
      val dexText = dexNames.joinToString(separator = "") { name ->
        zip.getInputStream(requireNotNull(zip.getEntry(name))).readBytes().toString(Charsets.ISO_8859_1)
      }
      forbidden.forEach { token -> check(!dexText.contains(token)) { "Forbidden installer token in F-Droid DEX: $token" } }
      required.forEach { token -> check(dexText.contains(token)) { "Missing What's New or no-op class in F-Droid DEX: $token" } }
    }
  }
}
