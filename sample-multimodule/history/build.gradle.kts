plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "io.github.kezlab.taps.history"
  compileSdk = 36
  defaultConfig { minSdk = 26 }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

dependencies {
  debugImplementation(project(":inapp-mcp-core"))
}
