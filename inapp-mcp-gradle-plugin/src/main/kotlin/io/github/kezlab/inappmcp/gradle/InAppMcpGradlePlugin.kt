package io.github.kezlab.inappmcp.gradle

import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Gradle plugin (`io.github.kez-lab.inapp-mcp`) that eliminates boilerplate `debugImplementation` /
 * `releaseImplementation` `*-no-op` pairing and prevents custom buildTypes (`staging`, `qa`, etc.)
 * from breaking compilation.
 *
 * Interacts with Android Gradle Plugin extensions purely via Gradle's extension registry so it
 * remains classloader-isolated and compatible across AGP 7.x, 8.x, and 9.x with zero AGP runtime
 * dependencies.
 */
class InAppMcpGradlePlugin : Plugin<Project> {

  override fun apply(project: Project) {
    val extension = project.extensions.create(EXTENSION_NAME, InAppMcpExtension::class.java)
    var androidConfigured = false

    project.pluginManager.withPlugin("com.android.base") {
      androidConfigured = true
      configureAndroid(project, extension)
    }

    project.afterEvaluate {
      if (!androidConfigured) {
        configureJvm(project, extension)
      }
    }
  }

  private fun configureAndroid(project: Project, extension: InAppMcpExtension) {
    val androidComponents = project.extensions.findByName("androidComponents")
    if (androidComponents != null && registerFinalizeDsl(androidComponents) { dsl ->
        wireAndroidBuildTypes(project, extension, extractBuildTypeNames(dsl))
      }
    ) {
      return
    }

    // Fallback for older AGP versions without androidComponents.finalizeDsl
    project.afterEvaluate {
      val androidExtension = project.extensions.findByName("android")
        ?: throw GradleException(
          "inapp-mcp Gradle plugin detected com.android.base, but neither 'androidComponents' nor 'android' extension was found.",
        )
      wireAndroidBuildTypes(project, extension, extractBuildTypeNames(androidExtension))
    }
  }

  private fun registerFinalizeDsl(androidComponents: Any, callback: (Any) -> Unit): Boolean {
    val clazz = androidComponents.javaClass
    val actionMethod = clazz.methods.firstOrNull {
      it.name == "finalizeDsl" &&
        it.parameterCount == 1 &&
        Action::class.java.isAssignableFrom(it.parameterTypes[0])
    }
    if (actionMethod != null) {
      actionMethod.invoke(androidComponents, Action<Any> { dsl -> callback(dsl) })
      return true
    }

    val functionMethod = clazz.methods.firstOrNull {
      it.name == "finalizeDsl" &&
        it.parameterCount == 1 &&
        Function1::class.java.isAssignableFrom(it.parameterTypes[0])
    }
    if (functionMethod != null) {
      val fn: (Any) -> Unit = { dsl -> callback(dsl) }
      functionMethod.invoke(androidComponents, fn)
      return true
    }

    return false
  }

  private fun wireAndroidBuildTypes(
    project: Project,
    extension: InAppMcpExtension,
    existingBuildTypeNames: Set<String>,
  ) {
    val enabledBuildTypes = extension.enabledBuildTypes.get()
      .map { it.trim() }
      .filter { it.isNotEmpty() }
    val allowRelease = extension.allowRelease.get()

    validateBuildTypes(enabledBuildTypes, allowRelease)

    val groupId = extension.groupId.get().trim()
    val version = extension.version.get().trim()
    val modules = extension.resolvedModules()

    val unknownBuildTypes = enabledBuildTypes.filter { enabled ->
      existingBuildTypeNames.none { it.equals(enabled, ignoreCase = true) }
    }
    if (unknownBuildTypes.isNotEmpty()) {
      project.logger.warn(
        "[inapp-mcp] enabledBuildTypes contains buildType(s) not declared in android.buildTypes: {} (available: {})",
        unknownBuildTypes,
        existingBuildTypeNames,
      )
    }

    existingBuildTypeNames.forEach { buildTypeName ->
      val isEnabled = enabledBuildTypes.any { it.equals(buildTypeName, ignoreCase = true) }
      val configurationName = "${buildTypeName}Implementation"
      wireDependencies(
        project = project,
        configurationName = configurationName,
        groupId = groupId,
        version = version,
        modules = modules,
        real = isEnabled,
      )
    }
  }

  private fun extractBuildTypeNames(dslExtension: Any?): Set<String> {
    val nonNullExtension = dslExtension
      ?: throw GradleException("Android DSL extension was null during finalizeDsl.")
    val container = nonNullExtension.javaClass.getMethod("getBuildTypes").invoke(nonNullExtension)
      as? NamedDomainObjectContainer<*>
      ?: throw GradleException("Unable to inspect android.buildTypes on ${nonNullExtension.javaClass.name}")
    return container.names.toSet()
  }

  private fun configureJvm(project: Project, extension: InAppMcpExtension) {
    val hasJvmPlugin = project.plugins.hasPlugin("java") ||
      project.plugins.hasPlugin("java-library") ||
      project.plugins.hasPlugin("org.jetbrains.kotlin.jvm")
    if (!hasJvmPlugin) {
      throw GradleException(
        "inapp-mcp Gradle plugin must be applied alongside an Android (com.android.application / com.android.library) or JVM/Kotlin plugin.",
      )
    }

    val modules = extension.resolvedModules()
    val androidOnly = modules.filter { it == InAppMcpModule.ROOM || it == InAppMcpModule.PREFS }
    if (androidOnly.isNotEmpty()) {
      throw GradleException(
        "inapp-mcp modules ${androidOnly.map { it.debugArtifactId }} require an Android project, not a pure JVM project.",
      )
    }

    wireDependencies(
      project = project,
      configurationName = "implementation",
      groupId = extension.groupId.get().trim(),
      version = extension.version.get().trim(),
      modules = modules,
      real = extension.jvmEnabled.get(),
    )
  }

  private fun wireDependencies(
    project: Project,
    configurationName: String,
    groupId: String,
    version: String,
    modules: Set<InAppMcpModule>,
    real: Boolean,
  ) {
    if (project.configurations.findByName(configurationName) == null) {
      project.logger.warn(
        "[inapp-mcp] Configuration '{}' does not exist; skipping dependency wiring.",
        configurationName,
      )
      return
    }
    modules.forEach { module ->
      val artifactId = if (real) module.debugArtifactId else module.noOpArtifactId
      val notation = "$groupId:$artifactId:$version"
      project.dependencies.add(configurationName, notation)
    }
  }

  internal companion object {
    const val EXTENSION_NAME: String = "inAppMcp"

    fun validateBuildTypes(enabledBuildTypes: Collection<String>, allowRelease: Boolean) {
      val includesRelease = enabledBuildTypes.any { it.equals("release", ignoreCase = true) }
      if (includesRelease && !allowRelease) {
        throw GradleException(
          "inapp-mcp refuses to wire real server artifacts into the 'release' buildType by default. " +
            "Remove 'release' from inAppMcp.enabledBuildTypes, or explicitly set inAppMcp { allowRelease.set(true) } if you really intend this.",
        )
      }
    }
  }
}
