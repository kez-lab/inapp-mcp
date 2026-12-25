import com.vanniktech.maven.publish.MavenPublishBaseExtension

plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.library) apply false
  alias(libs.plugins.kotlin.jvm) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.vanniktech.maven) apply false
}

val moduleDescriptions = mapOf(
  "inapp-mcp-core" to "Zero-dependency pure in-app MCP and HTTP /actions loopback server for Android and JVM apps",
  "inapp-mcp-core-no-op" to "Release no-op stub for inapp-mcp-core with zero network or server code in release DEX",
  "inapp-mcp-okhttp" to "OkHttp interceptor adapter for inapp-mcp network mocking and request inspection",
  "inapp-mcp-okhttp-no-op" to "Release no-op stub for inapp-mcp-okhttp",
  "inapp-mcp-retrofit" to "Retrofit interface endpoint discovery adapter for inapp-mcp",
  "inapp-mcp-retrofit-no-op" to "Release no-op stub for inapp-mcp-retrofit",
  "inapp-mcp-ktor" to "Ktor Client plugin adapter for inapp-mcp network mocking and request inspection",
  "inapp-mcp-ktor-no-op" to "Release no-op stub for inapp-mcp-ktor",
  "inapp-mcp-room" to "Room and SQLite guarded SQL inspection adapter for inapp-mcp",
  "inapp-mcp-room-no-op" to "Release no-op stub for inapp-mcp-room",
  "inapp-mcp-prefs" to "Android SharedPreferences guarded inspection adapter for inapp-mcp",
  "inapp-mcp-prefs-no-op" to "Release no-op stub for inapp-mcp-prefs",
  "inapp-mcp-datastore" to "AndroidX DataStore (Preferences and Typed) guarded inspection adapter for inapp-mcp",
  "inapp-mcp-datastore-no-op" to "Release no-op stub for inapp-mcp-datastore",
  "inapp-mcp-gradle-plugin" to "Gradle plugin that automatically wires inapp-mcp debug and release no-op dependencies across all Android buildTypes",
)

subprojects {
  group = property("GROUP") as String
  version = property("VERSION_NAME") as String

  pluginManager.withPlugin("com.vanniktech.maven.publish") {
    extensions.configure<MavenPublishBaseExtension> {
      coordinates(
        groupId = project.group.toString(),
        artifactId = project.name,
        version = project.version.toString(),
      )
      pom {
        name.set(project.name)
        description.set(moduleDescriptions[project.name] ?: property("POM_DESCRIPTION").toString())
      }
    }
  }
}
