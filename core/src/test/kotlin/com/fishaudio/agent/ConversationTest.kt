package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import com.fishaudio.agent.internal.FakeCallAudio
import com.fishaudio.agent.internal.FakeCallAudioSession
import com.fishaudio.agent.internal.FakeHttp
import com.fishaudio.agent.internal.FakeTransport
import com.fishaudio.agent.internal.FakeTransportPlugin
import com.fishaudio.agent.internal.audio.session.CallAudioSession
import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.platform.ConversationEnvironment
import com.fishaudio.agent.internal.resolver
import com.fishaudio.agent.internal.transport.CaptureOptions
import com.fishaudio.agent.internal.transport.DisconnectReasons
import com.fishaudio.agent.internal.transport.TransportConnectionState
import com.fishaudio.agent.internal.transport.TransportRegistry
import com.fishaudio.agent.internal.util.string
import com.fishaudio.agent.internal.validToken
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The device, faked: permission, call service, and a plugin that makes one [FakeTransport] per call. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FakeEnvironment(
    testScope: TestScope,
    http: FakeHttp = FakeHttp(),
    private val plugin: FakeTransportPlugin = FakeTransportPlugin(),
    /** Where the conversation works, when not where the test runs. */
    dispatcher: CoroutineDispatcher? = null,
) : ConversationEnvironment {
    override val scope: CoroutineScope =
        testScope.backgroundScope + SupervisorJob(testScope.backgroundScope.coroutineContext.job) +
            (dispatcher ?: EmptyCoroutineContext)
    override val transportRegistry = TransportRegistry(listOf(plugin))
    override val tokens = resolver(http, transportRegistry)

    var microphoneGranted = true
    var serviceStarts = 0
    var serviceStops = 0
    val serviceRunning: Boolean get() = serviceStarts > serviceStops
    var serviceRefused = false
    val notifications = ArrayList<CallNotification>()

    /** One per call, in order. Set [nextTransport] to prepare the next call's transport before it starts. */
    val transports: List<FakeTransport> get() = plugin.transports
    var nextTransport: FakeTransport by plugin::nextTransport
    val captures: List<CaptureOptions> get() = plugin.captures

    /** The audio of each call, in order. Empty when [offersAudio] is off. */
    val audios: List<FakeCallAudio> get() = plugin.audios
    var offersAudio: Boolean by plugin::offersAudio
    val audio: FakeCallAudio get() = audios.last()

    val transport: FakeTransport get() = transports.last()

    /** One per call that set the phone up, in order. */
    val audioSessions = ArrayList<FakeCallAudioSession>()

    override fun audioSession(): CallAudioSession = FakeCallAudioSession().also(audioSessions::add)

    override fun hasMicrophonePermission(): Boolean = microphoneGranted

    override fun startCallService(notification: CallNotification): Boolean {
        if (serviceRefused) return false
        serviceStarts += 1
        notifications.add(notification)
        return true
    }

    override fun stopCallService() {
        serviceStops += 1
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationTest {
    private val auth = SessionAuth.Token(validToken())

    @After
    fun releaseTheCallSlot() = CallSlot.clearForTests()

    private fun TestScope.conversation(
        environment: FakeEnvironment = FakeEnvironment(this),
        defaults: SessionOptions = SessionOptions(),
        options: ConversationOptions = ConversationOptions(),
    ): Pair<Conversation, FakeEnvironment> = Conversation(defaults, options, environment) to environment

    /** The agent joins and announces it is ready. */
    private fun TestScope.agentReady(transport: FakeTransport) {
        transport.agentState("initializing")
        transport.ready()
        runCurrent()
    }

    private suspend fun failure(block: suspend () -> Unit): Throwable? = runCatching { block() }.exceptionOrNull()

    // ---- starting ----

    @Test
    fun `starts a call and mirrors its state`() = runTest {
        val (conversation, environment) = conversation()
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertNull(conversation.sessionId)

        val id = conversation.startSession(auth)

        assertEquals("sess-1", id)
        assertEquals("sess-1", conversation.sessionId)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertEquals(AgentMode.LISTENING, conversation.mode.value)
        assertFalse(conversation.micMuted.value)
        assertFalse(conversation.isSpeaking)
        assertEquals(1, environment.transports.size)
        assertTrue(environment.serviceRunning)
        assertEquals(listOf(CallNotification()), environment.notifications)
    }

    @Test
    fun `a second start while one is on its way joins it`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val first = async { conversation.startSession(auth) }
        val second = async { conversation.startSession(auth) }
        runCurrent()
        assertEquals(ConversationStatus.CONNECTING, conversation.status.value)
        environment.transport.connectGate!!.complete(Unit)
        assertEquals("sess-1", first.await())
        assertEquals("sess-1", second.await())
        assertEquals(1, environment.transports.size)
        assertEquals(1, environment.serviceStarts)
    }

    @Test
    fun `a start during a live call returns that call`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        assertEquals("sess-1", conversation.startSession(auth))
        assertEquals(1, environment.transports.size)
    }

    @Test
    fun `a failed start goes back to idle and releases everything`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectError = IOException("ice failed")
        val error = failure { conversation.startSession(auth) } as FishAgentException
        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, error.code)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertNull(conversation.endReason.value)
        assertFalse(environment.serviceRunning)

        // Nothing is left held: the next start works, here or in another conversation.
        val (other, _) = conversation()
        assertEquals("sess-1", other.startSession(auth))
    }

    @Test
    fun `a failed session request creates no transport`() = runTest {
        val environment = FakeEnvironment(this, FakeHttp(status = 402, body = """{"message":"Out of credit"}"""))
        val (conversation, _) = conversation(environment)
        val error = failure { conversation.startSession(SessionAuth.AgentId("agent-1")) } as FishAgentException
        assertEquals(FishAgentErrorCode.INSUFFICIENT_CREDIT, error.code)
        assertEquals(0, environment.transports.size)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertFalse(environment.serviceRunning)
    }

    @Test
    fun `without the microphone permission the start fails before anything is created`() = runTest {
        val http = FakeHttp()
        val environment = FakeEnvironment(this, http)
        environment.microphoneGranted = false
        val (conversation, _) = conversation(environment)
        val error = failure { conversation.startSession(SessionAuth.AgentId("agent-1")) } as FishAgentException
        assertEquals(FishAgentErrorCode.MIC_PERMISSION_DENIED, error.code)
        assertEquals("no server session may be created", 0, http.requests.size)
        assertEquals(0, environment.transports.size)
        assertEquals(0, environment.serviceStarts)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
    }

    @Test
    fun `per-call options adjust the defaults`() = runTest {
        val (conversation, environment) = conversation(defaults = SessionOptions { microphone = true })
        conversation.startSession(auth) { microphone = false }
        assertFalse(environment.transport.connectOptions!!.microphone)
        assertTrue(conversation.micMuted.value)
    }

    // ---- the call service and the microphone ----

    @Test
    fun `a call without the microphone runs no service until the first unmute`() = runTest {
        val environment = FakeEnvironment(this)
        environment.microphoneGranted = false
        val (conversation, _) = conversation(environment, defaults = SessionOptions { microphone = false })
        // No permission needed for a call that does not capture.
        conversation.startSession(auth)
        assertEquals(0, environment.serviceStarts)
        assertTrue(conversation.micMuted.value)

        val denied = failure { conversation.setMicMuted(false) } as FishAgentException
        assertEquals(FishAgentErrorCode.MIC_PERMISSION_DENIED, denied.code)
        assertTrue(conversation.micMuted.value)
        assertEquals(0, environment.serviceStarts)

        environment.microphoneGranted = true
        conversation.setMicMuted(false)
        assertFalse(conversation.micMuted.value)
        assertTrue(environment.transport.micEnabled)
        assertEquals(1, environment.serviceStarts)

        // Muting and unmuting again does not start it twice.
        conversation.setMicMuted(true)
        conversation.setMicMuted(false)
        assertEquals(1, environment.serviceStarts)
    }

    @Test
    fun `no service runs when the call notification is turned off`() = runTest {
        val (conversation, environment) = conversation(options = ConversationOptions { callNotification = null })
        conversation.startSession(auth)
        assertEquals(0, environment.serviceStarts)
        conversation.endSession()
        assertEquals(0, environment.serviceStops)
    }

    @Test
    fun `a refused call service does not stop the call`() = runTest {
        val environment = FakeEnvironment(this)
        environment.serviceRefused = true
        val (conversation, _) = conversation(environment)
        conversation.startSession(auth)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        conversation.endSession()
        assertEquals("a service that never started is not stopped", 0, environment.serviceStops)
    }

    @Test
    fun `the custom notification reaches the service`() = runTest {
        val notification = CallNotification { title = "Talking to support"; text = "Tap to return" }
        val (conversation, environment) = conversation(options = ConversationOptions { callNotification = notification })
        conversation.startSession(auth)
        assertEquals(listOf(notification), environment.notifications)
    }

    @Test
    fun `mute does nothing without a call`() = runTest {
        val (conversation, _) = conversation()
        conversation.setMicMuted(true)
        assertFalse(conversation.micMuted.value)
    }

    // ---- ending ----

    @Test
    fun `hanging up ends the call and releases the service`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        conversation.endSession()
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertEquals(EndReason.USER_HANGUP, conversation.endReason.value)
        assertFalse(environment.serviceRunning)
        assertEquals(1, environment.transport.disconnectCalls)
        // Again does nothing.
        conversation.endSession()
        assertEquals(1, environment.transport.disconnectCalls)
        assertEquals(1, environment.serviceStops)
    }

    @Test
    fun `a call ended by the other side releases the service too`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertEquals(EndReason.AGENT_HANGUP, conversation.endReason.value)
        assertFalse(environment.serviceRunning)
        assertEquals("sess-1", conversation.sessionId)
    }

    @Test
    fun `hanging up during a start stops it where it is`() = runTest {
        val (conversation, environment) = conversation()
        // Never completed: the connect is still on its way when the user hangs up.
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        val hangup = async { conversation.endSession() }
        runCurrent()

        assertTrue("the hangup does not wait for the connect", hangup.isCompleted)
        assertTrue(failure { start.await() } is ConversationStartCancelledException)
        assertEquals("the half-made connection is closed", 1, environment.transport.disconnectCalls)
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertNull(conversation.sessionId)
        assertFalse(environment.serviceRunning)
    }

    @Test
    fun `a start right after hanging up on a start gets a connection of its own`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val first = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        val firstTransport = environment.transport
        launch { conversation.endSession() }
        // Not awaited: the user taps call again at once.
        val second = async { conversation.startSession(auth) }

        assertEquals("sess-1", second.await())
        assertTrue(failure { first.await() } is ConversationStartCancelledException)
        assertEquals(2, environment.transports.size)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertTrue("the new call holds the service", environment.serviceRunning)
        assertEquals(1, firstTransport.disconnectCalls)
    }

    @Test
    fun `hanging up on a start that waits for the one before leaves the call slot free`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val first = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        // Hang up, call again and hang up again, all before the first start has let go.
        launch { conversation.endSession() }
        val second = async(SupervisorJob()) { conversation.startSession(auth) }
        launch { conversation.endSession() }
        runCurrent()

        assertTrue(failure { first.await() } is ConversationStartCancelledException)
        assertTrue(failure { second.await() } is ConversationStartCancelledException)
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertFalse(environment.serviceRunning)
        val (other, _) = conversation()
        assertEquals("another conversation can call", "sess-1", other.startSession(auth))
        other.endSession()
        assertEquals("and so can this one", "sess-1", conversation.startSession(auth))
    }

    @Test
    fun `a cancelled caller stops waiting but the call still starts`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val caller = launch { conversation.startSession(auth) }
        runCurrent()
        caller.cancelAndJoin()
        assertEquals(ConversationStatus.CONNECTING, conversation.status.value)
        environment.transport.connectGate!!.complete(Unit)
        runCurrent()
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertEquals("sess-1", conversation.sessionId)
    }

    @Test
    fun `close ends the call and the conversation cannot start again`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        conversation.close()
        runCurrent()
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertFalse(environment.serviceRunning)
        assertTrue(failure { conversation.startSession(auth) } is IllegalStateException)
    }

    @Test
    fun `the agent goes back to listening when the call ends`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { seen.add(it) } }
        runCurrent()
        conversation.startSession(auth)
        agentReady(environment.transport)
        environment.transport.transcription("SG_1", MessageRole.AGENT, "Let me", isFinal = false)
        assertTrue(conversation.isSpeaking)
        runCurrent()
        seen.clear()

        conversation.endSession()
        runCurrent()

        assertEquals(AgentMode.LISTENING, conversation.mode.value)
        assertFalse(conversation.isSpeaking)
        assertEquals(
            "the mode changes before the call shows as ended",
            listOf(
                ConversationEvent.ModeChange(AgentMode.LISTENING),
                ConversationEvent.StatusChange(ConversationStatus.ENDED),
            ),
            seen.filter { it is ConversationEvent.ModeChange || it is ConversationEvent.StatusChange },
        )
    }

    @Test
    fun `the agent stops thinking when the other side ends the call`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        environment.transport.agentState("thinking")
        assertEquals(AgentMode.THINKING, conversation.mode.value)

        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)

        assertEquals(AgentMode.LISTENING, conversation.mode.value)
    }

    @Test
    fun `a start that fails or is hung up on leaves the agent listening`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        environment.nextTransport.connectError = IOException("ice failed")
        val failed = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        environment.transport.agentState("thinking")
        assertEquals(AgentMode.THINKING, conversation.mode.value)
        environment.transport.connectGate!!.complete(Unit)
        assertTrue(failure { failed.await() } is FishAgentException)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertEquals(AgentMode.LISTENING, conversation.mode.value)

        environment.nextTransport.connectGate = CompletableDeferred()
        val hungUp = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        environment.transport.agentState("thinking")
        conversation.endSession()
        assertTrue(failure { hungUp.await() } is ConversationStartCancelledException)
        assertEquals(AgentMode.LISTENING, conversation.mode.value)
    }

    @Test
    fun `whoever sees ENDED can read why the call ended`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<Pair<EndReason?, AgentMode>>()
        // Unconfined: the collector runs inside the update, as one on Dispatchers.Main.immediate can.
        backgroundScope.launch(Dispatchers.Unconfined) {
            conversation.status.collect {
                if (it == ConversationStatus.ENDED) seen.add(conversation.endReason.value to conversation.mode.value)
            }
        }
        conversation.startSession(auth)
        environment.transport.agentState("thinking")
        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        assertEquals(listOf(EndReason.AGENT_HANGUP to AgentMode.LISTENING), seen)

        conversation.startSession(auth)
        conversation.endSession()
        assertEquals(EndReason.USER_HANGUP to AgentMode.LISTENING, seen.last())
    }

    // ---- one call per process ----

    @Test
    fun `a second conversation cannot start while the first has a call`() = runTest {
        val (first, _) = conversation()
        val (second, secondEnvironment) = conversation()
        first.startSession(auth)

        val error = failure { second.startSession(auth) }
        assertTrue("$error", error is IllegalStateException && error !is CancellationException)
        assertEquals(0, secondEnvironment.transports.size)
        assertEquals(ConversationStatus.IDLE, second.status.value)

        first.endSession()
        assertEquals("sess-1", second.startSession(auth))
    }

    @Test
    fun `the slot is free again after the other side ends the call`() = runTest {
        val (first, firstEnvironment) = conversation()
        val (second, _) = conversation()
        first.startSession(auth)
        firstEnvironment.transport.state(TransportConnectionState.DISCONNECTED)
        assertEquals("sess-1", second.startSession(auth))
    }

    @Test
    fun `a start whose options block throws holds no call slot`() = runTest {
        val (first, firstEnvironment) = conversation()
        val (second, _) = conversation()

        val error = failure { first.startSession(auth) { error("no options") } }

        assertEquals("no options", error?.message)
        assertEquals(ConversationStatus.IDLE, first.status.value)
        assertEquals(0, firstEnvironment.transports.size)
        assertEquals("sess-1", second.startSession(auth))
    }

    @Test
    fun `a closed conversation frees the call slot even when its hangup failed`() = runTest {
        val (first, firstEnvironment) = conversation()
        val (second, _) = conversation()
        first.startSession(auth)
        firstEnvironment.transport.disconnectError = IOException("stuck")

        first.close()
        runCurrent()

        assertEquals("sess-1", second.startSession(auth))
    }

    // ---- sending ----

    @Test
    fun `senders do nothing without a call`() = runTest {
        val (conversation, environment) = conversation()
        conversation.sendUserMessage("hello")
        conversation.sendUserActivity()
        conversation.interrupt()
        runCurrent()
        assertEquals(0, environment.transports.size)
        assertEquals(emptyList<ChatMessage>(), conversation.messages.value)

        conversation.startSession(auth)
        conversation.endSession()
        conversation.sendUserMessage("after the call")
        runCurrent()
        assertEquals(listOf("user.hangup"), environment.transport.sent.map { it.string("type") })
    }

    @Test
    fun `a typed message is sent and shown`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        agentReady(environment.transport)
        conversation.sendUserMessage("where is my order?")
        runCurrent()
        assertEquals("where is my order?", environment.transport.sent.single().string("text"))
        assertEquals(
            listOf(ChatMessage("user-typed_1", MessageRole.USER, "where is my order?", true)),
            conversation.messages.value,
        )
    }

    // ---- while a call starts, and while it is hung up ----

    @Test
    fun `messages typed while the call starts are sent once the agent is ready`() = runTest {
        val http = FakeHttp().apply { gate = CompletableDeferred() }
        val environment = FakeEnvironment(this, http)
        val (conversation, _) = conversation(environment)
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(SessionAuth.AgentId("agent-1")) }
        runCurrent()
        conversation.sendUserMessage("are you there?")
        runCurrent()
        http.gate!!.complete(Unit)
        runCurrent()
        conversation.sendUserMessage("hello?")
        // Nothing to act on yet: no reply to stop, no silence to explain.
        conversation.interrupt()
        conversation.sendUserActivity()
        runCurrent()
        assertEquals("shown while connecting", listOf("are you there?", "hello?"), conversation.messages.value.map { it.text })

        environment.transport.connectGate!!.complete(Unit)
        start.await()
        assertEquals("held until the agent is ready", emptyList<JsonObject>(), environment.transport.sent)
        agentReady(environment.transport)
        assertEquals(listOf("are you there?", "hello?"), environment.transport.sent.map { it.string("text") })
    }

    @Test
    fun `a call muted before its session exists connects without the microphone`() = runTest {
        val http = FakeHttp().apply { gate = CompletableDeferred() }
        val environment = FakeEnvironment(this, http)
        val (conversation, _) = conversation(environment)
        val start = async { conversation.startSession(SessionAuth.AgentId("agent-1")) }
        runCurrent()
        conversation.setMicMuted(true)
        assertTrue("shown at once", conversation.micMuted.value)

        http.gate!!.complete(Unit)
        start.await()
        assertFalse(environment.transport.connectOptions!!.microphone)
        assertTrue(conversation.micMuted.value)
        conversation.setMicMuted(false)
        assertTrue(environment.transport.micEnabled)
    }

    @Test
    fun `a call muted while it connects tells its transport before the call is live`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(auth) }
        runCurrent()
        conversation.setMicMuted(true)
        assertTrue(conversation.micMuted.value)
        assertFalse(environment.transport.micEnabled)

        environment.transport.connectGate!!.complete(Unit)
        start.await()
        assertTrue(conversation.micMuted.value)
        assertFalse(environment.transport.micEnabled)
    }

    @Test
    fun `a call started without the microphone and unmuted while it starts captures it`() = runTest {
        val http = FakeHttp().apply { gate = CompletableDeferred() }
        val environment = FakeEnvironment(this, http)
        val (conversation, _) = conversation(environment, defaults = SessionOptions { microphone = false })
        val start = async { conversation.startSession(SessionAuth.AgentId("agent-1")) }
        runCurrent()
        conversation.setMicMuted(false)
        assertTrue("it needs the service from here on", environment.serviceRunning)

        http.gate!!.complete(Unit)
        start.await()
        assertTrue(environment.transport.connectOptions!!.microphone)
        assertFalse(conversation.micMuted.value)
    }

    @Test
    fun `a call shows as ended as soon as it is hung up`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { seen.add(it) } }
        conversation.startSession(auth)
        // Leaving the room takes a while.
        environment.transport.disconnectGate = CompletableDeferred()
        val hangup = async { conversation.endSession() }
        runCurrent()
        assertFalse(hangup.isCompleted)
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertEquals(EndReason.USER_HANGUP, conversation.endReason.value)
        assertTrue("the service runs until the room is left", environment.serviceRunning)
        val (other, _) = conversation()
        assertTrue("and the call slot stays held", failure { other.startSession(auth) } is IllegalStateException)

        environment.transport.disconnectGate!!.complete(Unit)
        hangup.await()
        assertFalse(environment.serviceRunning)
        assertEquals(
            "the end is reported once",
            listOf(
                ConversationEvent.StatusChange(ConversationStatus.ENDED),
                ConversationEvent.Disconnect(EndReason.USER_HANGUP),
            ),
            seen.filter { it == ConversationEvent.StatusChange(ConversationStatus.ENDED) || it is ConversationEvent.Disconnect },
        )
    }

    @Test
    fun `nothing is sent to a call that is being hung up`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        agentReady(environment.transport)
        conversation.setMicMuted(true)
        environment.transport.disconnectGate = CompletableDeferred()
        launch { conversation.endSession() }
        runCurrent()

        conversation.sendUserMessage("one more thing")
        conversation.interrupt()
        conversation.setMicMuted(false)
        runCurrent()
        assertEquals(listOf("user.hangup"), environment.transport.sent.map { it.string("type") })
        assertFalse("the microphone stays muted", environment.transport.micEnabled)
        environment.transport.disconnectGate!!.complete(Unit)
    }

    /**
     * The conversation as an app has it, on the main thread with
     * `Dispatchers.Main.immediate`. What it is asked runs there and then,
     * and a connect returns from the main looper. So the app's collectors
     * run inside the conversation's own work, and [onceConnected] runs its
     * block the moment the call shows as connected.
     */
    private inner class OnTheMainThread(testScope: TestScope) {
        private val main = UnconfinedTestDispatcher(testScope.testScheduler)
        val environment = FakeEnvironment(testScope, dispatcher = main).apply { nextTransport.connectMillis = 100 }
        val conversation = Conversation(SessionOptions(), ConversationOptions(), environment)

        fun TestScope.onceConnected(block: suspend () -> Unit) {
            backgroundScope.launch(main) {
                conversation.status.first { it == ConversationStatus.CONNECTED }
                block()
            }
        }
    }

    @Test
    fun `a call that shows as connected can be talked to there and then`() = runTest {
        with(OnTheMainThread(this)) {
            onceConnected {
                conversation.interrupt()
                conversation.sendUserActivity()
            }
            conversation.startSession(auth)
            runCurrent()
            assertEquals(listOf("user.interrupt", "user.activity"), environment.transport.sent.map { it.string("type") })
        }
    }

    @Test
    fun `a call hung up as soon as it shows as connected ends like any connected call`() = runTest {
        with(OnTheMainThread(this)) {
            val seen = ArrayList<ConversationEvent>()
            backgroundScope.launch { conversation.events.collect { seen.add(it) } }
            var disconnectsOnceEnded = -1
            onceConnected {
                conversation.endSession()
                disconnectsOnceEnded = environment.transport.disconnectCalls
            }
            conversation.startSession(auth)
            runCurrent()

            assertEquals(EndReason.USER_HANGUP, conversation.endReason.value)
            assertEquals(listOf("user.hangup"), environment.transport.sent.map { it.string("type") })
            assertEquals("endSession returns once the room is left", 1, disconnectsOnceEnded)
            assertFalse(environment.serviceRunning)
            assertEquals(
                "the end is the last thing emitted, and once",
                listOf(
                    ConversationEvent.StatusChange(ConversationStatus.ENDED),
                    ConversationEvent.Disconnect(EndReason.USER_HANGUP),
                ),
                seen,
            )
        }
    }

    @Test
    fun `calling while the last call is hung up starts a new call once the last has left the room`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        val first = environment.transport
        first.disconnectGate = CompletableDeferred()
        launch { conversation.endSession() }
        runCurrent()

        val next = async { conversation.startSession(auth) }
        runCurrent()
        assertEquals(ConversationStatus.CONNECTING, conversation.status.value)
        assertEquals("the new call waits for the room to be left", 1, environment.transports.size)

        first.disconnectGate!!.complete(Unit)
        next.await()
        assertEquals(2, environment.transports.size)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertNull(conversation.endReason.value)
        assertTrue("the new call holds the service", environment.serviceRunning)
    }

    // ---- transports ----

    @Test
    fun `a plugin registered under another name carries a whole call`() = runTest {
        val environment = FakeEnvironment(this, plugin = FakeTransportPlugin("test-transport"))
        val (conversation, _) = conversation(environment)
        val token = SessionToken(transport = "test-transport", sessionId = "sess-7")

        assertEquals("sess-7", conversation.startSession(SessionAuth.Token(token)))
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertEquals(1, environment.transports.size)
        assertEquals(listOf("start auto"), environment.audioSessions.single().asked)
        val transport = environment.transport
        assertTrue("the microphone is on from the start", transport.connectOptions!!.microphone)

        agentReady(transport)
        conversation.sendUserMessage("where is my order?")
        runCurrent()
        assertEquals("where is my order?", transport.sent.single().string("text"))
        transport.transcription("SG_1", MessageRole.AGENT, "It ships today", isFinal = true)
        assertEquals(
            listOf(
                ChatMessage("user-typed_1", MessageRole.USER, "where is my order?", true),
                ChatMessage("agent-SG_1", MessageRole.AGENT, "It ships today", true),
            ),
            conversation.messages.value,
        )

        conversation.setAudioOutput(AudioOutputRoute.SPEAKER)
        runCurrent()
        assertEquals(listOf("start auto", "route speaker"), environment.audioSessions.single().asked)

        conversation.endSession()
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertEquals(EndReason.USER_HANGUP, conversation.endReason.value)
        assertEquals("user.hangup", transport.sent.last().string("type"))
        assertEquals(1, transport.disconnectCalls)
    }

    @Test
    fun `a token for a transport that is not registered fails before a transport is created`() = runTest {
        val (conversation, environment) = conversation()
        val token = SessionToken(transport = "carrier-pigeon", sessionId = "sess-1")
        val error = failure { conversation.startSession(SessionAuth.Token(token)) } as FishAgentException
        assertEquals(FishAgentErrorCode.UNSUPPORTED_TRANSPORT, error.code)
        assertEquals(0, environment.transports.size)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertFalse(environment.serviceRunning)

        // The token of a registered transport still starts a call afterwards.
        assertEquals("sess-1", conversation.startSession(auth))
    }

    @Test
    fun `a token is served by the plugin its transport names, not by another one`() = runTest {
        // The default plugin serves "livekit"; this token asks for it while only another one is registered.
        val environment = FakeEnvironment(this, plugin = FakeTransportPlugin("test-transport"))
        val (conversation, _) = conversation(environment)
        val error = failure { conversation.startSession(auth) } as FishAgentException
        assertEquals(FishAgentErrorCode.UNSUPPORTED_TRANSPORT, error.code)
        assertEquals(0, environment.transports.size)
    }

    // ---- messages and events ----

    @Test
    fun `messages stream in place, stay after the call and are emptied by the next one`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        val transport = environment.transport
        transport.transcription("SG_1", MessageRole.AGENT, "Hi", isFinal = false)
        assertEquals(listOf(ChatMessage("agent-SG_1", MessageRole.AGENT, "Hi", false)), conversation.messages.value)
        transport.transcription("SG_2", MessageRole.USER, "where", isFinal = false)
        transport.transcription("SG_1", MessageRole.AGENT, "Hi there", isFinal = true)
        transport.transcription("SG_2", MessageRole.USER, "where is it", isFinal = true)
        val expected = listOf(
            ChatMessage("agent-SG_1", MessageRole.AGENT, "Hi there", true),
            ChatMessage("user-SG_2", MessageRole.USER, "where is it", true),
        )
        assertEquals(expected, conversation.messages.value)

        conversation.endSession()
        assertEquals(expected, conversation.messages.value)
        assertEquals(2, conversation.transcript.size)

        conversation.startSession(auth)
        assertEquals(emptyList<ChatMessage>(), conversation.messages.value)
        assertNull(conversation.endReason.value)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
    }

    @Test
    fun `events reach a collector and are not replayed to a late one`() = runTest {
        val (conversation, environment) = conversation()
        val early = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { early.add(it) } }
        runCurrent()
        conversation.startSession(auth)
        runCurrent()
        assertEquals(
            listOf(ConversationEvent.StatusChange(ConversationStatus.CONNECTED), ConversationEvent.Connect("sess-1")),
            early,
        )

        val late = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { late.add(it) } }
        runCurrent()
        environment.transport.agentState("thinking")
        runCurrent()
        assertEquals(listOf<ConversationEvent>(ConversationEvent.ModeChange(AgentMode.THINKING)), late)
        assertEquals(AgentMode.THINKING, conversation.mode.value)
    }

    @Test
    fun `a failed start reports its events but leaves no end reason`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { seen.add(it) } }
        runCurrent()
        environment.nextTransport.connectError = IOException("ice failed")
        failure { conversation.startSession(auth) }
        runCurrent()
        assertTrue(ConversationEvent.Disconnect(EndReason.CONNECTION_LOST) in seen)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertNull(conversation.endReason.value)
    }

    // ---- audio route and tools ----

    @Test
    fun `the audio route applies to the call and is kept for the next one`() = runTest {
        val (conversation, environment) = conversation(options = ConversationOptions { audioOutput = AudioOutputRoute.SPEAKER })
        assertEquals(AudioOutputRoute.SPEAKER, conversation.audioOutput.value)
        conversation.setAudioOutput(AudioOutputRoute.EARPIECE)
        runCurrent()
        assertEquals(AudioOutputRoute.EARPIECE, conversation.audioOutput.value)
        assertEquals("nothing to route before a call", emptyList<FakeCallAudioSession>(), environment.audioSessions)

        conversation.startSession(auth)
        assertEquals(listOf("start earpiece"), environment.audioSessions.single().asked)
        conversation.setAudioOutput(AudioOutputRoute.AUTO)
        runCurrent()
        assertEquals(listOf("start earpiece", "route auto"), environment.audioSessions.single().asked)

        conversation.endSession()
        conversation.setAudioOutput(AudioOutputRoute.SPEAKER)
        runCurrent()
        assertEquals("the ended call's audio is not touched", listOf("start earpiece", "route auto", "end"), environment.audioSessions[0].asked)
        conversation.startSession(auth)
        assertEquals(listOf("start speaker"), environment.audioSessions[1].asked)
    }

    // ---- the call's audio session ----

    @Test
    fun `the audio session sets the phone up for the call and puts it back`() = runTest {
        val (conversation, environment) = conversation(options = ConversationOptions { audioOutput = AudioOutputRoute.SPEAKER })

        conversation.startSession(auth)
        val audioSession = environment.audioSessions.single()
        assertEquals(listOf("start speaker"), audioSession.asked)

        conversation.setAudioOutput(AudioOutputRoute.EARPIECE)
        runCurrent()
        assertEquals(AudioOutputRoute.EARPIECE, conversation.audioOutput.value)
        assertEquals(listOf("start speaker", "route earpiece"), audioSession.asked)

        conversation.endSession()
        assertEquals(listOf("start speaker", "route earpiece", "end"), audioSession.asked)

        conversation.setAudioOutput(AudioOutputRoute.AUTO)
        runCurrent()
        assertEquals("the ended call's audio session is not touched", 3, audioSession.asked.size)
    }

    // ---- the active route and the routes that can be chosen ----

    private val speaker = AudioOutputRoute.SPEAKER
    private val earpiece = AudioOutputRoute.EARPIECE
    private val bluetooth = AudioOutputRoute.BLUETOOTH

    /** A call whose audio session has told its routes: a phone on its loudspeaker. */
    private suspend fun TestScope.callOnTheLoudspeaker(
        options: ConversationOptions = ConversationOptions(),
    ): Triple<Conversation, FakeEnvironment, ArrayList<ConversationEvent>> {
        val (conversation, environment) = conversation(options = options)
        val seen = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { seen.add(it) } }
        runCurrent()
        conversation.startSession(auth)
        environment.audioSessions.single().report(speaker, speaker, earpiece)
        runCurrent()
        return Triple(conversation, environment, seen)
    }

    @Test
    fun `without a call there is no active route and none to choose`() = runTest {
        val (conversation, _) = conversation()

        assertNull(conversation.activeAudioOutput.value)
        assertEquals(emptySet<AudioOutputRoute>(), conversation.availableAudioOutputs.value)
    }

    @Test
    fun `a call shows where it plays and what can be chosen`() = runTest {
        val (conversation, _, seen) = callOnTheLoudspeaker()

        assertEquals(speaker, conversation.activeAudioOutput.value)
        assertEquals(setOf(speaker, earpiece), conversation.availableAudioOutputs.value)
        assertEquals("the requested route is still the requested one", AudioOutputRoute.AUTO, conversation.audioOutput.value)
        assertEquals(
            listOf(ConversationEvent.AudioOutputChange(speaker, setOf(speaker, earpiece))),
            seen.filterIsInstance<ConversationEvent.AudioOutputChange>(),
        )
    }

    @Test
    fun `a headset connected or removed during a call changes both and is one event`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        seen.clear()

        environment.audioSessions.single().report(bluetooth, bluetooth, speaker, earpiece)
        runCurrent()

        assertEquals(bluetooth, conversation.activeAudioOutput.value)
        assertEquals(listOf(bluetooth, speaker, earpiece), conversation.availableAudioOutputs.value.toList())
        assertEquals(listOf<ConversationEvent>(ConversationEvent.AudioOutputChange(bluetooth, setOf(bluetooth, speaker, earpiece))), seen)

        seen.clear()
        environment.audioSessions.single().report(speaker, speaker, earpiece)
        runCurrent()

        assertEquals(speaker, conversation.activeAudioOutput.value)
        assertEquals(listOf<ConversationEvent>(ConversationEvent.AudioOutputChange(speaker, setOf(speaker, earpiece))), seen)
    }

    @Test
    fun `routes told again without a change are no event`() = runTest {
        val (_, environment, seen) = callOnTheLoudspeaker()
        seen.clear()

        environment.audioSessions.single().report(speaker, speaker, earpiece)
        runCurrent()

        assertEquals(emptyList<ConversationEvent>(), seen)
    }

    @Test
    fun `a route that cannot be chosen during a call is refused and nothing changes`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        seen.clear()

        conversation.setAudioOutput(bluetooth)
        runCurrent()

        assertEquals(AudioOutputRoute.AUTO, conversation.audioOutput.value)
        assertEquals(speaker, conversation.activeAudioOutput.value)
        assertEquals("the audio session is not asked", listOf("start auto"), environment.audioSessions.single().asked)
        val error = (seen.single() as ConversationEvent.Error).error
        assertEquals(FishAgentErrorCode.DEVICE_CHANGE_FAILED, error.code)
        assertEquals("The call cannot play on bluetooth right now. It can play on: speaker, earpiece", error.message)
    }

    @Test
    fun `a route that can be chosen is taken, and AUTO always is`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        seen.clear()

        conversation.setAudioOutput(earpiece)
        conversation.setAudioOutput(AudioOutputRoute.AUTO)
        runCurrent()

        assertEquals(AudioOutputRoute.AUTO, conversation.audioOutput.value)
        assertEquals(listOf("start auto", "route earpiece", "route auto"), environment.audioSessions.single().asked)
        assertEquals(emptyList<ConversationEvent>(), seen)
    }

    @Test
    fun `before a call any route is taken, and the call starts with it`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { seen.add(it) } }
        runCurrent()

        conversation.setAudioOutput(bluetooth)
        runCurrent()
        assertEquals(bluetooth, conversation.audioOutput.value)
        assertEquals(emptyList<ConversationEvent>(), seen)

        conversation.startSession(auth)
        assertEquals(listOf("start bluetooth"), environment.audioSessions.single().asked)
        // No headset yet: the call plays where it can, and the request stays.
        environment.audioSessions.single().report(speaker, speaker, earpiece)
        runCurrent()
        assertEquals(bluetooth, conversation.audioOutput.value)
        assertEquals(speaker, conversation.activeAudioOutput.value)
        assertTrue(seen.none { it is ConversationEvent.Error })
    }

    @Test
    fun `a call that ends has no active route anymore, told before the end`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        seen.clear()

        conversation.endSession()
        runCurrent()

        assertNull(conversation.activeAudioOutput.value)
        assertEquals(emptySet<AudioOutputRoute>(), conversation.availableAudioOutputs.value)
        assertEquals(
            listOf(
                ConversationEvent.AudioOutputChange(null, emptySet()),
                ConversationEvent.StatusChange(ConversationStatus.ENDED),
                ConversationEvent.Disconnect(EndReason.USER_HANGUP),
            ),
            seen,
        )

        // What the audio session still tells while the phone is put back is not the conversation's anymore.
        seen.clear()
        environment.audioSessions.single().report(bluetooth, bluetooth, speaker)
        runCurrent()
        assertNull(conversation.activeAudioOutput.value)
        assertEquals(emptyList<ConversationEvent>(), seen)
    }

    @Test
    fun `a call ended by the other side has no active route anymore either`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        seen.clear()

        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        runCurrent()

        assertNull(conversation.activeAudioOutput.value)
        assertEquals(ConversationEvent.AudioOutputChange(null, emptySet()), seen.first())
        assertTrue("the end is the last thing the call emits", seen.last() is ConversationEvent.Disconnect)
    }

    @Test
    fun `the next call starts without the routes of the one before`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        conversation.endSession()

        conversation.startSession(auth)

        assertNull("until its audio session has told them", conversation.activeAudioOutput.value)
        environment.audioSessions[1].report(earpiece, speaker, earpiece)
        runCurrent()
        assertEquals(earpiece, conversation.activeAudioOutput.value)
    }

    // ---- hold ----

    private fun FakeEnvironment.interrupts(): Int = transport.sent.count { it.string("type") == "user.interrupt" }

    @Test
    fun `a call is held while another app has the audio for a while`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        assertFalse(conversation.onHold.value)
        seen.clear()

        environment.audioSessions.single().waitForFocus()
        runCurrent()

        assertTrue(conversation.onHold.value)
        assertEquals(listOf<ConversationEvent>(ConversationEvent.HoldChange(true)), seen)
        assertFalse("the microphone is muted for the agent", environment.transport.micEnabled)
        assertEquals("the agent is silent", 0f, environment.audio.agentVolumes.last())
        assertEquals("what the agent was saying is interrupted, once", 1, environment.interrupts())
        assertFalse("the app's own mute is not touched", conversation.micMuted.value)
        assertEquals("nor its volume", 1f, conversation.outputVolume.value)
    }

    @Test
    fun `a held call resumes by itself when the audio is back`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        conversation.setOutputVolume(0.4f)
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        seen.clear()

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()

        assertFalse(conversation.onHold.value)
        assertEquals(listOf<ConversationEvent>(ConversationEvent.HoldChange(false)), seen)
        assertTrue(environment.transport.micEnabled)
        assertEquals("the agent plays as loud as the app had set it", 0.4f, environment.audio.agentVolumes.last())
        assertEquals("nothing more is interrupted", 1, environment.interrupts())
    }

    @Test
    fun `a call the app has muted stays muted after a hold`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        conversation.setMicMuted(true)

        environment.audioSessions.single().waitForFocus()
        runCurrent()
        assertTrue(conversation.micMuted.value)
        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()

        assertTrue(conversation.micMuted.value)
        assertFalse(environment.transport.micEnabled)
    }

    @Test
    fun `a mute or unmute during a hold is the app's choice for when the call resumes`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        environment.audioSessions.single().waitForFocus()
        runCurrent()

        conversation.setMicMuted(true)
        assertTrue(conversation.micMuted.value)
        conversation.setMicMuted(false)
        assertFalse(conversation.micMuted.value)
        assertFalse("still muted for the agent: the call is held", environment.transport.micEnabled)

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        assertTrue(environment.transport.micEnabled)

        environment.audioSessions.single().waitForFocus()
        runCurrent()
        conversation.setMicMuted(true)
        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        assertFalse("muted during the hold, muted after it", environment.transport.micEnabled)
    }

    @Test
    fun `a mute that is on its way when the call resumes is not undone by the resume`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        environment.transport.micGate = CompletableDeferred()

        val muting = launch { conversation.setMicMuted(true) }
        runCurrent()
        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        environment.transport.micGate!!.complete(Unit)
        muting.join()
        runCurrent()

        assertTrue(conversation.micMuted.value)
        assertFalse(conversation.onHold.value)
        assertFalse("the agent does not hear a microphone the app shows as muted", environment.transport.micEnabled)
    }

    @Test
    fun `a volume set during a hold applies when the call resumes`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        environment.audioSessions.single().waitForFocus()
        runCurrent()

        conversation.setOutputVolume(0.7f)
        runCurrent()
        assertEquals(0.7f, conversation.outputVolume.value)
        assertEquals("the agent stays silent while the call is held", 0f, environment.audio.agentVolumes.last())

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        assertEquals(0.7f, environment.audio.agentVolumes.last())
    }

    @Test
    fun `with the option off a call takes no notice of other apps' audio`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker(ConversationOptions { holdOnAudioFocusLoss = false })
        seen.clear()

        environment.audioSessions.single().waitForFocus()
        runCurrent()

        assertFalse(conversation.onHold.value)
        assertEquals(emptyList<ConversationEvent>(), seen)
        assertTrue(environment.transport.micEnabled)
        assertEquals(listOf(1f), environment.audio.agentVolumes)
        assertEquals(0, environment.interrupts())
    }

    @Test
    fun `a call that starts while another app has the audio starts held, and resumes when it gets the audio`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { seen.add(it) } }
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(auth) }
        runCurrent()

        environment.audioSessions.single().waitForFocus()
        runCurrent()

        assertTrue(conversation.onHold.value)
        assertTrue(ConversationEvent.HoldChange(true) in seen)
        assertEquals("nothing to interrupt before the call has connected", 0, environment.interrupts())

        environment.transport.connectGate!!.complete(Unit)
        start.await()
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertTrue("held through the start", conversation.onHold.value)
        assertFalse(environment.transport.micEnabled)
        assertEquals(0f, environment.audio.agentVolumes.last())

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        assertFalse(conversation.onHold.value)
        assertTrue(environment.transport.micEnabled)
        assertEquals(1f, environment.audio.agentVolumes.last())
    }

    @Test
    fun `a call that starts held interrupts the agent when it begins to speak, once`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(auth) }
        runCurrent()
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        environment.transport.connectGate!!.complete(Unit)
        start.await()
        agentReady(environment.transport)
        assertEquals("the agent says nothing yet", 0, environment.interrupts())

        // Its greeting, into a call nobody hears.
        environment.transport.transcription("greeting", MessageRole.AGENT, "Hello", isFinal = false)
        runCurrent()
        assertEquals(1, environment.interrupts())

        environment.transport.transcription("greeting", MessageRole.AGENT, "Hello, how", isFinal = false)
        environment.transport.transcription("greeting", MessageRole.AGENT, "Hello, how", isFinal = true)
        environment.transport.transcription("again", MessageRole.AGENT, "Are you there?", isFinal = false)
        runCurrent()
        assertEquals("a hold interrupts the agent once", 1, environment.interrupts())

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        environment.transport.transcription("answer", MessageRole.AGENT, "Yes", isFinal = false)
        runCurrent()
        assertEquals("and nothing after the hold", 1, environment.interrupts())
    }

    @Test
    fun `a call that is held when it is live interrupts the agent at once, and not again when it speaks`() = runTest {
        val (_, environment) = callOnTheLoudspeaker()
        agentReady(environment.transport)
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        assertEquals(1, environment.interrupts())

        environment.transport.transcription("late", MessageRole.AGENT, "One more thing", isFinal = false)
        runCurrent()

        assertEquals(1, environment.interrupts())
    }

    @Test
    fun `a call that ends while it is held is not held anymore, told before the end`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        seen.clear()

        conversation.endSession()
        runCurrent()

        assertFalse(conversation.onHold.value)
        assertEquals(
            listOf(
                ConversationEvent.HoldChange(false),
                ConversationEvent.AudioOutputChange(null, emptySet()),
                ConversationEvent.StatusChange(ConversationStatus.ENDED),
                ConversationEvent.Disconnect(EndReason.USER_HANGUP),
            ),
            seen,
        )

        // What its audio session still tells while the phone is put back is not the conversation's anymore.
        seen.clear()
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        assertFalse(conversation.onHold.value)
        assertEquals(emptyList<ConversationEvent>(), seen)
    }

    @Test
    fun `the next call does not start held because the one before ended held`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        conversation.endSession()

        conversation.startSession(auth)

        assertFalse(conversation.onHold.value)
        assertTrue(environment.transport.micEnabled)
        assertEquals(listOf(1f), environment.audio.agentVolumes)
    }

    @Test
    fun `speech into the microphone of a held call is not reported as muted speech`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker(ConversationOptions { mutedSpeechDetection = true })
        conversation.setMicMuted(true)
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        seen.clear()

        environment.audio.reportsMutedSpeech(0.5f)
        runCurrent()
        assertEquals(emptyList<ConversationEvent>(), seen)

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        environment.audio.reportsMutedSpeech(0.5f)
        runCurrent()
        assertTrue("after the hold it is, for a microphone the app has muted", ConversationEvent.MutedSpeech(0.5f) in seen)
    }

    @Test
    fun `the microphone's frames stop for a hold and come back after it`() = runTest {
        val (conversation, environment, _) = callOnTheLoudspeaker()
        conversation.setMicrophoneAudioFrameListener { }
        runCurrent()
        assertEquals(1, environment.audio.microphoneListeners.size)

        environment.audioSessions.single().waitForFocus()
        runCurrent()
        assertEquals(0, environment.audio.microphoneListeners.size)

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        assertEquals(1, environment.audio.microphoneListeners.size)
    }

    @Test
    fun `a hold whose mute the transport fails is reported, and the call is held all the same`() = runTest {
        val (conversation, environment, seen) = callOnTheLoudspeaker()
        environment.transport.micError = IOException("the track is gone")
        seen.clear()

        environment.audioSessions.single().waitForFocus()
        runCurrent()

        assertTrue(conversation.onHold.value)
        assertEquals(0f, environment.audio.agentVolumes.last())
        val error = seen.filterIsInstance<ConversationEvent.Error>().single().error
        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, error.code)
    }

    @Test
    fun `each call gets an audio session of its own, after the one before has put the phone back`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        val first = environment.transport
        first.disconnectGate = CompletableDeferred()
        launch { conversation.endSession() }
        runCurrent()
        assertEquals("held until the room is left", listOf("start auto"), environment.audioSessions.single().asked)

        val next = async { conversation.startSession(auth) }
        runCurrent()
        assertEquals("the next call waits for the room to be left", 1, environment.audioSessions.size)

        first.disconnectGate!!.complete(Unit)
        next.await()
        assertEquals(listOf("start auto", "end"), environment.audioSessions[0].asked)
        assertEquals(listOf("start auto"), environment.audioSessions[1].asked)
    }

    @Test
    fun `a call ended by the other side puts the phone back too`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)

        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        runCurrent()

        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertEquals(listOf("start auto", "end"), environment.audioSessions.single().asked)
    }

    @Test
    fun `a start that fails to connect puts the phone back`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectError = IOException("ice failed")

        assertTrue(failure { conversation.startSession(auth) } is FishAgentException)

        assertEquals(listOf("start auto", "end"), environment.audioSessions.single().asked)
    }

    @Test
    fun `a start that fails before it has a session token never touches the phone's audio`() = runTest {
        val environment = FakeEnvironment(this, FakeHttp(status = 402, body = """{"message":"Out of credit"}"""))
        val (conversation, _) = conversation(environment)

        assertTrue(failure { conversation.startSession(SessionAuth.AgentId("agent-1")) } is FishAgentException)

        assertEquals(emptyList<FakeCallAudioSession>(), environment.audioSessions)
    }

    @Test
    fun `hanging up while the call connects puts the phone back once`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        assertEquals(listOf("start auto"), environment.audioSessions.single().asked)

        conversation.endSession()
        runCurrent()

        assertTrue(failure { start.await() } is ConversationStartCancelledException)
        assertEquals(listOf("start auto", "end"), environment.audioSessions.single().asked)
    }

    @Test
    fun `a call hung up before its session token arrives never sets the phone up`() = runTest {
        val http = FakeHttp().apply { gate = CompletableDeferred() }
        val environment = FakeEnvironment(this, http)
        val (conversation, _) = conversation(environment)
        val start = async(SupervisorJob()) { conversation.startSession(SessionAuth.AgentId("agent-1")) }
        runCurrent()

        launch { conversation.endSession() }
        runCurrent()
        http.gate!!.complete(Unit)
        runCurrent()

        assertTrue(failure { start.await() } is ConversationStartCancelledException)
        assertEquals("no audio session was started", emptyList<FakeCallAudioSession>(), environment.audioSessions)
    }

    @Test
    fun `a call's microphone is set up as the conversation's options say`() = runTest {
        val (conversation, environment) = conversation(
            options = ConversationOptions { echoCancellation = EchoCancellationMode.SOFTWARE },
        )
        assertEquals("nothing is set up before a call", 0, environment.captures.size)

        conversation.startSession(auth)
        assertEquals(EchoCancellationMode.SOFTWARE, environment.captures.single().echoCancellation)

        conversation.endSession()
        conversation.startSession(auth)
        assertEquals("every call of the conversation", 2, environment.captures.size)
        assertEquals(EchoCancellationMode.SOFTWARE, environment.captures.last().echoCancellation)
    }

    @Test
    fun `without the option a call's microphone is set up as before`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        assertEquals(EchoCancellationMode.AUTO, environment.captures.single().echoCancellation)
    }

    @Test
    fun `a transport that captures no audio ignores the echo cancellation mode`() = runTest {
        // The fake transport has no audio device at all. The option changes nothing about its call.
        val (conversation, environment) = conversation(
            options = ConversationOptions { echoCancellation = EchoCancellationMode.SOFTWARE },
        )
        assertEquals("sess-1", conversation.startSession(auth))
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertFalse(conversation.micMuted.value)
        environment.transport.transcription("s1", MessageRole.USER, "hello", isFinal = true)
        runCurrent()
        assertEquals(listOf("hello"), conversation.messages.value.map { it.text })
        conversation.endSession()
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
    }

    @Test
    fun `a tool registered on the conversation serves this call and later ones`() = runTest {
        val (conversation, environment) = conversation(
            defaults = SessionOptions { clientTools = mapOf("from_defaults" to ClientToolHandler { _, _ -> "defaults" }) },
        )
        fun call(tool: String): JsonObject = buildJsonObject {
            put("type", "client_tool.call")
            put("callId", "call-$tool")
            put("toolName", tool)
            put("params", JsonObject(emptyMap()))
            put("expectsResponse", true)
        }
        fun results(transport: FakeTransport) =
            transport.sent.filter { it.string("type") == "client_tool.result" }.map { it.string("result") }

        conversation.startSession(auth)
        conversation.registerClientTool("registered") { _, _ -> "registered" }
        runCurrent()
        environment.transport.agent(call("registered"))
        environment.transport.agent(call("from_defaults"))
        runCurrent()
        assertEquals(listOf("registered", "defaults"), results(environment.transport))

        conversation.endSession()
        conversation.startSession(auth) { clientTools = mapOf("registered" to ClientToolHandler { _, _ -> "per call" }) }
        environment.transport.agent(call("registered"))
        environment.transport.agent(call("from_defaults"))
        runCurrent()
        assertEquals("per-call tools win", listOf("per call", "defaults"), results(environment.transport))
    }

    private fun toolCall(tool: String, callId: String = "call-$tool"): JsonObject = buildJsonObject {
        put("type", "client_tool.call")
        put("callId", callId)
        put("toolName", tool)
        put("params", JsonObject(emptyMap()))
        put("expectsResponse", true)
    }

    private fun toolResults(transport: FakeTransport): List<String?> =
        transport.sent.filter { it.string("type") == "client_tool.result" }.map { it.string("result") }

    @Test
    fun `the fallback tool serves this call and later ones, and a call can set its own`() = runTest {
        val (conversation, environment) = conversation(
            defaults = SessionOptions { fallbackClientTool = ClientToolHandler { _, tool -> "defaults: ${tool.toolName}" } },
        )
        conversation.startSession(auth)
        environment.transport.agent(toolCall("first"))
        runCurrent()
        // Replaces the one from the defaults, for the call that is running too.
        conversation.setFallbackClientTool { _, tool -> "registered: ${tool.toolName}" }
        runCurrent()
        environment.transport.agent(toolCall("second"))
        runCurrent()
        assertEquals(listOf("defaults: first", "registered: second"), toolResults(environment.transport))

        conversation.endSession()
        conversation.startSession(auth)
        environment.transport.agent(toolCall("third"))
        runCurrent()
        assertEquals("kept for the next call", listOf("registered: third"), toolResults(environment.transport))

        conversation.endSession()
        conversation.startSession(auth) { fallbackClientTool = ClientToolHandler { _, _ -> "per call" } }
        environment.transport.agent(toolCall("fourth"))
        runCurrent()
        assertEquals("the call's own fallback wins", listOf("per call"), toolResults(environment.transport))

        conversation.endSession()
        conversation.startSession(auth) { fallbackClientTool = null }
        environment.transport.agent(toolCall("fifth"))
        runCurrent()
        assertEquals("a call can do without", listOf("Tool is not registered"), toolResults(environment.transport))
    }

    @Test
    fun `removing the fallback tool makes unregistered tools fail again`() = runTest {
        val (conversation, environment) = conversation()
        conversation.setFallbackClientTool { _, _ -> "fallback" }
        conversation.startSession(auth)
        environment.transport.agent(toolCall("first"))
        runCurrent()
        conversation.setFallbackClientTool(null)
        runCurrent()
        environment.transport.agent(toolCall("second"))
        runCurrent()
        assertEquals(listOf("fallback", "Tool is not registered"), toolResults(environment.transport))

        conversation.endSession()
        conversation.startSession(auth)
        environment.transport.agent(toolCall("third"))
        runCurrent()
        assertEquals(listOf("Tool is not registered"), toolResults(environment.transport))
    }

    @Test
    fun `a removed tool is gone for this call and later ones, also one from the defaults`() = runTest {
        val (conversation, environment) = conversation(
            defaults = SessionOptions { clientTools = mapOf("from_defaults" to ClientToolHandler { _, _ -> "defaults" }) },
        )
        conversation.registerClientTool("registered") { _, _ -> "registered" }
        conversation.startSession(auth)
        conversation.unregisterClientTool("from_defaults")
        conversation.unregisterClientTool("registered")
        conversation.unregisterClientTool("never_registered")
        runCurrent()
        environment.transport.agent(toolCall("from_defaults"))
        environment.transport.agent(toolCall("registered"))
        runCurrent()
        assertEquals(listOf("Tool is not registered", "Tool is not registered"), toolResults(environment.transport))

        conversation.endSession()
        conversation.startSession(auth)
        environment.transport.agent(toolCall("from_defaults"))
        environment.transport.agent(toolCall("registered"))
        runCurrent()
        assertEquals(
            "still gone on the next call",
            listOf("Tool is not registered", "Tool is not registered"),
            toolResults(environment.transport),
        )

        // A removed tool goes to the fallback when there is one, and can be registered again.
        conversation.setFallbackClientTool { _, tool -> "fallback: ${tool.toolName}" }
        conversation.registerClientTool("registered") { _, _ -> "back" }
        runCurrent()
        environment.transport.agent(toolCall("from_defaults", callId = "call-3"))
        environment.transport.agent(toolCall("registered", callId = "call-4"))
        runCurrent()
        assertEquals(listOf("fallback: from_defaults", "back"), toolResults(environment.transport).takeLast(2))
    }

    @Test
    fun `a tool removed during its call still sends its result`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val (conversation, environment) = conversation()
        conversation.registerClientTool("lookup") { _, _ ->
            gate.await()
            "found"
        }
        conversation.startSession(auth)
        environment.transport.agent(toolCall("lookup"))
        runCurrent()
        conversation.unregisterClientTool("lookup")
        runCurrent()
        assertEquals(emptyList<String?>(), toolResults(environment.transport))
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("found"), toolResults(environment.transport))
    }

    @Test
    fun `tools changed while a call is starting apply to that call`() = runTest {
        val (conversation, environment) = conversation(
            defaults = SessionOptions { clientTools = mapOf("from_defaults" to ClientToolHandler { _, _ -> "defaults" }) },
        )
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(auth) }
        runCurrent()
        assertEquals(ConversationStatus.CONNECTING, conversation.status.value)

        conversation.registerClientTool("late") { _, _ -> "late" }
        conversation.unregisterClientTool("from_defaults")
        conversation.setFallbackClientTool { _, tool -> "fallback: ${tool.toolName}" }
        runCurrent()
        environment.transport.connectGate!!.complete(Unit)
        start.await()

        environment.transport.agent(toolCall("late"))
        environment.transport.agent(toolCall("from_defaults"))
        runCurrent()
        assertEquals(listOf("late", "fallback: from_defaults"), toolResults(environment.transport))
    }

    @Test
    fun `a tool call that arrives before the start returns sees the tools changed during the start`() = runTest {
        val http = FakeHttp()
        val (conversation, environment) = conversation(
            environment = FakeEnvironment(this, http),
            defaults = SessionOptions { clientTools = mapOf("from_defaults" to ClientToolHandler { _, _ -> "defaults" }) },
        )
        // The session request is still on its way: no session exists yet.
        http.gate = CompletableDeferred()
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(SessionAuth.AgentId("agent-1")) }
        runCurrent()
        assertEquals(1, http.requests.size)
        assertEquals(0, environment.transports.size)
        conversation.registerClientTool("before_the_session") { _, _ -> "early" }
        runCurrent()

        // The room is being joined. The agent is there already and calls tools.
        http.gate!!.complete(Unit)
        runCurrent()
        conversation.registerClientTool("while_connecting") { _, _ -> "late" }
        conversation.unregisterClientTool("from_defaults")
        runCurrent()
        assertEquals(ConversationStatus.CONNECTING, conversation.status.value)
        environment.transport.agent(toolCall("before_the_session"))
        environment.transport.agent(toolCall("while_connecting"))
        environment.transport.agent(toolCall("from_defaults"))
        runCurrent()
        // By call, not in order: a tool that is not registered is answered without waiting for a handler.
        assertEquals(
            mapOf(
                "call-before_the_session" to "early",
                "call-while_connecting" to "late",
                "call-from_defaults" to "Tool is not registered",
            ),
            environment.transport.sent
                .filter { it.string("type") == "client_tool.result" }
                .associate { it.string("callId") to it.string("result") },
        )

        environment.transport.connectGate!!.complete(Unit)
        start.await()
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
    }

    @Test
    fun `tools changed during a start that fails still apply to the next call, once`() = runTest {
        val (conversation, environment) = conversation()
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { failure { conversation.startSession(auth) } }
        runCurrent()
        var calls = 0
        conversation.registerClientTool("late") { _, _ ->
            calls += 1
            "late"
        }
        runCurrent()
        environment.transport.connectError = IOException("ice failed")
        environment.transport.connectGate!!.complete(Unit)
        assertTrue(start.await() is FishAgentException)

        conversation.startSession(auth)
        environment.transport.agent(toolCall("late"))
        runCurrent()
        assertEquals(listOf("late"), toolResults(environment.transport))
        assertEquals(1, calls)
    }

    @Test
    fun `a tool registered under the name of a default tool replaces it on later calls too`() = runTest {
        val (conversation, environment) = conversation(
            defaults = SessionOptions { clientTools = mapOf("lookup" to ClientToolHandler { _, _ -> "defaults" }) },
        )
        conversation.registerClientTool("lookup") { _, _ -> "registered" }
        conversation.startSession(auth)
        environment.transport.agent(toolCall("lookup"))
        runCurrent()
        conversation.endSession()
        conversation.startSession(auth)
        environment.transport.agent(toolCall("lookup"))
        runCurrent()
        assertEquals(listOf("registered"), toolResults(environment.transport))
    }
}
