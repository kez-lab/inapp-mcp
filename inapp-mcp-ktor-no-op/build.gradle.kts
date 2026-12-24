import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.kotlin.jvm)
  `java-library`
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

dependencies {
  api(project(":inapp-mcp-core-no-op"))
  api(libs.ktor.client.core)
  testImplementation(libs.junit)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.kotlinx.coroutines.test)
}
