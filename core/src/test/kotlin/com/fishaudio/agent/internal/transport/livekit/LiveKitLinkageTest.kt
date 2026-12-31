package com.fishaudio.agent.internal.transport.livekit

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The SDK's classes are compiled against one LiveKit, and an app can run
 * them with a newer one. This checks them against the LiveKit the tests run
 * with: the one they were compiled against, or with
 * `-PlivekitRuntimeVersion=…` any other.
 */
class LiveKitLinkageTest {
    private val linkage = Linkage(classBytes = ::onTheClasspath, inLibrary = ::isLiveKit)

    @Test
    fun `the LiveKit on the classpath has everything the SDK's classes use`() {
        val problems = sdkClasses().flatMap { linkage.problems(it) }.distinct()
        assertTrue(
            "LiveKit ${liveKitVersion()} does not fit the SDK's classes. An app with it would fail at each of these:\n" +
                problems.joinToString("\n") { "  $it" },
            problems.isEmpty(),
        )
    }

    /**
     * The build says which LiveKit the tests run with. If its setting stopped
     * reaching the classpath, every test here would pass against the LiveKit
     * the SDK was compiled with and say nothing about the other one.
     */
    @Test
    fun `the LiveKit on the classpath is the one the build asked for`() {
        assertEquals(System.getProperty("fishAgent.livekit"), liveKitVersion())
    }

    /** The check passes for classes that use nothing, so this makes sure it was given the ones that do. */
    @Test
    fun `the classes that were checked are the ones that use LiveKit`() {
        val used = sdkClasses().flatMapTo(HashSet()) { linkage.libraryClassesUsedBy(it) }
        val expected = listOf("io/livekit/android/room/Room", "io/livekit/android/events/RoomEvent", "livekit/org/webrtc/AudioTrackSink")
        assertTrue("of $expected, the SDK's classes use only ${used.sorted()}", used.containsAll(expected))
    }

    /** LiveKit, the messages it sends, its build of WebRTC, and the audio switch library it routes audio with. */
    private fun isLiveKit(name: String): Boolean = listOf("io/livekit/", "livekit/", "com/twilio/audioswitch/").any(name::startsWith)

    private fun onTheClasspath(name: String): ByteArray? = javaClass.classLoader!!.getResourceAsStream("$name.class")?.use { it.readBytes() }

    /** Every class the SDK's sources compile to: the folder, or the jar, that holds the LiveKit transport. */
    private fun sdkClasses(): List<ByteArray> {
        val location = File(LiveKitTransportPlugin::class.java.protectionDomain.codeSource.location.toURI())
        val classes = if (location.isDirectory) {
            location.walkTopDown().filter { it.extension == "class" }.map { it.readBytes() }.toList()
        } else {
            ZipFile(location).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.map { zip.getInputStream(it).readBytes() }.toList()
            }
        }
        check(classes.isNotEmpty()) { "no classes in $location" }
        return classes
    }

    /** The version LiveKit gives itself. Read when the test runs: the compiler would copy the one it compiled against. */
    private fun liveKitVersion(): String = Class.forName("io.livekit.android.BuildConfig").getField("VERSION_NAME").get(null) as String
}
