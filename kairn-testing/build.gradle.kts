plugins {
  alias(libs.plugins.kairn.kmp.library)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.testing"
  }
  sourceSets {
    commonMain.dependencies {
      api(project(":kairn-core"))
      api(libs.kotlinx.coroutines.core)
    }
  }
}
