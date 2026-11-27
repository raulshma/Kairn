plugins {
  alias(libs.plugins.kairn.kmp.library)
}

kotlin {
  targets.withType<com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget>().configureEach {
    namespace = "com.raulshma.kairn.noop"
  }
  sourceSets {
    commonMain.dependencies { api(project(":kairn-core")) }
    commonTest.dependencies { implementation(libs.kotlinx.coroutines.test) }
  }
}
