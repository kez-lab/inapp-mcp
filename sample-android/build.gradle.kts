plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
}

android {
  namespace = "io.github.kezlab.inappmcp.sample"
  compileSdk = 36

  defaultConfig {
    applicationId = "io.github.kezlab.inappmcp.sample"
    minSdk = 26
    targetSdk = 36
    versionCode = 2
    versionName = "0.2.0"
  }

  buildTypes {
    release {
      isMinifyEnabled = false
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
  }
}

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.ktor.client.cio)
  implementation(libs.androidx.datastore.preferences)

  // Chucker-style drop-in: zero src/debug vs src/release boilerplate, zero bytes in release DEX
  debugImplementation(project(":inapp-mcp-retrofit"))
  releaseImplementation(project(":inapp-mcp-retrofit-no-op"))

  debugImplementation(project(":inapp-mcp-ktor"))
  releaseImplementation(project(":inapp-mcp-ktor-no-op"))

  debugImplementation(project(":inapp-mcp-room"))
  releaseImplementation(project(":inapp-mcp-room-no-op"))

  debugImplementation(project(":inapp-mcp-prefs"))
  releaseImplementation(project(":inapp-mcp-prefs-no-op"))

  debugImplementation(project(":inapp-mcp-datastore"))
  releaseImplementation(project(":inapp-mcp-datastore-no-op"))
}
