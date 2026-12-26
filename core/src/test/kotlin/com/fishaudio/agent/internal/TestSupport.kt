package com.fishaudio.agent.internal

import com.fishaudio.agent.ConversationEvent
import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.SessionToken
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.session.AgentSession
import com.fishaudio.agent.internal.session.SessionDependencies
import com.fishaudio.agent.internal.session.SessionTokenResolver
import com.fishaudio.agent.internal.audio.session.AudioRoutes
import com.fishaudio.agent.internal.audio.session.AudioSessionListener
import com.fishaudio.agent.internal.audio.session.CallAudioSession
import com.fishaudio.agent.internal.transport.CallAudio
import com.fishaudio.agent.internal.transport.CallTransport
import com.fishaudio.agent.internal.transport.CaptureOptions
import com.fishaudio.agent.internal.transport.PcmListener
import com.fishaudio.agent.internal.transport.TranscriptionSegmentUpdate
import com.fishaudio.agent.internal.transport.Transport
import com.fishaudio.agent.internal.transport.TransportCallbacks
import com.fishaudio.agent.internal.transport.TransportConnectOptions
import com.fishaudio.agent.internal.transport.TransportConnectionState
import com.fishaudio.agent.internal.transport.TransportPlugin
import com.fishaudio.agent.internal.transport.TransportRegistry
import com.fishaudio.agent.internal.util.HttpClient
import com.fishaudio.agent.internal.util.HttpResponse
import com.fishaudio.agent.internal.util.string
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

internal const val NOW_MS = 1_795_000_000_000L

internal fun validToken(): SessionToken = SessionToken(
    transport = "livekit",
    sessionId = "sess-1",
    expiresAt = "2099-01-01T00:00:00Z",
    maxDurationSeconds = 600,
    livekitUrl = "wss://example.livekit.cloud",
    token = "tok",
)

/** A transport the test drives by hand. */
internal class FakeTransport : Transport {
    var callbacks: TransportCallbacks? = null
    var connectOptions: TransportConnectOptions? = null
    val sent = ArrayList<JsonObject>()
    var micEnabled = true
    var connectError: Throwable? = null
    var micError: Throwable? = null

    /** When set, a change of the microphone waits for it, and changes take effect in the order they were asked for. */
    var micGate: CompletableDeferred<Unit>? = null
    var disconnectError: Throwable? = null
    var disconnectCalls = 0

    /** When set, `disconnect()` waits for it. */
    var disconnectGate: CompletableDeferred<Unit>? = null

    /** Fails the next [sendFailures] sends with [sendError], then delivers normally. */
    var sendError: Throwable? = null
    var sendFailures = 0

    /** When set, a send waits for it: a connection that is being restored. */
    var sendGate: CompletableDeferred<Unit>? = null

    /** When set, `connect()` waits for it. */
    var connectGate: CompletableDeferred<Unit>? = null

    /** How long `connect()` takes. It then returns from the clock, as a room's connect returns from the main looper. */
    var connectMillis = 0L

    override suspend fun connect(sessionToken: SessionToken, options: TransportConnectOptions) {
        callbacks = options.callbacks
        connectOptions = options
        if (connectMillis > 0) delay(connectMillis)
        connectGate?.await()
        connectError?.let { throw it }
    }

    override suspend fun disconnect() {
        disconnectCalls += 1
        disconnectGate?.await()
        disconnectError?.let { throw it }
    }

    override suspend fun setMicEnabled(enabled: Boolean) {
        micGate?.await()
        micError?.let { throw it }
        micEnabled = enabled
    }

    override suspend fun sendClientEvent(message: JsonObject) {
        if (sendFailures > 0) {
            sendFailures -= 1
            throw sendError ?: IOException("send failed")
        }
        sendGate?.await()
        sent.add(message)
    }

    fun agent(message: JsonObject) = callbacks!!.onAgentEvent(message)
    fun agentState(state: String) = callbacks!!.onAgentState(state)
    fun ready() = callbacks!!.onAgentReady()
    fun state(state: TransportConnectionState, reason: String? = null) = callbacks!!.onConnectionState(state, reason)
    fun transcription(segmentId: String, role: com.fishaudio.agent.MessageRole, text: String, isFinal: Boolean) =
        callbacks!!.onTranscription(TranscriptionSegmentUpdate(segmentId, role, text, isFinal))
}

// ---- PCM ----

internal const val TEST_SAMPLE_RATE = 48_000

/**
 * 16-bit little-endian PCM as a transport delivers it: the buffer itself is
 * left in Java's default byte order, which is not the samples' order.
 */
internal fun pcm(samples: ShortArray): ByteBuffer {
    val bytes = ByteBuffer.allocate(samples.size * 2)
    samples.forEach { sample ->
        bytes.put((sample.toInt() and 0xFF).toByte())
        bytes.put((sample.toInt() shr 8).toByte())
    }
    bytes.flip()
    return bytes
}

/** [millis] ms of a 1 kHz sine wave whose peak is [amplitude] of full scale, mono. Whole periods when [millis] is whole. */
internal fun sine(amplitude: Double, millis: Int = 10, sampleRate: Int = TEST_SAMPLE_RATE): ByteBuffer =
    pcm(ShortArray(sampleRate * millis / 1000) { index ->
        (amplitude * Short.MAX_VALUE * sin(2 * PI * 1000 * index / sampleRate)).roundToInt().toShort()
    })

/** A call's audio the test feeds by hand. */
internal class FakeCallAudio : CallAudio {
    val agentListeners = ArrayList<PcmListener>()

    /** How many times the agent's audio was tapped, over the whole call. */
    var agentTaps = 0

    override fun addAgentAudioListener(listener: PcmListener) {
        agentTaps += 1
        agentListeners.add(listener)
    }

    override fun removeAgentAudioListener(listener: PcmListener) {
        agentListeners.remove(listener)
    }

    val microphoneListeners = ArrayList<PcmListener>()

    /** How many times the microphone's audio was tapped, over the whole call. */
    var microphoneTaps = 0

    override fun addMicrophoneAudioListener(listener: PcmListener) {
        microphoneTaps += 1
        microphoneListeners.add(listener)
    }

    override fun removeMicrophoneAudioListener(listener: PcmListener) {
        microphoneListeners.remove(listener)
    }

    /** Who this call tells about speech into a muted microphone. `null` when nobody asked. */
    var listenerForMutedSpeech: ((Float) -> Unit)? = null
        private set

    /** How many times a listener for muted speech was set, `null` included. */
    var mutedSpeechListenerChanges = 0

    override fun setMutedSpeechListener(listener: ((level: Float) -> Unit)?) {
        mutedSpeechListenerChanges += 1
        listenerForMutedSpeech = listener
    }

    /** The transport heard speech in a microphone it holds silent, as it would report it: on the main dispatcher. */
    fun reportsMutedSpeech(level: Float) {
        listenerForMutedSpeech?.invoke(level)
    }

    /** Every volume this call was given for the agent, in order. */
    val agentVolumes = ArrayList<Float>()

    override fun setAgentVolume(volume: Float) {
        agentVolumes.add(volume)
    }

    /**
     * The agent's voice for [millis] ms, in 10 ms buffers as WebRTC delivers
     * them. Amplitude 0 is silence. As with WebRTC, listeners get the audio
     * as it arrived, whatever the volume.
     */
    fun agentSpeaks(amplitude: Double, millis: Int = 30) = deliver(agentListeners, amplitude, millis)

    /**
     * Sound at the microphone for [millis] ms. As on a phone, it is captured
     * whether or not the call has the microphone muted.
     */
    fun userSpeaks(amplitude: Double, millis: Int = 30) = deliver(microphoneListeners, amplitude, millis)

    private fun deliver(listeners: List<PcmListener>, amplitude: Double, millis: Int) {
        repeat(millis / 10) {
            listeners.toList().forEach { it.onPcm(sine(amplitude), TEST_SAMPLE_RATE, 1) }
        }
    }
}

/** A call's audio session, faked: what was asked of it, in order. */
internal class FakeCallAudioSession : CallAudioSession {
    val asked = ArrayList<String>()
    private var listener: AudioSessionListener? = null

    override fun start(route: AudioOutputRoute, listener: AudioSessionListener) {
        asked.add("start $route")
        this.listener = listener
    }

    private fun started(): AudioSessionListener = checkNotNull(listener) { "the audio session was not started" }

    /** The session tells the call's routes, as it does when it has them and when they change. */
    fun report(active: AudioOutputRoute?, vararg available: AudioOutputRoute) {
        started().onRoutes(AudioRoutes(active, linkedSetOf(*available)))
    }

    /** Another app takes the audio for a while, or Android answers the call's request with "later". */
    fun waitForFocus() = started().onWaitingForFocus(true)

    /** The call has the audio again, or lost it for good: it waits no longer. */
    fun stopWaitingForFocus() = started().onWaitingForFocus(false)

    override fun route(route: AudioOutputRoute) {
        asked.add("route $route")
    }

    override fun end() {
        asked.add("end")
    }
}

/**
 * A plugin that hands out [FakeTransport]s. By default it stands in for the
 * transport that [validToken] names.
 */
internal class FakeTransportPlugin(override val name: String = "livekit") : TransportPlugin {
    /** One per call, in order. Set [nextTransport] to prepare the next call's transport before it starts. */
    val transports = ArrayList<FakeTransport>()
    var nextTransport = FakeTransport()

    /** The capture options each call started with, in order. This plugin captures nothing and does nothing with them. */
    val captures = ArrayList<CaptureOptions>()

    /** One per call, in order. With [offersAudio] off, calls get none: a transport without access to PCM. */
    val audios = ArrayList<FakeCallAudio>()
    var offersAudio = true

    override fun createTransport(capture: CaptureOptions): CallTransport {
        val created = nextTransport
        nextTransport = FakeTransport()
        transports.add(created)
        captures.add(capture)
        val audio = if (offersAudio) FakeCallAudio().also(audios::add) else null
        return CallTransport(created, audio)
    }
}

internal class CapturedRequest(val url: String, val headers: Map<String, String>, val body: String)

/** Answers the session request with a fixed response, or fails like a dead network. */
internal class FakeHttp(
    private val status: Int = 201,
    private val body: String = """{"transport":"livekit","session_id":"sess-http","livekit_url":"wss://x","token":"t"}""",
    private val networkError: Boolean = false,
) : HttpClient {
    val requests = ArrayList<CapturedRequest>()

    /** When set, a request waits for it: a slow network. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun post(url: String, headers: Map<String, String>, body: String): HttpResponse {
        requests.add(CapturedRequest(url, headers, body))
        gate?.await()
        if (networkError) throw IOException("no route to host")
        return HttpResponse(status, this.body)
    }
}

internal const val TEST_SDK_HEADER = "agent-android/test"
internal const val TEST_TIMEZONE = "Asia/Tokyo"

internal fun resolver(
    http: HttpClient = FakeHttp(),
    transports: TransportRegistry = TransportRegistry(listOf(FakeTransportPlugin())),
): SessionTokenResolver = SessionTokenResolver(
    http,
    now = { NOW_MS },
    clientTimezone = { TEST_TIMEZONE },
    sdkHeader = TEST_SDK_HEADER,
    transports = transports,
)

/** A session wired to a [FakeTransport], with its events collected. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SessionHarness(private val scope: TestScope) {
    val transport = FakeTransport()
    val events = ArrayList<ConversationEvent>()
    lateinit var session: AgentSession

    private val dependencies = SessionDependencies(
        createTransport = { transport },
        tokens = resolver(),
        // Cancelled when the test ends, so timers left running do not hang it.
        scope = scope.backgroundScope,
        onEvent = { events.add(it) },
    )

    /** Starts a session. With [agentReady], the agent joins and announces it is ready, as a current runtime does. */
    suspend fun start(
        options: SessionOptions = SessionOptions(),
        auth: SessionAuth = SessionAuth.Token(validToken()),
        agentReady: Boolean = true,
    ): AgentSession {
        session = AgentSession.start(auth, options, dependencies)
        if (agentReady) {
            transport.agentState("initializing")
            transport.ready()
        }
        settle()
        return session
    }

    /** Runs everything that is ready to run now, without moving the clock. */
    fun settle() = scope.runCurrent()

    /** Events seen since the last call. */
    fun takeEvents(): List<ConversationEvent> = events.toList().also { events.clear() }

    fun toolResults(): List<JsonObject> = transport.sent.filter { it.string("type") == "client_tool.result" }
}

// ---- JSON comparison ----

/** Structural equality. Numbers compare by value, so `21` and `21.0` are the same. */
internal fun sameJson(expected: JsonElement, actual: JsonElement): Boolean = when {
    expected is JsonNull || actual is JsonNull -> expected is JsonNull && actual is JsonNull
    expected is JsonObject && actual is JsonObject ->
        expected.keys == actual.keys && expected.all { (key, value) -> sameJson(value, actual.getValue(key)) }
    expected is JsonArray && actual is JsonArray ->
        expected.size == actual.size && expected.indices.all { sameJson(expected[it], actual[it]) }
    expected is JsonPrimitive && actual is JsonPrimitive ->
        if (expected.isString || actual.isString) {
            expected.isString && actual.isString && expected.content == actual.content
        } else {
            val a = expected.doubleOrNull
            val b = actual.doubleOrNull
            if (a != null && b != null) a == b else expected.content == actual.content
        }
    else -> false
}

internal fun assertSameJson(expected: JsonElement, actual: JsonElement, what: String = "JSON") {
    if (!sameJson(expected, actual)) {
        throw AssertionError("$what differs.\n  expected: $expected\n  actual:   $actual")
    }
}

/** An event in the shape the shared fixtures use: the TypeScript event name and its payload. */
internal fun ConversationEvent.toFixture(): Pair<String, JsonElement> = when (this) {
    is ConversationEvent.Connect -> "connect" to buildJsonObject { put("sessionId", sessionId) }
    is ConversationEvent.Disconnect -> "disconnect" to buildJsonObject { put("reason", reason.value) }
    is ConversationEvent.StatusChange -> "statusChange" to JsonPrimitive(status.name.lowercase())
    is ConversationEvent.ModeChange -> "modeChange" to JsonPrimitive(mode.name.lowercase())
    is ConversationEvent.UserTranscript -> "userTranscript" to buildJsonObject {
        put("segmentId", segmentId)
        put("text", text)
        put("final", isFinal)
    }
    is ConversationEvent.AgentResponseDelta -> "agentResponseDelta" to buildJsonObject {
        put("segmentId", segmentId)
        put("delta", delta)
        put("text", text)
    }
    is ConversationEvent.AgentResponse -> "agentResponse" to buildJsonObject {
        put("segmentId", segmentId)
        put("text", text)
    }
    is ConversationEvent.Message -> "message" to buildJsonObject {
        put("role", role.name.lowercase())
        put("text", text)
    }
    is ConversationEvent.ToolCallStarted -> "toolCallStarted" to buildJsonObject {
        put("callId", callId)
        put("toolName", toolName)
        put("source", source.value)
        put("input", input)
        put("inputTruncated", inputTruncated)
    }
    is ConversationEvent.ToolCallCompleted -> "toolCallCompleted" to buildJsonObject {
        put("callId", callId)
        put("toolName", toolName)
        put("source", source.value)
        put("output", output)
        put("outputTruncated", outputTruncated)
    }
    is ConversationEvent.ToolCallFailed -> "toolCallFailed" to buildJsonObject {
        put("callId", callId)
        put("toolName", toolName)
        put("source", source.value)
        put("error", error)
        httpStatus?.let { put("httpStatus", it) }
    }
    is ConversationEvent.Error -> "error" to buildJsonObject {
        put("code", error.code.value)
        error.stage?.let { put("stage", it.value) }
        error.recovered?.let { put("recovered", it) }
    }
    else -> error("No fixture shape for $this")
}
