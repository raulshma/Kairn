plugins {
  `kotlin-dsl`
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.multiplatform) apply false
}

dependencies {
  implementation(libs.android.gradle.plugin)
  implementation(libs.kotlin.gradle.plugin)
  implementation(libs.dokka.gradle.plugin)
}

gradlePlugin {
  plugins {
    register("kairnKmpLibrary") {
      id = "com.raulshma.kairn.kmp.library"
      implementationClass = "com.raulshma.kairn.buildlogic.KmpLibraryPlugin"
    }
    register("kairnAndroidApplication") {
      id = "com.raulshma.kairn.android.application"
      implementationClass = "com.raulshma.kairn.buildlogic.AndroidApplicationPlugin"
    }
    register("kairnAndroidLibrary") {
      id = "com.raulshma.kairn.android.library"
      implementationClass = "com.raulshma.kairn.buildlogic.AndroidLibraryPlugin"
    }
    register("kairnPublishing") {
      id = "com.raulshma.kairn.publishing"
      implementationClass = "com.raulshma.kairn.buildlogic.KairnPublishingPlugin"
    }
  }
}
