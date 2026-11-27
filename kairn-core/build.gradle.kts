plugins {
  alias(libs.plugins.kairn.kmp.library)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.core"
  }
  sourceSets {
    commonMain.dependencies {
      api(libs.kotlinx.coroutines.core)
      api(libs.kotlinx.serialization.json)
      implementation(libs.kotlinx.datetime)
    }
    commonTest.dependencies {
      implementation(libs.kotlinx.coroutines.test)
      implementation(project(":kairn-testing"))
    }
  }
}
