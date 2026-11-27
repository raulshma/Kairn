plugins {
  alias(libs.plugins.kairn.kmp.library)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.http.okhttp"
  }
  sourceSets {
    commonMain.dependencies { api(project(":kairn-core")) }
    jvmShared.dependencies {
      implementation(libs.kotlinx.coroutines.core)
      implementation(libs.kotlinx.serialization.json)
      implementation(libs.kotlinx.datetime)
      api(libs.okhttp)
      implementation(libs.okio)
    }
    jvmTest.dependencies {
      implementation(libs.kotlinx.coroutines.test)
      implementation(libs.okhttp.mockwebserver)
      implementation("com.squareup.okhttp3:okhttp-tls:${libs.versions.okhttp.get()}")
    }
  }
}
