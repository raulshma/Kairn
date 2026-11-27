plugins {
  alias(libs.plugins.kairn.kmp.library)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.testing"
  }
  sourceSets {
    commonMain.dependencies {
      implementation(project(":kairn-core"))
      implementation(libs.kotlinx.coroutines.core)
      implementation(libs.kotlinx.datetime)
    }
  }
}
