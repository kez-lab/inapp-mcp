import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.kotlin.jvm)
  `java-gradle-plugin`
  alias(libs.plugins.vanniktech.maven)
}

java {
  sourceCompatibility = JavaVersion.VERSION_11
  targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_11)
  }
}

val generatePluginMeta by tasks.registering {
  val outputDir = layout.buildDirectory.dir("generated/sources/pluginMeta/kotlin")
  val pluginGroup = project.group.toString()
  val pluginVersion = project.version.toString()
  inputs.property("pluginGroup", pluginGroup)
  inputs.property("pluginVersion", pluginVersion)
  outputs.dir(outputDir)

  doLast {
    val file = outputDir.get().file("io/github/kezlab/inappmcp/gradle/InAppMcpPluginMeta.kt").asFile
    file.parentFile.mkdirs()
    file.writeText(
      """
      package io.github.kezlab.inappmcp.gradle

      internal object InAppMcpPluginMeta {
        const val GROUP: String = "$pluginGroup"
        const val VERSION: String = "$pluginVersion"
      }
      """.trimIndent() + "\n",
    )
  }
}

sourceSets.named("main") {
  kotlin.srcDir(generatePluginMeta)
}

gradlePlugin {
  plugins {
    create("inAppMcp") {
      id = "io.github.kez-lab.inapp-mcp"
      implementationClass = "io.github.kezlab.inappmcp.gradle.InAppMcpGradlePlugin"
      displayName = "inapp-mcp Gradle Plugin"
      description =
        "Automatically wires inapp-mcp real dependencies for enabled debug/QA buildTypes and *-no-op stubs for release and all other buildTypes."
    }
  }
}

dependencies {
  testImplementation(libs.junit)
  testImplementation(gradleTestKit())
}
