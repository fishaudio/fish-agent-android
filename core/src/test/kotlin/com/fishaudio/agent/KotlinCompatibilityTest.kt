package com.fishaudio.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What an app's Kotlin compiler has to read to use the SDK: the SDK's own
 * classes and the standard library its POM brings. The docs promise that
 * Kotlin 2.1 is enough. A Kotlin compiler reads the classes of its own
 * language version and of the next one, so both have to stay at 2.2.
 *
 * The build sets both. These tests fail when a change to the build, an
 * upgrade of the Android Gradle Plugin for one, moves either.
 */
class KotlinCompatibilityTest {
    /** The Kotlin metadata version of the classes the SDK publishes, as the compiler wrote it into them. */
    @Test
    fun theSdksClassesAreWrittenForKotlin22() {
        val published = listOf(Conversation::class.java, SessionOptions::class.java, ConversationEvent::class.java)
        for (type in published) {
            val metadata = type.getAnnotation(Metadata::class.java)
            assertEquals("${type.simpleName}, Kotlin metadata version", listOf(2, 2, 0), metadata.metadataVersion.toList())
        }
    }

    @Test
    fun thePomNamesTheStandardLibraryOfKotlin22() {
        val pom = File(checkNotNull(System.getProperty("fishAgent.pom"))).readText()
        val dependency = Regex(
            "<groupId>org\\.jetbrains\\.kotlin</groupId>\\s*<artifactId>([^<]+)</artifactId>\\s*<version>([^<]+)</version>",
        )
        val kotlinLibraries = dependency.findAll(pom).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(listOf("kotlin-stdlib" to "2.2.10"), kotlinLibraries)
        assertTrue("the POM is the SDK's", "<artifactId>agent-android-core</artifactId>" in pom)
    }
}
