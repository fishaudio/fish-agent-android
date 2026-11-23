package com.fishaudio.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** How an app builds and compares the SDK's public types. */
class PublicTypesTest {
    @Test
    fun `options without a block have the documented defaults`() {
        val options = SessionOptions()
        assertNull(options.origin)
        assertTrue(options.microphone)
        assertEquals(15_000L, options.clientToolTimeoutMs)
        assertTrue(options.clientTools.isEmpty())

        val mobile = MobileOptions()
        assertEquals(AudioOutputRoute.AUTO, mobile.audioOutput)
        assertEquals(CallNotification(), mobile.callNotification)
        assertEquals("Call in progress", mobile.callNotification?.title)
    }

    @Test
    fun `a block sets values and nested options`() {
        val options = SessionOptions {
            language = "ja"
            microphone = false
            overrides = SessionOverrides { voiceId = "voice-1" }
            context = SessionContext { currentTime = false }
        }
        assertEquals("ja", options.language)
        assertFalse(options.microphone)
        assertEquals("voice-1", options.overrides?.voiceId)
        assertEquals(false, options.context?.currentTime)
    }

    @Test
    fun `the builder works without the block syntax`() {
        val builder = SessionOptions.Builder()
        builder.origin = "https://www.example.com"
        assertEquals("https://www.example.com", builder.build().origin)
    }

    @Test
    fun `toBuilder starts from every value`() {
        val tool = ClientToolHandler { _, _ -> null }
        val options = SessionOptions {
            origin = "https://www.example.com"
            serverUrl = "https://api.example.com"
            language = "ja"
            timezone = "Asia/Tokyo"
            context = SessionContext { currentTime = true }
            overrides = SessionOverrides {
                firstMessage = "Hello"
                firstMessagePrompt = "Greet"
                systemPrompt = "Be brief"
                voiceId = "voice-1"
                language = "en"
                asrModel = "model-1"
            }
            dynamicVariables = mapOf("name" to "Ada")
            endUserId = "user-1"
            metadata = mapOf("plan" to "pro")
            toolEvents = false
            clientTools = mapOf("tool" to tool)
            clientToolTimeoutMs = 5_000
            microphone = false
        }
        assertEquals(options, options.toBuilder().build())
        assertEquals(options.hashCode(), options.toBuilder().build().hashCode())
        assertEquals(options.overrides, options.overrides?.toBuilder()?.build())
        assertEquals(options.context, options.context?.toBuilder()?.build())

        val changed = options.toBuilder().apply { language = "fr" }.build()
        assertEquals("fr", changed.language)
        assertEquals("user-1", changed.endUserId)
        assertNotEquals(options, changed)

        val mobile = MobileOptions {
            audioOutput = AudioOutputRoute.EARPIECE
            callNotification = CallNotification { title = "Support"; text = "Tap to return"; smallIcon = 7; channelName = "Calls" }
        }
        assertEquals(mobile, mobile.toBuilder().build())
        assertEquals(mobile.callNotification, mobile.callNotification?.toBuilder()?.build())
        assertNotEquals(mobile, MobileOptions())
    }

    @Test
    fun `built options do not follow later changes to the builder or its maps`() {
        val variables = mutableMapOf<String, Any>("name" to "Ada")
        val builder = SessionOptions.Builder()
        builder.dynamicVariables = variables
        val options = builder.build()

        variables["name"] = "Grace"
        builder.language = "ja"

        assertEquals(mapOf("name" to "Ada"), options.dynamicVariables)
        assertNull(options.language)
    }

    @Test
    fun `events and messages compare by value and print their fields`() {
        assertEquals(ConversationEvent.Connect("s1"), ConversationEvent.Connect("s1"))
        assertNotEquals(ConversationEvent.Connect("s1"), ConversationEvent.Connect("s2"))
        assertEquals(ConversationEvent.Connect("s1").hashCode(), ConversationEvent.Connect("s1").hashCode())
        val response: ConversationEvent = ConversationEvent.AgentResponse("seg", "hi")
        val transcript: ConversationEvent = ConversationEvent.UserTranscript("seg", "hi", true)
        assertFalse(response == transcript)
        assertEquals(
            ChatMessage("k", MessageRole.AGENT, "hi", true),
            ChatMessage("k", MessageRole.AGENT, "hi", true),
        )
        assertNotEquals(
            ChatMessage("k", MessageRole.AGENT, "hi", true),
            ChatMessage("k", MessageRole.AGENT, "hi", false),
        )
        assertEquals(
            "ToolCallFailed(callId=c1, toolName=lookup, source=client, error=boom, httpStatus=null)",
            ConversationEvent.ToolCallFailed("c1", "lookup", ToolCallSource.CLIENT, "boom", null).toString(),
        )
    }

    /**
     * A data class puts `copy` and `componentN` in the API, and both change
     * shape whenever a property is added, which breaks apps built against the
     * older version. Public types are plain classes instead.
     */
    @Test
    fun `the public API has no data class members`() {
        val api = File("api/core.api")
        assertTrue("run from the core module: ${api.absolutePath} is missing", api.isFile)
        val offending = api.readLines().filter { Regex("""fun (copy|component\d+) """).containsMatchIn(it) }
        assertEquals(emptyList<String>(), offending)
    }
}
