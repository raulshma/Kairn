pluginManagement {
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

plugins {
  id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "Kairn"

includeBuild("build-logic")
include(
  ":app",
  ":kairn-core",
  ":kairn-whatsnew",
  ":kairn-http-okhttp",
  ":kairn-source-github",
  ":kairn-storage-datastore",
  ":kairn-android",
  ":kairn-noop",
  ":kairn-ui-compose",
  ":kairn-testing",
)
