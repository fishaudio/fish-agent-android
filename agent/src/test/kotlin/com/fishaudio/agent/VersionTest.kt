package com.fishaudio.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class VersionTest {
    /** The Gradle build takes the version from gradle.properties; this checks it reached the code. */
    @Test
    fun versionMatchesGradleProperties() {
        val properties = File(checkNotNull(System.getProperty("fishAgent.versionFile"))).readText()
        val declared = Regex("(?m)^VERSION_NAME=(.+)$").find(properties)?.groupValues?.get(1)?.trim()
        assertNotNull(declared)
        assertEquals(declared, FishAgentSdk.VERSION)
    }
}
