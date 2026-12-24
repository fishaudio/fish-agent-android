package com.fishaudio.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class VersionTest {
    private val versionFile = File(checkNotNull(System.getProperty("fishAgent.versionFile")))

    private fun declaredVersion(): String? =
        Regex("(?m)^VERSION_NAME=(.+)$").find(versionFile.readText())?.groupValues?.get(1)?.trim()

    /** The dependency on the SDK, as an app's build file and the docs' install snippets write it. */
    private val installed = Regex("\"com\\.fishaudio\\.agent:agent-android-core:([^\"]+)\"")

    private fun file(path: String) = File(versionFile.parentFile, path)

    /** The Gradle build takes the version from gradle.properties; this checks it reached the code. */
    @Test
    fun versionMatchesGradleProperties() {
        val declared = declaredVersion()
        assertNotNull(declared)
        assertEquals(declared, FishAgentSdk.VERSION)
    }

    /**
     * The docs follow main and name the release an app installs twice: in the
     * install snippet, and in the link to the docs as they were for that
     * release. A release that left one of them behind fails here, before
     * anything is published.
     */
    @Test
    fun theDocsNameTheVersionInGradleProperties() {
        val declared = declaredVersion()
        assertNotNull(declared)
        val docsAtTheTag = Regex("/fish-agent-android/blob/([^/]+)/docs/")
        for (path in listOf("README.md", "docs/android.md")) {
            val text = file(path).readText()
            assertEquals("$path, install snippet", listOf(declared), installed.findAll(text).map { it.groupValues[1] }.toList())
            assertEquals("$path, docs at the tag", listOf(declared), docsAtTheTag.findAll(text).map { it.groupValues[1] }.toList())
        }
    }

    /**
     * The example app names the release in its dependency, the line a reader
     * copies. Its build takes the SDK from this repository whatever that line
     * says, so nothing else notices when a release leaves it behind.
     */
    @Test
    fun theExampleDependsOnTheVersionInGradleProperties() {
        val declared = declaredVersion()
        assertNotNull(declared)
        val text = file("example/app/build.gradle.kts").readText()
        assertEquals(listOf(declared), installed.findAll(text).map { it.groupValues[1] }.toList())
    }
}
