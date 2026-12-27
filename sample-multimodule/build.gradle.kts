plugins {
  alias(libs.plugins.android.application)
}

android {
  namespace = "io.github.kezlab.taps"
  compileSdk = 36

  defaultConfig {
    applicationId = "io.github.kezlab.taps"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

dependencies {
  implementation(project(":sample-multimodule:counter"))
  implementation(project(":sample-multimodule:history"))
  debugImplementation(project(":inapp-mcp-core"))
}
