package com.raulshma.kairn.buildlogic

import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class KmpLibraryPlugin : Plugin<Project> {
  override fun apply(project: Project) {
    project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
    project.pluginManager.apply("com.android.kotlin.multiplatform.library")

    project.extensions.configure(KotlinMultiplatformExtension::class.java) {
      jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
      }
      applyDefaultHierarchyTemplate()
      sourceSets.maybeCreate("jvmShared").apply { dependsOn(sourceSets.getByName("commonMain")) }
      sourceSets.getByName("androidMain").dependsOn(sourceSets.getByName("jvmShared"))
      sourceSets.getByName("jvmMain").dependsOn(sourceSets.getByName("jvmShared"))
      sourceSets.getByName("commonTest").dependencies { implementation(kotlin("test")) }
      sourceSets.getByName("jvmTest").dependencies { implementation(kotlin("test")) }
    }

    project.extensions.getByType(KotlinMultiplatformExtension::class.java)
      .targets
      .getByName("android")
      .let { it as KotlinMultiplatformAndroidLibraryTarget }
      .apply {
        compileSdk = 37
        minSdk = 24
        androidResources { enable = true }
        withHostTest {}
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
      }

    project.pluginManager.apply("com.raulshma.kairn.publishing")
  }
}
