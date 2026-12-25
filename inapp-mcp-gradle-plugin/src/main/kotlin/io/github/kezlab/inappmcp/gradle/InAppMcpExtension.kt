package io.github.kezlab.inappmcp.gradle

import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import javax.inject.Inject

/**
 * Supported `inapp-mcp` artifacts that have matching `*-no-op` release stubs.
 */
enum class InAppMcpModule(
  val debugArtifactId: String,
  val noOpArtifactId: String,
) {
  CORE("inapp-mcp-core", "inapp-mcp-core-no-op"),
  OKHTTP("inapp-mcp-okhttp", "inapp-mcp-okhttp-no-op"),
  RETROFIT("inapp-mcp-retrofit", "inapp-mcp-retrofit-no-op"),
  KTOR("inapp-mcp-ktor", "inapp-mcp-ktor-no-op"),
  ROOM("inapp-mcp-room", "inapp-mcp-room-no-op"),
  PREFS("inapp-mcp-prefs", "inapp-mcp-prefs-no-op"),
  DATASTORE("inapp-mcp-datastore", "inapp-mcp-datastore-no-op"),
}

/**
 * Gradle DSL extension (`inAppMcp { ... }`) for wiring `inapp-mcp` dependencies automatically.
 *
 * For Android projects, build types listed in [enabledBuildTypes] receive the real in-app MCP
 * artifacts, while every other build type (`release`, `staging`, `benchmark`, etc.) automatically
 * receives the corresponding `*-no-op` stubs so `src/main` compiles cleanly with zero MCP server
 * code in release DEX.
 */
abstract class InAppMcpExtension @Inject constructor(objects: ObjectFactory) {

  /**
   * Android build type names (case-insensitive) that receive real `inapp-mcp` artifacts.
   * Defaults to `setOf("debug")`.
   */
  val enabledBuildTypes: SetProperty<String> =
    objects.setProperty(String::class.java).convention(setOf("debug"))

  /**
   * Safety guardrail: prevents accidentally enabling real MCP server artifacts in a `release`
   * build type unless explicitly opted in. Defaults to `false`.
   */
  val allowRelease: Property<Boolean> =
    objects.property(Boolean::class.java).convention(false)

  /**
   * For pure JVM/Kotlin projects (without Android build types), controls whether `implementation`
   * receives the real artifacts (`true`) or `*-no-op` stubs (`false`). Defaults to `true`.
   */
  val jvmEnabled: Property<Boolean> =
    objects.property(Boolean::class.java).convention(true)

  /**
   * Maven groupId for `inapp-mcp` dependencies. Defaults to `io.github.kez-lab`.
   */
  val groupId: Property<String> =
    objects.property(String::class.java).convention(InAppMcpPluginMeta.GROUP)

  /**
   * Version of `inapp-mcp` dependencies. Defaults to the applied plugin version.
   */
  val version: Property<String> =
    objects.property(String::class.java).convention(InAppMcpPluginMeta.VERSION)

  /**
   * Selected `inapp-mcp` modules. When empty, [InAppMcpModule.CORE] is selected automatically.
   */
  val modules: SetProperty<InAppMcpModule> =
    objects.setProperty(InAppMcpModule::class.java).convention(emptySet())

  /** Replaces [enabledBuildTypes] with the specified Android build type names. */
  fun enableForBuildTypes(vararg buildTypes: String) {
    enabledBuildTypes.set(buildTypes.toSet())
  }

  /** Enables `inapp-mcp-core` / `inapp-mcp-core-no-op`. */
  fun core() {
    modules.add(InAppMcpModule.CORE)
  }

  /** Enables `inapp-mcp-okhttp` / `inapp-mcp-okhttp-no-op` (transitively includes `core`). */
  fun okhttp() {
    modules.add(InAppMcpModule.OKHTTP)
  }

  /** Enables `inapp-mcp-retrofit` / `inapp-mcp-retrofit-no-op` (transitively includes `okhttp` & `core`). */
  fun retrofit() {
    modules.add(InAppMcpModule.RETROFIT)
  }

  /** Enables `inapp-mcp-ktor` / `inapp-mcp-ktor-no-op` (transitively includes `core`). */
  fun ktor() {
    modules.add(InAppMcpModule.KTOR)
  }

  /** Enables `inapp-mcp-room` / `inapp-mcp-room-no-op` (transitively includes `core`). */
  fun room() {
    modules.add(InAppMcpModule.ROOM)
  }

  /** Enables `inapp-mcp-prefs` / `inapp-mcp-prefs-no-op` (transitively includes `core`). */
  fun prefs() {
    modules.add(InAppMcpModule.PREFS)
  }

  /** Enables `inapp-mcp-datastore` / `inapp-mcp-datastore-no-op` (transitively includes `core`). */
  fun datastore() {
    modules.add(InAppMcpModule.DATASTORE)
  }

  internal fun resolvedModules(): Set<InAppMcpModule> {
    val selected = modules.get()
    return if (selected.isEmpty()) setOf(InAppMcpModule.CORE) else selected
  }
}
