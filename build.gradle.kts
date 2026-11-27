plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.android.kmp.library) apply false
  alias(libs.plugins.kotlin.multiplatform) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.binary.compatibility)
  alias(libs.plugins.dokka)
}

apiValidation {
  ignoredProjects += listOf("app", "kairn-android", "kairn-ui-compose")
}

dokka {
  moduleName.set("Kairn")
}

dependencies {
  dokka(project(":kairn-core"))
  dokka(project(":kairn-whatsnew"))
  dokka(project(":kairn-http-okhttp"))
  dokka(project(":kairn-source-github"))
  dokka(project(":kairn-storage-datastore"))
  dokka(project(":kairn-android"))
  dokka(project(":kairn-noop"))
  dokka(project(":kairn-ui-compose"))
  dokka(project(":kairn-testing"))
}
