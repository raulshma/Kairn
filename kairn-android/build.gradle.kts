plugins {
  alias(libs.plugins.kairn.android.library)
}

android {
  namespace = "com.raulshma.kairn.android"
}

dependencies {
  api(project(":kairn-core"))
  implementation(libs.kotlinx.coroutines.core)
  testImplementation(libs.junit)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.kotlinx.coroutines.test)
}
