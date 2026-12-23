plugins {
  alias(libs.plugins.android.library)
  `maven-publish`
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

  publishing {
    singleVariant("release") {
      withSourcesJar()
    }
  }
}

dependencies {
  api(project(":inapp-mcp-core-no-op"))
  compileOnly(libs.androidx.room.runtime)
  compileOnly(libs.androidx.sqlite)
}

afterEvaluate {
  publishing {
    publications {
      create<MavenPublication>("release") {
        from(components["release"])
        artifactId = "inapp-mcp-room-no-op"
      }
    }
  }
}
