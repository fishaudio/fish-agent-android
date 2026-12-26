package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.ObjectStreamClass
import kotlin.time.Duration.Companion.seconds

/** How an app builds and compares the SDK's public types. */
@OptIn(ExperimentalFishAgentApi::class)
class PublicTypesTest {
    @Test
    fun `options without a block have the documented defaults`() {
        val options = SessionOptions()
        assertNull(options.origin)
        assertTrue(options.microphone)
        assertEquals(15.seconds, options.clientToolTimeout)
        assertTrue(options.clientTools.isEmpty())
        assertNull(options.fallbackClientTool)

        val conversationOptions = ConversationOptions()
        assertEquals(AudioOutputRoute.AUTO, conversationOptions.audioOutput)
        assertEquals(CallNotification(), conversationOptions.callNotification)
        assertEquals("Call in progress", conversationOptions.callNotification?.title)
        assertEquals(EchoCancellationMode.AUTO, conversationOptions.echoCancellation)
        assertFalse(conversationOptions.mutedSpeechDetection)
        assertTrue(conversationOptions.holdOnAudioFocusLoss)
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
            fallbackClientTool = tool
            clientToolTimeout = 5.seconds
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
        assertSame(tool, options.toBuilder().build().fallbackClientTool)
        assertNotEquals(options, options.toBuilder().apply { fallbackClientTool = null }.build())
        assertTrue(options.toString(), "fallbackClientTool=set" in options.toString())

        val conversationOptions = ConversationOptions {
            audioOutput = AudioOutputRoute.EARPIECE
            callNotification = CallNotification { title = "Support"; text = "Tap to return"; smallIcon = 7; channelName = "Calls" }
        }
        assertEquals(conversationOptions, conversationOptions.toBuilder().build())
        assertEquals(conversationOptions.callNotification, conversationOptions.callNotification?.toBuilder()?.build())
        assertNotEquals(conversationOptions, ConversationOptions())

        val software = ConversationOptions { echoCancellation = EchoCancellationMode.SOFTWARE }
        assertEquals(EchoCancellationMode.SOFTWARE, software.toBuilder().build().echoCancellation)
        assertEquals(software, software.toBuilder().build())
        assertEquals(software.hashCode(), software.toBuilder().build().hashCode())
        assertNotEquals(software, ConversationOptions())
        assertTrue(software.toString(), "echoCancellation=software" in software.toString())

        val talkingOver = ConversationOptions { holdOnAudioFocusLoss = false }
        assertFalse(talkingOver.toBuilder().build().holdOnAudioFocusLoss)
        assertEquals(talkingOver, talkingOver.toBuilder().build())
        assertEquals(talkingOver.hashCode(), talkingOver.toBuilder().build().hashCode())
        assertNotEquals(talkingOver, ConversationOptions())
        assertTrue(talkingOver.toString(), "holdOnAudioFocusLoss=false" in talkingOver.toString())

        val detecting = ConversationOptions { mutedSpeechDetection = true }
        assertTrue(detecting.toBuilder().build().mutedSpeechDetection)
        assertEquals(detecting, detecting.toBuilder().build())
        assertEquals(detecting.hashCode(), detecting.toBuilder().build().hashCode())
        assertNotEquals(detecting, ConversationOptions())
        assertTrue(detecting.toString(), "mutedSpeechDetection=true" in detecting.toString())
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
        assertEquals(ConversationEvent.MutedSpeech(0.25f), ConversationEvent.MutedSpeech(0.25f))
        assertNotEquals(ConversationEvent.MutedSpeech(0.25f), ConversationEvent.MutedSpeech(0.5f))
        assertEquals(ConversationEvent.MutedSpeech(0.25f).hashCode(), ConversationEvent.MutedSpeech(0.25f).hashCode())
        assertEquals("MutedSpeech(level=0.25)", ConversationEvent.MutedSpeech(0.25f).toString())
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

    @Test
    fun `end reasons, error codes, stages, tool sources and audio routes compare by value and print it`() {
        assertEquals("user_hangup", EndReason.USER_HANGUP.value)
        assertEquals("user_hangup", EndReason.USER_HANGUP.toString())
        assertEquals(EndReason.USER_HANGUP, EndReason.announced("user_hangup"))
        assertNotEquals(EndReason.USER_HANGUP, EndReason.AGENT_HANGUP)
        assertEquals(EndReason.USER_HANGUP.hashCode(), EndReason.announced("user_hangup").hashCode())

        assertEquals("mic_permission_denied", FishAgentErrorCode.MIC_PERMISSION_DENIED.value)
        assertEquals("mic_permission_denied", FishAgentErrorCode.MIC_PERMISSION_DENIED.toString())
        assertNotEquals(FishAgentErrorCode.TOOL_FAILED, FishAgentErrorCode.TOOL_TIMEOUT)

        assertEquals(FishAgentErrorStage.LLM, FishAgentErrorStage.fromWire("llm"))
        assertEquals("llm", FishAgentErrorStage.LLM.toString())

        assertEquals(ToolCallSource.CLIENT, ToolCallSource("client"))
        assertEquals("client", ToolCallSource.CLIENT.toString())

        assertEquals("speaker", AudioOutputRoute.SPEAKER.value)
        assertEquals("speaker", AudioOutputRoute.SPEAKER.toString())
        assertNotEquals(AudioOutputRoute.SPEAKER, AudioOutputRoute.EARPIECE)
        assertEquals("wired_headset", AudioOutputRoute.WIRED_HEADSET.value)
        assertEquals("bluetooth", AudioOutputRoute.BLUETOOTH.value)

        assertEquals("auto", EchoCancellationMode.AUTO.value)
        assertEquals("software", EchoCancellationMode.SOFTWARE.toString())
        assertNotEquals(EchoCancellationMode.AUTO, EchoCancellationMode.SOFTWARE)
    }

    /** What `Intent.putExtra` and `Bundle.putSerializable` do with them. */
    @Test
    fun `the value types and the exception survive Java serialization`() {
        val failure = FishAgentException(
            FishAgentErrorCode.PROVIDER_ERROR,
            "An upstream provider failed",
            stage = FishAgentErrorStage.TTS,
            recovered = true,
        )
        val read = serializedCopy(failure)
        assertEquals(FishAgentErrorCode.PROVIDER_ERROR, read.code)
        assertEquals(FishAgentErrorStage.TTS, read.stage)
        assertEquals(true, read.recovered)
        assertEquals("An upstream provider failed", read.message)

        assertEquals(EndReason.AGENT_HANGUP, serializedCopy(EndReason.AGENT_HANGUP))
        assertEquals(ToolCallSource.WEBHOOK, serializedCopy(ToolCallSource.WEBHOOK))
        assertEquals(ToolCallSource("newer"), serializedCopy(ToolCallSource("newer")))
        assertEquals(AudioOutputRoute.EARPIECE, serializedCopy(AudioOutputRoute.EARPIECE))
        assertEquals(EchoCancellationMode.SOFTWARE, serializedCopy(EchoCancellationMode.SOFTWARE))
    }

    /**
     * Without a fixed `serialVersionUID`, Java computes one from the class's
     * members, static fields included. Every new constant would then make
     * data written by the previous version unreadable.
     */
    @Test
    fun `the value types fix their serialVersionUID`() {
        val types = listOf(
            EndReason::class, FishAgentErrorCode::class, FishAgentErrorStage::class, ToolCallSource::class, AudioOutputRoute::class,
            EchoCancellationMode::class,
        )
        for (type in types) {
            assertEquals(type.simpleName, 1L, ObjectStreamClass.lookup(type.java).serialVersionUID)
        }
    }

    private fun <T : Any> serializedCopy(value: T): T {
        val bytes = ByteArrayOutputStream().also { ObjectOutputStream(it).use { out -> out.writeObject(value) } }.toByteArray()
        @Suppress("UNCHECKED_CAST")
        return ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() } as T
    }

    @Test
    fun `a value the SDK does not know is not turned into an end reason or a stage`() {
        assertNull(EndReason.announced("made_up"))
        assertNull(EndReason.announced(null))
        // Worked out by the SDK, never taken from the runtime.
        assertNull(EndReason.announced("connection_lost"))
        assertNull(FishAgentErrorStage.fromWire("made_up"))
        assertNull(FishAgentErrorStage.fromWire(null))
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

    /**
     * A block function is a public top-level function, so the name of its
     * file is in the API as the facade class `XxxKt`. With one type per file,
     * a type can move later without renaming a class that apps link against.
     */
    @Test
    fun `a facade class holds only the block function of the type it is named after`() {
        val facades = ArrayList<String>()
        val offending = ArrayList<String>()
        var facade: String? = null
        for (line in File("api/core.api").readLines()) {
            val opened = Regex("""^public final class [\w/]+/(\w+)Kt \{$""").find(line)
            when {
                opened != null -> facade = opened.groupValues[1].also(facades::add)
                line == "}" -> facade = null
                facade != null -> {
                    val function = Regex("""fun ([\w$]+) \(""").find(line)?.groupValues?.get(1)
                    if (function != facade && function != "$facade\$default") offending.add("${facade}Kt holds ${line.trim()}")
                }
            }
        }
        assertTrue("found no facade class in api/core.api", facades.isNotEmpty())
        assertEquals(emptyList<String>(), offending)
    }
}
