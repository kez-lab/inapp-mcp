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

rootProject.name = "inapp-mcp"

include(":inapp-mcp-core")
include(":inapp-mcp-core-no-op")
include(":inapp-mcp-okhttp")
include(":inapp-mcp-okhttp-no-op")
include(":inapp-mcp-retrofit")
include(":inapp-mcp-retrofit-no-op")
include(":inapp-mcp-ktor")
include(":inapp-mcp-ktor-no-op")
include(":inapp-mcp-room")
include(":inapp-mcp-room-no-op")
include(":inapp-mcp-prefs")
include(":inapp-mcp-prefs-no-op")
include(":inapp-mcp-datastore")
include(":inapp-mcp-datastore-no-op")
include(":inapp-mcp-gradle-plugin")
include(":sample-android")

include(":sample-multimodule")
include(":sample-multimodule:counter")
include(":sample-multimodule:history")
