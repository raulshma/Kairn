plugins {
  alias(libs.plugins.kairn.android.library)
  alias(libs.plugins.compose.compiler)
}

android {
  namespace = "com.raulshma.kairn.ui.update"
  buildFeatures { compose = true }
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  api(project(":kairn-core"))
  api(project(":kairn-whatsnew"))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.lifecycle.runtime.compose)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
