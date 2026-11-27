package com.raulshma.kairn.noop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoopModuleSafetyTest {
  @Test fun moduleSourcesAndDependenciesContainNoInstallerIntegration() {
    val moduleDirectory = moduleDirectory()
    val sourceFiles = moduleDirectory.resolve("src").walkTopDown()
      .filter { it.isFile && it.extension.lowercase() in inspectedExtensions }
      .toList()
    val dependencyFiles = moduleDirectory.listFiles().orEmpty()
      .filter { it.isFile && it.extension.lowercase() in inspectedExtensions }
    val inspectedFiles = sourceFiles + dependencyFiles

    assertTrue(sourceFiles.isNotEmpty(), "No module sources were inspected")
    assertTrue(moduleDirectory.resolve("build.gradle.kts") in dependencyFiles, "Build file was not inspected")
    inspectedFiles.forEach { file ->
      val contents = file.readText()
      forbiddenPatterns.forEachIndexed { index, pattern ->
        assertNull(
          pattern.find(contents),
          "Forbidden installer reference #${index + 1} in ${file.path}",
        )
      }
    }
  }

  private fun moduleDirectory(): File =
    generateSequence(File(NoopModuleSafetyTest::class.java.protectionDomain.codeSource.location.toURI())) { it.parentFile }
      .firstOrNull { it.name == "kairn-noop" && it.resolve("build.gradle.kts").isFile }
      ?: error("Could not locate the kairn-noop module directory")

  private companion object {
    val inspectedExtensions = setOf("kt", "kts", "xml", "json", "properties", "toml")
    val forbiddenPatterns = listOf(
      Regex("(?i)package[\\s._-]*installer"),
      Regex("(?i)apk[\\s._-]*(?:update[\\s._-]*)?install(?:er|ation)?"),
      Regex("(?i)action[\\s._-]*install[\\s._-]*package"),
      Regex("(?i)request[\\s._-]*install[\\s._-]*packages"),
      Regex("(?i)android\\.permission[\\s._-]*install[\\s._-]*(?:packages|existing[\\s._-]*packages)"),
      Regex("(?i)can[\\s._-]*request[\\s._-]*package[\\s._-]*installs"),
      Regex("(?i)kairn[\\s.-]*android"),
    )
  }
}
