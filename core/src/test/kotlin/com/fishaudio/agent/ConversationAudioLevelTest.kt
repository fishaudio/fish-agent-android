package com.fishaudio.agent

import com.fishaudio.agent.internal.FakeCallAudio
import com.fishaudio.agent.internal.audio.MeasuredLevel
import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.transport.DisconnectReasons
import com.fishaudio.agent.internal.transport.PcmListener
import com.fishaudio.agent.internal.transport.TransportConnectionState
import com.fishaudio.agent.internal.validToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * `Conversation.outputLevel` and `Conversation.inputLevel`: one stream of a
 * call's audio as a level. Both follow the same rules, so every test here runs
 * once for each. What only the microphone's level does is in
 * [ConversationInputLevelTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ConversationAudioLevelTest(private val stream: Stream) {
    /** One side of the call: its level on `Conversation`, and its audio on the fake. */
    enum class Stream(
        internal val level: (Conversation) -> StateFlow<Float>,
        internal val sound: (FakeCallAudio, amplitude: Double, millis: Int) -> Unit,
        internal val listeners: (FakeCallAudio) -> List<PcmListener>,
        internal val taps: (FakeCallAudio) -> Int,
    ) {
        AGENT(Conversation::outputLevel, FakeCallAudio::agentSpeaks, FakeCallAudio::agentListeners, FakeCallAudio::agentTaps),
        MICROPHONE(
            Conversation::inputLevel,
            FakeCallAudio::userSpeaks,
            FakeCallAudio::microphoneListeners,
            FakeCallAudio::microphoneTaps,
        ),
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun streams(): List<Stream> = Stream.entries
    }

    private val auth = SessionAuth.Token(validToken())

    @After
    fun releaseTheCallSlot() = CallSlot.clearForTests()

    private fun TestScope.conversation(): Pair<Conversation, FakeEnvironment> {
        val environment = FakeEnvironment(this)
        return Conversation(SessionOptions(), ConversationOptions(), environment) to environment
    }

    /** Starts a call and lets everything that follows the start settle, as it has long before any audio arrives. */
    private suspend fun TestScope.startCall(conversation: Conversation) {
        conversation.startSession(auth)
        runCurrent()
    }

    /** Collects the level as an app's meter would, and keeps every value it saw. */
    private fun TestScope.meter(conversation: Conversation, seen: MutableList<Float> = ArrayList()): Job {
        val job = backgroundScope.launch { stream.level(conversation).collect { seen.add(it) } }
        runCurrent()
        return job
    }

    private val Conversation.level: Float get() = stream.level(this).value
    private fun FakeEnvironment.sound(amplitude: Double, millis: Int = 30) = stream.sound(audio, amplitude, millis)
    private val FakeCallAudio.listeners: Int get() = stream.listeners(this).size
    private val FakeCallAudio.taps: Int get() = stream.taps(this)

    @Test
    fun `the level is 0 without a call`() = runTest {
        val (conversation, _) = conversation()
        assertEquals(0f, conversation.level)
        meter(conversation)
        assertEquals(0f, conversation.level)
    }

    @Test
    fun `the level moves with the sound and returns to 0 when it stops`() = runTest {
        val (conversation, environment) = conversation()
        meter(conversation)
        startCall(conversation)

        environment.sound(amplitude = 1.0)
        runCurrent()
        assertEquals(0.7071f, conversation.level, 0.001f)

        environment.sound(amplitude = 0.25)
        runCurrent()
        assertEquals(0.1768f, conversation.level, 0.001f)

        // A quiet stream still delivers audio: silence.
        environment.sound(amplitude = 0.0)
        runCurrent()
        assertEquals(0f, conversation.level)
    }

    @Test
    fun `audio that stops arriving reads as silence`() = runTest {
        val (conversation, environment) = conversation()
        meter(conversation)
        startCall(conversation)
        environment.sound(amplitude = 1.0)
        runCurrent()

        advanceTimeBy(MeasuredLevel.SILENCE_AFTER_MS - 1)
        runCurrent()
        assertEquals("a short gap is not silence", 0.7071f, conversation.level, 0.001f)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(0f, conversation.level)

        environment.sound(amplitude = 1.0)
        runCurrent()
        assertEquals("and it picks up again", 0.7071f, conversation.level, 0.001f)
    }

    @Test
    fun `the level returns to 0 when the call ends, and the audio is let go`() = runTest {
        val (conversation, environment) = conversation()
        meter(conversation)
        startCall(conversation)
        environment.sound(amplitude = 1.0)
        runCurrent()
        assertTrue(conversation.level > 0f)

        conversation.endSession()
        runCurrent()
        assertEquals(0f, conversation.level)
        assertEquals(0, environment.audio.listeners)
    }

    @Test
    fun `a call that the other side ends also takes the level to 0`() = runTest {
        val (conversation, environment) = conversation()
        meter(conversation)
        startCall(conversation)
        environment.sound(amplitude = 1.0)
        runCurrent()

        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        runCurrent()
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        assertEquals(0f, conversation.level)
        assertEquals(0, environment.audio.listeners)
    }

    @Test
    fun `nothing is measured while nobody collects the level`() = runTest {
        val (conversation, environment) = conversation()
        startCall(conversation)
        assertEquals("a call alone taps nothing", 0, environment.audio.taps)
        environment.sound(amplitude = 1.0)
        runCurrent()
        assertEquals("and reading the value starts nothing", 0f, conversation.level)
        assertEquals(0, environment.audio.taps)

        val first = meter(conversation)
        val second = meter(conversation)
        assertEquals("two collectors share one tap", 1, environment.audio.taps)
        assertEquals(1, environment.audio.listeners)
        environment.sound(amplitude = 1.0)
        runCurrent()
        assertTrue(conversation.level > 0f)

        first.cancelAndJoin()
        runCurrent()
        assertEquals("one collector is still there", 1, environment.audio.listeners)
        second.cancelAndJoin()
        runCurrent()
        assertEquals("the last collector left: the audio is let go", 0, environment.audio.listeners)
        assertEquals(0f, conversation.level)

        meter(conversation)
        assertEquals("and a new collector taps it again", 2, environment.audio.taps)
        assertEquals(1, environment.audio.listeners)
    }

    @Test
    fun `a collector that was there before the call measures the call`() = runTest {
        val (conversation, environment) = conversation()
        meter(conversation)
        startCall(conversation)
        assertEquals(1, environment.audio.taps)

        conversation.endSession()
        startCall(conversation)
        assertEquals("each call's audio is tapped once", listOf(1, 1), environment.audios.map { it.taps })
        assertEquals("the ended call's audio is let go", listOf(0, 1), environment.audios.map { it.listeners })
        environment.sound(amplitude = 0.5)
        runCurrent()
        assertEquals(0.3536f, conversation.level, 0.001f)
    }

    @Test
    fun `the level changes at least 20 times a second`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<Float>()
        meter(conversation, seen)
        startCall(conversation)
        seen.clear()

        // One second of sound whose loudness keeps changing, in real time.
        repeat(100) { buffer ->
            environment.sound(amplitude = 0.1 + 0.008 * buffer, millis = 10)
            advanceTimeBy(10)
            runCurrent()
        }
        assertTrue("saw ${seen.size} levels in one second", seen.size >= 20)
        assertTrue("every one a level", seen.all { it > 0f && it <= 1f })
    }

    @Test
    fun `with a transport that offers no call audio the level stays at 0`() = runTest {
        val (conversation, environment) = conversation()
        environment.offersAudio = false
        val seen = ArrayList<Float>()
        meter(conversation, seen)

        startCall(conversation)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        conversation.endSession()
        runCurrent()

        assertEquals(listOf(0f), seen)
        assertTrue(environment.audios.isEmpty())
    }

    @Test
    fun `a start that fails leaves no audio behind`() = runTest {
        val (conversation, environment) = conversation()
        meter(conversation)
        environment.nextTransport.connectError = java.io.IOException("ice failed")
        runCatching { conversation.startSession(auth) }
        runCurrent()
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        assertEquals(0, environment.audio.listeners)
        assertEquals(0f, conversation.level)
    }
}
