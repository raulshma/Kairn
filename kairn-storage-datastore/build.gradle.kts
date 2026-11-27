plugins {
  alias(libs.plugins.kairn.kmp.library)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.storage.datastore"
  }
  sourceSets {
    commonMain.dependencies {
      api(project(":kairn-core"))
      api(project(":kairn-whatsnew"))
      api(libs.datastore.preferences.core)
      api(libs.kotlinx.coroutines.core)
      api(libs.kotlinx.serialization.json)
    }
    jvmTest.dependencies {
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}
