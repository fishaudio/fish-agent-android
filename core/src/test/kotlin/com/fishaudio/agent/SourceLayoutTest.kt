package com.fishaudio.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where code is allowed to be. */
class SourceLayoutTest {
    /**
     * LiveKit stays behind the transport. The rest of the SDK, the public API
     * above all, compiles without it, so an app can move to a newer LiveKit
     * and another transport can be added beside this one.
     */
    @Test
    fun `only the livekit transport package refers to LiveKit`() {
        val sources = File("src/main/kotlin")
        val allowed = File(sources, "com/fishaudio/agent/internal/transport/livekit")
        assertTrue("run from the core module, ${allowed.absolutePath} is missing", allowed.isDirectory)
        // LiveKit and the audio switch library it routes audio with.
        val livekit = Regex("""\b(io\.livekit|com\.twilio)\.""")
        val offending = sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.startsWith(allowed) }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (livekit.containsMatchIn(line)) "${file.relativeTo(sources)}:${index + 1} ${line.trim()}" else null
                }
            }
            .toList()
        assertEquals(emptyList<String>(), offending)
    }
}
