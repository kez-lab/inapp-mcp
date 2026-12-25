package io.github.kezlab.inappmcp.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class InAppMcpGradlePluginFunctionalTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  private fun writeAndroidTestProject(
    inAppMcpBlock: String,
    extraBuildTypes: String = """
      create("qa") {
        initWith(getByName("debug"))
      }
      create("staging") {
        initWith(getByName("release"))
      }
    """.trimIndent(),
  ): File {
    val dir = tempFolder.newFolder()
    copySdkDirIfPresent(dir)

    File(dir, "settings.gradle.kts").writeText(
      """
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
      rootProject.name = "test-android-app"
      """.trimIndent(),
    )

    File(dir, "build.gradle.kts").writeText(
      """
      plugins {
        id("com.android.application") version "9.0.1"
        id("io.github.kez-lab.inapp-mcp")
      }

      android {
        namespace = "com.example.inappmcptest"
        compileSdk = 36
        defaultConfig {
          applicationId = "com.example.inappmcptest"
          minSdk = 24
          targetSdk = 36
          versionCode = 1
          versionName = "1.0"
        }
        buildTypes {
          $extraBuildTypes
        }
      }

      inAppMcp {
        $inAppMcpBlock
      }

      tasks.register("printWiredDeps") {
        doLast {
          listOf("debugImplementation", "releaseImplementation", "qaImplementation", "stagingImplementation")
            .forEach { cfgName ->
              val cfg = configurations.findByName(cfgName)
              if (cfg != null) {
                val deps = cfg.dependencies.map { "${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}" }.sorted()
                println("WIRED[${'$'}cfgName]=${'$'}{deps.joinToString(",")}")
              }
            }
        }
      }
      """.trimIndent(),
    )

    return dir
  }

  private fun copySdkDirIfPresent(targetDir: File) {
    val rootLocalProps = File("../local.properties")
    if (rootLocalProps.exists()) {
      val props = Properties().apply { rootLocalProps.inputStream().use(::load) }
      val sdkDir = props.getProperty("sdk.dir")
      if (!sdkDir.isNullOrBlank()) {
        File(targetDir, "local.properties").writeText("sdk.dir=$sdkDir\n")
      }
    }
  }

  @Test
  fun androidProjectWiresRealForDebugAndNoOpForReleaseAndCustomBuildTypes() {
    val projectDir = writeAndroidTestProject(
      inAppMcpBlock = """
        retrofit()
        room()
        prefs()
        datastore()
      """.trimIndent(),
    )

    val result = GradleRunner.create()
      .withProjectDir(projectDir)
      .withPluginClasspath()
      .withArguments("printWiredDeps", "--stacktrace")
      .build()

    assertEquals(TaskOutcome.SUCCESS, result.task(":printWiredDeps")?.outcome)
    val ver = InAppMcpPluginMeta.VERSION
    val out = result.output

    assertTrue(
      out,
      out.contains(
        "WIRED[debugImplementation]=io.github.kez-lab:inapp-mcp-datastore:$ver,io.github.kez-lab:inapp-mcp-prefs:$ver,io.github.kez-lab:inapp-mcp-retrofit:$ver,io.github.kez-lab:inapp-mcp-room:$ver",
      ),
    )
    assertTrue(
      out,
      out.contains(
        "WIRED[releaseImplementation]=io.github.kez-lab:inapp-mcp-datastore-no-op:$ver,io.github.kez-lab:inapp-mcp-prefs-no-op:$ver,io.github.kez-lab:inapp-mcp-retrofit-no-op:$ver,io.github.kez-lab:inapp-mcp-room-no-op:$ver",
      ),
    )
    assertTrue(
      out,
      out.contains(
        "WIRED[qaImplementation]=io.github.kez-lab:inapp-mcp-datastore-no-op:$ver,io.github.kez-lab:inapp-mcp-prefs-no-op:$ver,io.github.kez-lab:inapp-mcp-retrofit-no-op:$ver,io.github.kez-lab:inapp-mcp-room-no-op:$ver",
      ),
    )
    assertTrue(
      out,
      out.contains(
        "WIRED[stagingImplementation]=io.github.kez-lab:inapp-mcp-datastore-no-op:$ver,io.github.kez-lab:inapp-mcp-prefs-no-op:$ver,io.github.kez-lab:inapp-mcp-retrofit-no-op:$ver,io.github.kez-lab:inapp-mcp-room-no-op:$ver",
      ),
    )
  }

  @Test
  fun androidProjectSupportsCustomEnabledBuildTypes() {
    val projectDir = writeAndroidTestProject(
      inAppMcpBlock = """
        enableForBuildTypes("debug", "qa")
        okhttp()
        ktor()
      """.trimIndent(),
    )

    val result = GradleRunner.create()
      .withProjectDir(projectDir)
      .withPluginClasspath()
      .withArguments("printWiredDeps", "--stacktrace")
      .build()

    assertEquals(TaskOutcome.SUCCESS, result.task(":printWiredDeps")?.outcome)
    val ver = InAppMcpPluginMeta.VERSION
    val out = result.output

    assertTrue(
      out,
      out.contains(
        "WIRED[debugImplementation]=io.github.kez-lab:inapp-mcp-ktor:$ver,io.github.kez-lab:inapp-mcp-okhttp:$ver",
      ),
    )
    assertTrue(
      out,
      out.contains(
        "WIRED[qaImplementation]=io.github.kez-lab:inapp-mcp-ktor:$ver,io.github.kez-lab:inapp-mcp-okhttp:$ver",
      ),
    )
    assertTrue(
      out,
      out.contains(
        "WIRED[releaseImplementation]=io.github.kez-lab:inapp-mcp-ktor-no-op:$ver,io.github.kez-lab:inapp-mcp-okhttp-no-op:$ver",
      ),
    )
    assertTrue(
      out,
      out.contains(
        "WIRED[stagingImplementation]=io.github.kez-lab:inapp-mcp-ktor-no-op:$ver,io.github.kez-lab:inapp-mcp-okhttp-no-op:$ver",
      ),
    )
  }

  @Test
  fun androidProjectFailsWhenReleaseBuildTypeIsAccidentallyEnabled() {
    val projectDir = writeAndroidTestProject(
      inAppMcpBlock = """
        enableForBuildTypes("debug", "release")
        retrofit()
      """.trimIndent(),
    )

    val result = GradleRunner.create()
      .withProjectDir(projectDir)
      .withPluginClasspath()
      .withArguments("printWiredDeps")
      .buildAndFail()

    assertTrue(
      result.output,
      result.output.contains("refuses to wire real server artifacts into the 'release' buildType"),
    )
  }

  @Test
  fun androidLibraryModuleWiresDebugRealAndReleaseNoOp() {
    val dir = tempFolder.newFolder()
    copySdkDirIfPresent(dir)

    File(dir, "settings.gradle.kts").writeText(
      """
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
      rootProject.name = "test-android-lib"
      """.trimIndent(),
    )

    File(dir, "build.gradle.kts").writeText(
      """
      plugins {
        id("com.android.library") version "9.0.1"
        id("io.github.kez-lab.inapp-mcp")
      }

      android {
        namespace = "com.example.inappmcplib"
        compileSdk = 36
        defaultConfig {
          minSdk = 24
        }
      }

      inAppMcp {
        core()
      }

      tasks.register("printWiredDeps") {
        doLast {
          listOf("debugImplementation", "releaseImplementation").forEach { cfgName ->
            val deps = configurations.getByName(cfgName).dependencies
              .map { "${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}" }
              .sorted()
            println("WIRED[${'$'}cfgName]=${'$'}{deps.joinToString(",")}")
          }
        }
      }
      """.trimIndent(),
    )

    val result = GradleRunner.create()
      .withProjectDir(dir)
      .withPluginClasspath()
      .withArguments("printWiredDeps", "--stacktrace")
      .build()

    assertEquals(TaskOutcome.SUCCESS, result.task(":printWiredDeps")?.outcome)
    val ver = InAppMcpPluginMeta.VERSION
    assertTrue(
      result.output,
      result.output.contains("WIRED[debugImplementation]=io.github.kez-lab:inapp-mcp-core:$ver"),
    )
    assertTrue(
      result.output,
      result.output.contains("WIRED[releaseImplementation]=io.github.kez-lab:inapp-mcp-core-no-op:$ver"),
    )
  }
}
