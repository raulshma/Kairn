plugins {
  alias(libs.plugins.kairn.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "com.raulshma.kairn"
  compileSdk = 37
  defaultConfig {
    applicationId = "com.raulshma.kairn"
    minSdk = 24
    targetSdk = 37
    versionCode = providers.gradleProperty("kairnStoreVersionCode").orNull?.toIntOrNull() ?: 1
    versionName = providers.gradleProperty("kairnStoreVersionName").orNull ?: "1.0.0"
    resValue("string", "kairn_github_owner", providers.gradleProperty("kairnGitHubOwner").orElse("raulshma").get())
    resValue("string", "kairn_github_repository", providers.gradleProperty("kairnGitHubRepository").orElse("Kairn").get())

    flavorDimensions += "distribution"
    productFlavors {
      create("store") {
        dimension = "distribution"
      }
      create("fdroid") {
        dimension = "distribution"
        applicationIdSuffix = ".fdroid"
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    resValues = true
    aidl = false
    buildConfig = false
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, Android runner
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(project(":kairn-testing"))
  testImplementation(project(":kairn-noop"))

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  implementation(project(":kairn-core"))
  implementation(project(":kairn-whatsnew"))
  implementation(project(":kairn-ui-compose"))
  implementation(project(":kairn-storage-datastore"))

  "storeImplementation"(project(":kairn-http-okhttp"))
  "storeImplementation"(project(":kairn-source-github"))
  "storeImplementation"(project(":kairn-android"))
  "fdroidImplementation"(project(":kairn-noop"))
}
