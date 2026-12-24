package com.fishaudio.agent.internal.session

import com.fishaudio.agent.AgentMode
import com.fishaudio.agent.ClientToolContext
import com.fishaudio.agent.ClientToolHandler
import com.fishaudio.agent.ConversationEvent
import com.fishaudio.agent.ConversationStatus
import com.fishaudio.agent.EndReason
import com.fishaudio.agent.FishAgentErrorCode
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.MessageRole
import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.SessionToken
import com.fishaudio.agent.TranscriptSegment
import com.fishaudio.agent.internal.FakeHttp
import com.fishaudio.agent.internal.FakeTransport
import com.fishaudio.agent.internal.SessionHarness
import com.fishaudio.agent.internal.resolver
import com.fishaudio.agent.internal.transport.DisconnectReasons
import com.fishaudio.agent.internal.transport.TransportConnectionState
import com.fishaudio.agent.internal.util.boolean
import com.fishaudio.agent.internal.util.string
import com.fishaudio.agent.internal.validToken
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behaviour the shared fixtures cannot express: failures while starting,
 * concurrent hangups, and tool replies that cannot be sent. Test names follow
 * packages/client/src/__tests__/agentSession.test.ts where a test there has a
 * counterpart here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentSessionTest {
    private fun toolCall(
        toolName: String,
        callId: String = "call-1",
        expectsResponse: Boolean = true,
        timeoutMs: Long? = null,
    ): JsonObject = buildJsonObject {
        put("type", "client_tool.call")
        put("callId", callId)
        put("toolName", toolName)
        put("params", JsonObject(emptyMap()))
        put("expectsResponse", expectsResponse)
        timeoutMs?.let { put("timeoutMs", it) }
    }

    private suspend fun failure(block: suspend () -> Unit): Throwable? = runCatching { block() }.exceptionOrNull()

    // ---- start ----

    @Test
    fun `connects and reports the session id`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        assertEquals(ConversationStatus.CONNECTED, session.status)
        assertEquals("sess-1", session.sessionId)
        assertEquals(
            listOf(ConversationEvent.StatusChange(ConversationStatus.CONNECTED), ConversationEvent.Connect("sess-1")),
            harness.takeEvents(),
        )
    }

    @Test
    fun `rejects a session token with an unknown transport before connecting`() = runTest {
        val harness = SessionHarness(this)
        val token = SessionToken(transport = "carrier-pigeon", sessionId = "sess-1")
        val error = failure { harness.start(auth = SessionAuth.Token(token)) } as FishAgentException
        assertEquals(FishAgentErrorCode.UNSUPPORTED_TRANSPORT, error.code)
        assertNull("the transport must not be touched", harness.transport.callbacks)
        assertEquals(emptyList<ConversationEvent>(), harness.events)
    }

    @Test
    fun `disconnects a partially connected session and keeps a microphone error`() = runTest {
        val harness = SessionHarness(this)
        harness.transport.connectError = FishAgentException(FishAgentErrorCode.MIC_PERMISSION_DENIED, "denied")
        val error = failure { harness.start() } as FishAgentException
        assertEquals(FishAgentErrorCode.MIC_PERMISSION_DENIED, error.code)
        assertEquals(1, harness.transport.disconnectCalls)
        assertEquals(
            listOf(
                ConversationEvent.StatusChange(ConversationStatus.ENDED),
                ConversationEvent.Disconnect(EndReason.CONNECTION_LOST),
            ),
            harness.events,
        )
    }

    @Test
    fun `wraps any other connect failure as connection_failed`() = runTest {
        val harness = SessionHarness(this)
        val cause = IOException("ice failed")
        harness.transport.connectError = cause
        val error = failure { harness.start() } as FishAgentException
        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, error.code)
        assertSame(cause, error.cause)
    }

    @Test
    fun `a start without the microphone begins muted and tells the transport`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start(SessionOptions { microphone = false })
        assertTrue(session.micMuted)
        assertFalse(harness.transport.connectOptions!!.microphone)
    }

    @Test
    fun `a public agent start creates the session over HTTP`() = runTest {
        val http = FakeHttp()
        val transport = FakeTransport()
        val session = AgentSession.start(
            SessionAuth.AgentId("agent-1"),
            SessionOptions(),
            SessionDependencies({ transport }, resolver(http), backgroundScope) {},
        )
        assertEquals("sess-http", session.sessionId)
        assertEquals("https://api.fish.audio/v1/agent/sessions", http.requests.single().url)
    }

    @Test
    fun `a connection restored while connecting reads CONNECTED only once connect returns`() = runTest {
        val harness = SessionHarness(this)
        harness.transport.connectGate = CompletableDeferred()
        val start = async { harness.start(agentReady = false) }
        runCurrent()
        harness.transport.state(TransportConnectionState.RECONNECTING)
        harness.transport.state(TransportConnectionState.CONNECTED)
        assertEquals(
            "still joining: nothing reads CONNECTED before connect returns",
            listOf(
                ConversationEvent.StatusChange(ConversationStatus.RECONNECTING),
                ConversationEvent.StatusChange(ConversationStatus.CONNECTING),
            ),
            harness.takeEvents(),
        )

        harness.transport.connectGate!!.complete(Unit)
        val session = start.await()
        assertEquals(ConversationStatus.CONNECTED, session.status)
        assertEquals(
            listOf(ConversationEvent.StatusChange(ConversationStatus.CONNECTED), ConversationEvent.Connect("sess-1")),
            harness.takeEvents(),
        )
    }

    @Test
    fun `a start that returns while reconnecting reports the connection and waits for the agent once it is back`() = runTest {
        val harness = SessionHarness(this)
        harness.transport.connectGate = CompletableDeferred()
        val start = async { harness.start(agentReady = false) }
        runCurrent()
        harness.transport.state(TransportConnectionState.RECONNECTING)
        harness.transport.connectGate!!.complete(Unit)
        val session = start.await()
        assertEquals(ConversationStatus.RECONNECTING, session.status)
        assertFalse(harness.events.any { it is ConversationEvent.Connect })

        harness.transport.state(TransportConnectionState.CONNECTED)
        assertEquals(ConversationStatus.CONNECTED, session.status)
        assertEquals(1, harness.events.count { it is ConversationEvent.Connect })

        // The agent never shows up: the call does not wait for it forever.
        advanceTimeBy(AGENT_JOIN_TIMEOUT_MS + 1)
        assertEquals(ConversationStatus.ENDED, session.status)
        assertEquals(EndReason.CONNECTION_LOST, session.endReason)
    }

    // ---- ending ----

    @Test
    fun `concurrent end calls share one hangup`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.disconnectGate = CompletableDeferred()
        val first = async { session.end() }
        val second = async { session.end() }
        runCurrent()
        assertEquals(1, harness.transport.disconnectCalls)
        assertEquals(ConversationStatus.CONNECTED, session.status)
        harness.transport.disconnectGate!!.complete(Unit)
        first.await()
        second.await()
        assertEquals(1, harness.transport.disconnectCalls)
        assertEquals(EndReason.USER_HANGUP, session.endReason)
        assertEquals(1, harness.events.count { it is ConversationEvent.Disconnect })
    }

    @Test
    fun `end after the session ended does nothing`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        session.end()
        assertEquals(0, harness.transport.disconnectCalls)
        assertEquals(EndReason.AGENT_HANGUP, session.endReason)
    }

    @Test
    fun `a failed teardown can be retried`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.disconnectError = IOException("still closing")
        assertTrue(failure { session.end() } is IOException)
        assertEquals(ConversationStatus.CONNECTED, session.status)
        harness.transport.disconnectError = null
        session.end()
        assertEquals(EndReason.USER_HANGUP, session.endReason)
        assertEquals(2, harness.transport.disconnectCalls)
    }

    @Test
    fun `hangs up even when the hangup message cannot be sent`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.sendFailures = 1
        session.end()
        assertEquals(EndReason.USER_HANGUP, session.endReason)
        assertEquals(1, harness.transport.disconnectCalls)
    }

    @Test
    fun `a hangup does not wait for a goodbye that cannot be sent yet`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.sendGate = CompletableDeferred()
        val hangup = async { session.end() }
        advanceTimeBy(HANGUP_SEND_TIMEOUT_MS + 1)
        assertTrue(hangup.isCompleted)
        assertEquals(EndReason.USER_HANGUP, session.endReason)
        assertEquals(1, harness.transport.disconnectCalls)
    }

    @Test
    fun `a transcript handed out earlier does not change`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.transcription("s1", MessageRole.USER, "Hel", false)
        val before = session.getTranscript()
        harness.transport.transcription("s1", MessageRole.USER, "Hello", true)
        harness.transport.transcription("s2", MessageRole.AGENT, "Hi", true)
        assertEquals(listOf("Hel"), before.map { it.text })
        assertEquals(listOf("Hello", "Hi"), session.getTranscript().map { it.text })
    }

    // ---- microphone ----

    @Test
    fun `rolls the muted state back when the microphone cannot be toggled`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.micError = IOException("no device")
        val error = failure { session.setMicMuted(true) } as FishAgentException
        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, error.code)
        assertFalse(session.micMuted)

        harness.transport.micError = null
        session.setMicMuted(true)
        assertTrue(session.micMuted)
        assertFalse(harness.transport.micEnabled)
    }

    // ---- sending ----

    @Test
    fun `reports a message that could not be sent as an error event`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.takeEvents()
        harness.transport.sendFailures = 1
        session.interrupt()
        harness.settle()
        val error = (harness.takeEvents().single() as ConversationEvent.Error).error
        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, error.code)
        assertEquals(ConversationStatus.CONNECTED, session.status)
    }

    @Test
    fun `a listener that throws does not break the session`() = runTest {
        val transport = FakeTransport()
        var calls = 0
        val session = AgentSession.start(
            SessionAuth.Token(validToken()),
            SessionOptions(),
            SessionDependencies({ transport }, resolver(), backgroundScope) {
                calls += 1
                throw IllegalStateException("listener bug")
            },
        )
        transport.state(TransportConnectionState.RECONNECTING)
        assertEquals(ConversationStatus.RECONNECTING, session.status)
        assertTrue(calls >= 3)
    }

    // ---- mode ----

    @Test
    fun `an agent that stops thinking without a reply goes back to listening`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.takeEvents()

        harness.transport.agentState("thinking")
        harness.transport.agentState("listening")
        assertEquals(AgentMode.LISTENING, session.mode)
        assertEquals(
            listOf(ConversationEvent.ModeChange(AgentMode.THINKING), ConversationEvent.ModeChange(AgentMode.LISTENING)),
            harness.takeEvents(),
        )

        // With a reply, the states run ahead of the audio: the transcript ends the thinking.
        harness.transport.agentState("thinking")
        harness.transport.agentState("speaking")
        harness.transport.agentState("listening")
        assertEquals(AgentMode.THINKING, session.mode)
        harness.transport.transcription("SG_1", MessageRole.AGENT, "Sure", isFinal = false)
        assertEquals(AgentMode.SPEAKING, session.mode)
    }

    // ---- transcript ----

    @Test
    fun `keeps the transcript in conversation order and refines segments in place`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.transcription("SG_1", MessageRole.AGENT, "Hi", isFinal = false)
        harness.transport.transcription("SG_2", MessageRole.USER, "where", isFinal = false)
        session.sendUserMessage("typed")
        harness.transport.transcription("SG_1", MessageRole.AGENT, "Hi there", isFinal = true)
        harness.transport.transcription("SG_2", MessageRole.USER, "where is it", isFinal = true)
        assertEquals(
            listOf(
                TranscriptSegment("SG_1", MessageRole.AGENT, "Hi there", true),
                TranscriptSegment("SG_2", MessageRole.USER, "where is it", true),
                TranscriptSegment("typed_1", MessageRole.USER, "typed", true),
            ),
            session.getTranscript(),
        )
    }

    @Test
    fun `the same segment id from both sides stays two segments`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        harness.transport.transcription("SG_1", MessageRole.AGENT, "agent text", isFinal = true)
        harness.transport.transcription("SG_1", MessageRole.USER, "user text", isFinal = true)
        assertEquals(listOf(MessageRole.AGENT, MessageRole.USER), session.getTranscript().map { it.role })
    }

    // ---- client tools ----

    @Test
    fun `supports late registration via registerClientTool`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        session.registerClientTool("late") { _, _ -> "ok" }
        harness.transport.agent(toolCall("late"))
        harness.settle()
        assertEquals("ok", harness.toolResults().single().string("result"))
    }

    // ---- the fallback tool ----

    @Test
    fun `the fallback answers a tool that is not registered and is told its name`() = runTest {
        val harness = SessionHarness(this)
        val seen = ArrayList<ClientToolContext>()
        val params = ArrayList<Map<String, Any?>>()
        harness.start(
            SessionOptions {
                fallbackClientTool = ClientToolHandler { arguments, context ->
                    params.add(arguments)
                    seen.add(context)
                    mapOf("handledBy" to "fallback")
                }
            },
        )
        harness.takeEvents()
        harness.transport.agent(
            buildJsonObject {
                put("type", "client_tool.call")
                put("callId", "call-7")
                put("toolName", "decided_at_run_time")
                put("params", buildJsonObject { put("city", "Tokyo") })
                put("expectsResponse", true)
            },
        )
        harness.settle()
        assertEquals("decided_at_run_time", seen.single().toolName)
        assertEquals("call-7", seen.single().callId)
        assertEquals(listOf(mapOf("city" to "Tokyo")), params)
        val reply = harness.toolResults().single()
        assertEquals("call-7", reply.string("callId"))
        assertNull(reply.boolean("isError"))
        assertEquals("fallback", (reply["result"] as JsonObject).string("handledBy"))
        assertEquals("nothing is reported as an error", emptyList<ConversationEvent>(), harness.takeEvents())
    }

    @Test
    fun `a registered tool wins over the fallback`() = runTest {
        val harness = SessionHarness(this)
        var fallbackCalls = 0
        harness.start(
            SessionOptions {
                clientTools = mapOf("known" to ClientToolHandler { _, _ -> "registered" })
                fallbackClientTool = ClientToolHandler { _, _ ->
                    fallbackCalls += 1
                    "fallback"
                }
            },
        )
        harness.transport.agent(toolCall("known"))
        harness.transport.agent(toolCall("other", callId = "call-2"))
        harness.settle()
        assertEquals(listOf("registered", "fallback"), harness.toolResults().map { it.string("result") })
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun `a fallback that throws reports a failure like any tool`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { fallbackClientTool = ClientToolHandler { _, _ -> error("no such feature") } })
        harness.takeEvents()
        harness.transport.agent(toolCall("anything"))
        harness.settle()
        val reply = harness.toolResults().single()
        assertEquals(true, reply.boolean("isError"))
        assertTrue(reply.string("result"), "no such feature" in reply.string("result")!!)
        val error = (harness.takeEvents().single() as ConversationEvent.Error).error
        assertEquals(FishAgentErrorCode.TOOL_FAILED, error.code)
        assertTrue(error.message, "\"anything\"" in error.message!!)
    }

    @Test
    fun `a fallback that takes too long times out like any tool`() = runTest {
        val harness = SessionHarness(this)
        var cancelled = false
        harness.start(
            SessionOptions {
                clientToolTimeout = 3.seconds
                fallbackClientTool = ClientToolHandler { _, _ ->
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
            },
        )
        harness.takeEvents()
        // The agent names no timeout, so the configured one applies.
        harness.transport.agent(toolCall("slow_one"))
        advanceTimeBy(2_900)
        harness.settle()
        assertEquals(emptyList<JsonObject>(), harness.toolResults())
        advanceTimeBy(200)
        harness.settle()
        assertEquals(true, harness.toolResults().single().boolean("isError"))
        assertEquals(
            FishAgentErrorCode.TOOL_TIMEOUT,
            (harness.takeEvents().single() as ConversationEvent.Error).error.code,
        )
        assertTrue("the fallback is cancelled at the deadline", cancelled)
    }

    @Test
    fun `a fallback that returns null sends no result value, and one that is too large is replaced by an error`() = runTest {
        val harness = SessionHarness(this)
        harness.start(
            SessionOptions {
                fallbackClientTool = ClientToolHandler { _, context ->
                    if (context.toolName == "big") "x".repeat(70_000) else null
                }
            },
        )
        harness.takeEvents()
        harness.transport.agent(toolCall("quiet"))
        harness.settle()
        val quiet = harness.toolResults().single()
        assertFalse("result" in quiet)
        assertNull(quiet.boolean("isError"))

        harness.transport.agent(toolCall("big", callId = "call-2"))
        harness.settle()
        val big = harness.toolResults().last()
        assertEquals(true, big.boolean("isError"))
        assertTrue(big.string("result"), big.string("result")!!.startsWith("Client tool result is too large"))
        assertEquals(
            FishAgentErrorCode.TOOL_FAILED,
            (harness.takeEvents().single() as ConversationEvent.Error).error.code,
        )
    }

    @Test
    fun `without a fallback a tool that is not registered fails`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { clientTools = mapOf("known" to ClientToolHandler { _, _ -> "ok" }) })
        harness.takeEvents()
        harness.transport.agent(toolCall("missing"))
        harness.settle()
        val reply = harness.toolResults().single()
        assertEquals(true, reply.boolean("isError"))
        assertEquals("Tool is not registered", reply.string("result"))
        val error = (harness.takeEvents().single() as ConversationEvent.Error).error
        assertEquals(FishAgentErrorCode.TOOL_FAILED, error.code)
        assertEquals("Client tool \"missing\" is not registered", error.message)
    }

    @Test
    fun `the fallback can be set and removed during a call`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start()
        session.setFallbackClientTool { _, _ -> "fallback" }
        harness.transport.agent(toolCall("anything"))
        harness.settle()
        assertEquals("fallback", harness.toolResults().single().string("result"))

        session.setFallbackClientTool(null)
        harness.transport.agent(toolCall("anything", callId = "call-2"))
        harness.settle()
        assertEquals("Tool is not registered", harness.toolResults().last().string("result"))
    }

    @Test
    fun `tool events are reported for a call the fallback answers`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { fallbackClientTool = ClientToolHandler { _, _ -> "done" } })
        harness.takeEvents()
        fun toolEvent(type: String, extra: Pair<String, String>) = buildJsonObject {
            put("type", type)
            put("callId", "call-1")
            put("toolName", "decided_at_run_time")
            put("source", "client")
            put(extra.first, extra.second)
        }
        harness.transport.agent(toolEvent("tool.started", "input" to "{}"))
        harness.transport.agent(toolCall("decided_at_run_time"))
        harness.settle()
        harness.transport.agent(toolEvent("tool.completed", "output" to "done"))
        val events = harness.takeEvents()
        assertEquals("decided_at_run_time", (events[0] as ConversationEvent.ToolCallStarted).toolName)
        assertEquals("done", (events[1] as ConversationEvent.ToolCallCompleted).output)
        assertEquals(2, events.size)
        assertEquals("done", harness.toolResults().single().string("result"))
    }

    // ---- removing a tool ----

    @Test
    fun `a tool removed while its call is running still answers, and the next call goes to the fallback`() = runTest {
        val harness = SessionHarness(this)
        val gate = CompletableDeferred<Unit>()
        val session = harness.start(
            SessionOptions {
                clientTools = mapOf(
                    "lookup" to ClientToolHandler { _, _ ->
                        gate.await()
                        "from the tool"
                    },
                )
                fallbackClientTool = ClientToolHandler { _, _ -> "from the fallback" }
            },
        )
        harness.transport.agent(toolCall("lookup"))
        harness.settle()
        session.unregisterClientTool("lookup")

        harness.transport.agent(toolCall("lookup", callId = "call-2"))
        harness.settle()
        assertEquals("the second call does not wait for the first", listOf("call-2"), harness.toolResults().map { it.string("callId") })
        assertEquals("from the fallback", harness.toolResults().single().string("result"))

        gate.complete(Unit)
        harness.settle()
        val first = harness.toolResults().last()
        assertEquals("call-1", first.string("callId"))
        assertEquals("from the tool", first.string("result"))
    }

    @Test
    fun `a removed tool fails as not registered when there is no fallback`() = runTest {
        val harness = SessionHarness(this)
        val session = harness.start(SessionOptions { clientTools = mapOf("lookup" to ClientToolHandler { _, _ -> "ok" }) })
        harness.takeEvents()
        session.unregisterClientTool("lookup")
        session.unregisterClientTool("never_registered")
        harness.transport.agent(toolCall("lookup"))
        harness.settle()
        assertEquals("Tool is not registered", harness.toolResults().single().string("result"))
        assertEquals(
            FishAgentErrorCode.TOOL_FAILED,
            (harness.takeEvents().single() as ConversationEvent.Error).error.code,
        )

        // Registering it again brings it back.
        session.registerClientTool("lookup") { _, _ -> "back" }
        harness.transport.agent(toolCall("lookup", callId = "call-2"))
        harness.settle()
        assertEquals("back", harness.toolResults().last().string("result"))
    }

    @Test
    fun `answers at the deadline even when the handler ignores cancellation`() = runTest {
        val harness = SessionHarness(this)
        harness.start(
            SessionOptions {
                clientTools = mapOf(
                    "stubborn" to ClientToolHandler { _, _ ->
                        withContext(NonCancellable) { delay(60_000) }
                        "too late"
                    },
                )
            },
        )
        harness.takeEvents()
        harness.transport.agent(toolCall("stubborn", timeoutMs = 2_000))
        advanceTimeBy(1_800)
        harness.settle()
        val reply = harness.toolResults().single()
        assertEquals(true, reply.boolean("isError"))
        assertEquals(
            FishAgentErrorCode.TOOL_TIMEOUT,
            (harness.takeEvents().single() as ConversationEvent.Error).error.code,
        )
        // The handler finishing later must not send a second reply.
        advanceTimeBy(120_000)
        harness.settle()
        assertEquals(1, harness.toolResults().size)
    }

    @Test
    fun `a handler's own cancellation is a tool failure, not the end of the dispatch`() = runTest {
        val harness = SessionHarness(this)
        harness.start(
            SessionOptions {
                clientTools = mapOf(
                    "gives_up" to ClientToolHandler { _, _ -> kotlinx.coroutines.withTimeout(100) { awaitCancellation() } },
                )
            },
        )
        harness.takeEvents()
        harness.transport.agent(toolCall("gives_up"))
        advanceTimeBy(200)
        harness.settle()
        assertEquals(true, harness.toolResults().single().boolean("isError"))
        assertEquals(
            FishAgentErrorCode.TOOL_FAILED,
            (harness.takeEvents().single() as ConversationEvent.Error).error.code,
        )
    }

    @Test
    fun `replaces a result that is not JSON with an error result`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { clientTools = mapOf("bad" to ClientToolHandler { _, _ -> Any() }) })
        harness.takeEvents()
        harness.transport.agent(toolCall("bad"))
        harness.settle()
        assertEquals(true, harness.toolResults().single().boolean("isError"))
        assertEquals(
            FishAgentErrorCode.TOOL_FAILED,
            (harness.takeEvents().single() as ConversationEvent.Error).error.code,
        )
    }

    @Test
    fun `trades a result that could not be delivered for an error result`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { clientTools = mapOf("tool" to ClientToolHandler { _, _ -> "value" }) })
        harness.takeEvents()
        harness.transport.sendFailures = 1
        harness.transport.agent(toolCall("tool"))
        harness.settle()
        val reply = harness.toolResults().single()
        assertEquals(true, reply.boolean("isError"))
        assertTrue(reply.string("result")!!.startsWith("Client tool result could not be delivered"))
        assertEquals(1, harness.takeEvents().size)
    }

    @Test
    fun `does not loop when the error result cannot be delivered either`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { clientTools = mapOf("tool" to ClientToolHandler { _, _ -> "value" }) })
        harness.takeEvents()
        harness.transport.sendFailures = 5
        harness.transport.agent(toolCall("tool"))
        harness.settle()
        assertEquals(emptyList<JsonObject>(), harness.toolResults())
        assertEquals(2, harness.takeEvents().size)
        assertEquals(3, harness.transport.sendFailures)
    }

    @Test
    fun `stops a running tool when the session ends and sends nothing for it`() = runTest {
        val harness = SessionHarness(this)
        var cancelled = false
        harness.start(
            SessionOptions {
                clientTools = mapOf(
                    "slow" to ClientToolHandler { _, _ ->
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled = true
                        }
                    },
                )
            },
        )
        harness.transport.agent(toolCall("slow"))
        harness.settle()
        harness.transport.state(TransportConnectionState.DISCONNECTED)
        advanceTimeBy(60_000)
        harness.settle()
        assertTrue(cancelled)
        assertEquals(emptyList<JsonObject>(), harness.toolResults())
    }

    @Test
    fun `a session being hung up runs no client tool and sends no tool result`() = runTest {
        val harness = SessionHarness(this)
        val ran = ArrayList<String>()
        val reply = CompletableDeferred<Unit>()
        val session = harness.start(
            SessionOptions {
                clientTools = mapOf(
                    "slow" to ClientToolHandler { _, _ ->
                        reply.await()
                        "late"
                    },
                    "quick" to ClientToolHandler { _, _ ->
                        ran.add("quick")
                        "now"
                    },
                )
            },
        )
        harness.transport.agent(toolCall("slow", callId = "call-slow"))
        harness.settle()
        // Leaving the room takes a while.
        harness.transport.disconnectGate = CompletableDeferred()
        val ending = async { session.end() }
        harness.settle()

        harness.transport.agent(toolCall("quick", callId = "call-quick"))
        reply.complete(Unit)
        harness.settle()
        assertEquals(emptyList<String>(), ran)
        assertEquals(emptyList<JsonObject>(), harness.toolResults())
        harness.transport.disconnectGate!!.complete(Unit)
        ending.await()
    }

    @Test
    fun `a tool call without a call id is dropped`() = runTest {
        val harness = SessionHarness(this)
        harness.start(SessionOptions { clientTools = mapOf("tool" to ClientToolHandler { _, _ -> "value" }) })
        harness.takeEvents()
        harness.transport.agent(
            buildJsonObject {
                put("type", "client_tool.call")
                put("toolName", "tool")
                put("expectsResponse", true)
            },
        )
        harness.settle()
        assertEquals(emptyList<JsonObject>(), harness.transport.sent)
        assertEquals(emptyList<ConversationEvent>(), harness.takeEvents())
    }
}
