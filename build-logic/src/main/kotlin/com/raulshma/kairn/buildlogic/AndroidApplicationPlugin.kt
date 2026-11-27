package com.raulshma.kairn.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register

class AndroidApplicationPlugin : Plugin<Project> {
  override fun apply(target: Project) {
    target.pluginManager.apply("com.android.application")
    target.tasks.register<VerifyFdroidCompliance>("verifyFdroidCompliance") {
      dependsOn("assembleFdroidDebug")
      apkPath.set(target.layout.buildDirectory.file("outputs/apk/fdroid/debug/app-fdroid-debug.apk"))
    }
  }
}
