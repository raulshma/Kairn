plugins {
  alias(libs.plugins.kairn.kmp.library)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.whatsnew"
  }
  sourceSets {
    commonMain.dependencies {
      api(project(":kairn-core"))
      api(libs.kotlinx.coroutines.core)
      api(libs.kotlinx.serialization.json)
      api(libs.kotlinx.datetime)
      implementation(libs.kotlinx.collections.immutable)
    }
    commonTest.dependencies {
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}
