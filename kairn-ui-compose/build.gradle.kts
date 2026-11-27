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
  api(composeBom)
  api(project(":kairn-core"))
  api(project(":kairn-whatsnew"))
  api(libs.androidx.compose.ui)
  api(libs.androidx.compose.material3)
  debugImplementation(libs.androidx.compose.ui.tooling)
}
