plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.vanniktech.maven)
}

android {
  namespace = "io.github.kezlab.inappmcp.room"
  compileSdk = 36

  defaultConfig {
    minSdk = 21
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
}

dependencies {
  api(project(":inapp-mcp-core-no-op"))
  compileOnly(libs.androidx.room.runtime)
  compileOnly(libs.androidx.sqlite)
}
