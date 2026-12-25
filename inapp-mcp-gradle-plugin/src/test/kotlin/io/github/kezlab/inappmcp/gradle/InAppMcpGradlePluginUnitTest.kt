package io.github.kezlab.inappmcp.gradle

import org.gradle.api.GradleException
import org.gradle.api.ProjectConfigurationException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class InAppMcpGradlePluginUnitTest {

  @Test
  fun validateBuildTypesBlocksReleaseByDefault() {
    try {
      InAppMcpGradlePlugin.validateBuildTypes(listOf("debug", "release"), allowRelease = false)
      fail("Expected GradleException for release buildType")
    } catch (expected: GradleException) {
      assertTrue(expected.message!!.contains("refuses to wire real server artifacts"))
    }
  }

  @Test
  fun validateBuildTypesBlocksReleaseCaseInsensitively() {
    try {
      InAppMcpGradlePlugin.validateBuildTypes(listOf("Release"), allowRelease = false)
      fail("Expected GradleException for Release buildType")
    } catch (expected: GradleException) {
      assertTrue(expected.message!!.contains("allowRelease"))
    }
  }

  @Test
  fun validateBuildTypesAllowsReleaseWhenExplicitlyOptedIn() {
    InAppMcpGradlePlugin.validateBuildTypes(listOf("debug", "release"), allowRelease = true)
  }

  @Test
  fun jvmProjectDefaultsToCoreRealDependency() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("java-library")
    project.pluginManager.apply("io.github.kez-lab.inapp-mcp")

    (project as org.gradle.api.internal.project.ProjectInternal).evaluate()

    val coords = project.configurations.getByName("implementation").dependencies
      .map { "${it.group}:${it.name}:${it.version}" }
    assertEquals(
      listOf("${InAppMcpPluginMeta.GROUP}:inapp-mcp-core:${InAppMcpPluginMeta.VERSION}"),
      coords,
    )
  }

  @Test
  fun jvmProjectRespectsJvmEnabledFalseAndMultipleModules() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("java-library")
    project.pluginManager.apply("io.github.kez-lab.inapp-mcp")
    project.extensions.configure(InAppMcpExtension::class.java) { ext ->
      ext.jvmEnabled.set(false)
      ext.retrofit()
      ext.ktor()
      ext.datastore()
      ext.version.set("0.2.0")
    }

    (project as org.gradle.api.internal.project.ProjectInternal).evaluate()

    val coords = project.configurations.getByName("implementation").dependencies
      .map { "${it.group}:${it.name}:${it.version}" }
      .toSet()
    assertEquals(
      setOf(
        "io.github.kez-lab:inapp-mcp-retrofit-no-op:0.2.0",
        "io.github.kez-lab:inapp-mcp-ktor-no-op:0.2.0",
        "io.github.kez-lab:inapp-mcp-datastore-no-op:0.2.0",
      ),
      coords,
    )
  }

  @Test
  fun jvmProjectRejectsAndroidOnlyModules() {
    val project = ProjectBuilder.builder().build()
    project.pluginManager.apply("java-library")
    project.pluginManager.apply("io.github.kez-lab.inapp-mcp")
    project.extensions.configure(InAppMcpExtension::class.java) { ext ->
      ext.room()
    }

    try {
      (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
      fail("Expected failure when selecting room() on pure JVM project")
    } catch (expected: ProjectConfigurationException) {
      assertTrue(expected.cause!!.message!!.contains("require an Android project"))
    }
  }
}
