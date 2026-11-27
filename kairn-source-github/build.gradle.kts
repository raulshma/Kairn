plugins {
  alias(libs.plugins.kairn.kmp.library)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.source.github"
  }
  sourceSets {
    commonMain.dependencies {
      implementation(project(":kairn-core"))
      implementation(libs.kotlinx.serialization.json)
    }
    jvmTest.dependencies {
      implementation(project(":kairn-http-okhttp"))
      implementation(libs.kotlinx.coroutines.test)
      implementation(libs.okhttp.mockwebserver)
      implementation(libs.okhttp.tls)
    }
  }
}
