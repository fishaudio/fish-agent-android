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
        // LiveKit, its build of WebRTC, and the audio switch library it routes audio with.
        val livekit = Regex("""\b(io\.livekit|livekit\.org|com\.twilio)\.""")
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

    /**
     * The phone's audio mode, audio focus and the route of call audio are
     * Android-wide and belong to one owner: the audio session. Android's
     * `AudioManager` is the only way to any of them, so nothing else names it.
     */
    @Test
    fun `only the audio session reaches for the phone's audio`() {
        val sources = File("src/main/kotlin")
        val allowed = File(sources, "com/fishaudio/agent/internal/audio/session")
        assertTrue("run from the core module, ${allowed.absolutePath} is missing", allowed.isDirectory)
        val audioManager = Regex("""\bAudioManager\b""")
        val offending = sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.startsWith(allowed) }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (audioManager.containsMatchIn(line)) "${file.relativeTo(sources)}:${index + 1} ${line.trim()}" else null
                }
            }
            .toList()
        assertEquals(emptyList<String>(), offending)
    }

    /**
     * LiveKit brings an audio handling of its own, which would set the audio
     * mode, ask for focus and route the call beside the audio session. The
     * SDK never turns it on, on any Android version, so nothing names it.
     */
    @Test
    fun `nothing uses LiveKit's handling of the phone's audio`() {
        val sources = File("src/main/kotlin")
        assertTrue("run from the core module, ${sources.absolutePath} is missing", sources.isDirectory)
        val audioHandling = Regex("""\bAudioSwitchHandler\b|\bcom\.twilio\.audioswitch\b""")
        val offending = sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (audioHandling.containsMatchIn(line)) "${file.relativeTo(sources)}:${index + 1} ${line.trim()}" else null
                }
            }
            .toList()
        assertEquals(emptyList<String>(), offending)
    }

    /**
     * The rest of the SDK reaches a transport by the name in a session token,
     * through the registry. Nothing else knows which transports exist, so one
     * can be added or taken out without touching the session or the public API.
     */
    @Test
    fun `only the transport registry names the livekit plugin`() {
        val sources = File("src/main/kotlin")
        val plugin = File(sources, "com/fishaudio/agent/internal/transport/livekit")
        val registry = File(sources, "com/fishaudio/agent/internal/transport/TransportRegistry.kt")
        assertTrue("run from the core module, ${registry.absolutePath} is missing", registry.isFile)
        // Code in another package can only name the plugin's classes through its package.
        val pluginPackage = "com.fishaudio.agent.internal.transport.livekit"
        fun references(file: File): List<String> = file.readLines().mapIndexedNotNull { index, line ->
            if (pluginPackage in line) "${file.relativeTo(sources)}:${index + 1} ${line.trim()}" else null
        }
        val offending = sources.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.startsWith(plugin) && it != registry }
            .flatMap(::references)
            .toList()
        assertEquals(emptyList<String>(), offending)
        assertEquals(
            "the registry names the plugin once, to register it",
            listOf("import $pluginPackage.LiveKitTransportPlugin"),
            references(registry).map { it.substringAfter(' ') },
        )
    }
}
