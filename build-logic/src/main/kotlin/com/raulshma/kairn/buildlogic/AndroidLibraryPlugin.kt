package com.raulshma.kairn.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project

class AndroidLibraryPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    project.pluginManager.apply("com.android.library")
    project.extensions.configure<com.android.build.api.dsl.LibraryExtension>("android") {
      compileSdk = 37
      defaultConfig.minSdk = 24
      compileOptions {
        sourceCompatibility = org.gradle.api.JavaVersion.VERSION_17
        targetCompatibility = org.gradle.api.JavaVersion.VERSION_17
      }
      testOptions.unitTests.isIncludeAndroidResources = true
    }

    project.pluginManager.apply("com.raulshma.kairn.publishing")
  }
}
