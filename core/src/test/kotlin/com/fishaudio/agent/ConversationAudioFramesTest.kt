package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.internal.FakeCallAudio
import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.transport.DisconnectReasons
import com.fishaudio.agent.internal.transport.PcmListener
import com.fishaudio.agent.internal.transport.TransportConnectionState
import com.fishaudio.agent.internal.validToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * `Conversation.setAgentAudioFrameListener` and
 * `Conversation.setMicrophoneAudioFrameListener`: one stream of a call's audio
 * handed to a listener. Both follow the same rules, so every test here runs
 * once for each. What only the microphone's does is in
 * [ConversationMicrophoneFramesTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ConversationAudioFramesTest(private val stream: Stream) {
    /** One side of the call: its frame listener on `Conversation`, and its audio on the fake. */
    enum class Stream(
        internal val listenTo: (Conversation, AudioFrameListener?) -> Unit,
        internal val level: (Conversation) -> StateFlow<Float>,
        internal val sound: (FakeCallAudio, amplitude: Double, millis: Int) -> Unit,
        internal val otherSound: (FakeCallAudio, amplitude: Double, millis: Int) -> Unit,
        internal val listeners: (FakeCallAudio) -> List<PcmListener>,
        internal val taps: (FakeCallAudio) -> Int,
    ) {
        AGENT(
            Conversation::setAgentAudioFrameListener,
            Conversation::outputLevel,
            FakeCallAudio::agentSpeaks,
            FakeCallAudio::userSpeaks,
            FakeCallAudio::agentListeners,
            FakeCallAudio::agentTaps,
        ),
        MICROPHONE(
            Conversation::setMicrophoneAudioFrameListener,
            Conversation::inputLevel,
            FakeCallAudio::userSpeaks,
            FakeCallAudio::agentSpeaks,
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

    /** Counts the frames a listener got. Each is 10 ms. */
    private class Counter : AudioFrameListener {
        var frames = 0
        override fun onAudioFrame(frame: com.fishaudio.agent.audio.AudioFrame) {
            frames += 1
        }
    }

    private fun FakeCallAudio.sounds(millis: Int = 30) = stream.sound(this, 0.5, millis)

    @Test
    fun `a listener set before a call gets that call's audio and the next call's`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        runCurrent()

        conversation.startSession(auth)
        environment.audio.sounds(millis = 30)
        assertEquals("from the call's first audio", 3, counter.frames)
        conversation.endSession()

        conversation.startSession(auth)
        environment.audio.sounds(millis = 20)
        assertEquals(5, counter.frames)
    }

    @Test
    fun `audio that arrives while the call is still connecting reaches the listener`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async { conversation.startSession(auth) }
        runCurrent()
        assertEquals(ConversationStatus.CONNECTING, conversation.status.value)

        // A recording must not lose the first words.
        environment.audio.sounds(millis = 20)
        assertEquals(2, counter.frames)

        environment.transport.connectGate!!.complete(Unit)
        start.await()
        environment.audio.sounds(millis = 10)
        assertEquals(3, counter.frames)
    }

    @Test
    fun `no callback arrives after a start was hung up`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        environment.nextTransport.connectGate = CompletableDeferred()
        val start = async(SupervisorJob()) { conversation.startSession(auth) }
        runCurrent()
        val audio = environment.audio

        conversation.endSession()
        audio.sounds()
        assertEquals(0, counter.frames)
        assertTrue(runCatching { start.await() }.isFailure)
    }

    @Test
    fun `a listener set during a call gets the audio from then on`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        environment.audio.sounds()

        val counter = Counter()
        stream.listenTo(conversation, counter)
        runCurrent()
        environment.audio.sounds(millis = 20)
        assertEquals(2, counter.frames)
    }

    @Test
    fun `a frame carries the audio's format`() = runTest {
        val (conversation, environment) = conversation()
        var seen = ""
        var bytes = 0
        stream.listenTo(conversation) { frame ->
            seen = frame.toString()
            bytes = frame.buffer.remaining()
        }
        conversation.startSession(auth)
        environment.audio.sounds(millis = 10)
        assertEquals("AudioFrame(sampleRate=48000, channelCount=1, sampleCount=480)", seen)
        assertEquals(960, bytes)
    }

    @Test
    fun `with no listener the call's audio is not touched`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        runCurrent()
        environment.audio.sounds()
        assertEquals(0, stream.taps(environment.audio))

        // A listener, and then none again.
        stream.listenTo(conversation, Counter())
        runCurrent()
        assertEquals(1, stream.listeners(environment.audio).size)
        stream.listenTo(conversation, null)
        runCurrent()
        assertEquals(0, stream.listeners(environment.audio).size)
    }

    @Test
    fun `a cleared listener is not called, from the moment the call returns`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        conversation.startSession(auth)
        environment.audio.sounds(millis = 10)

        stream.listenTo(conversation, null)
        // Before anything else has run: the call's audio still delivers.
        environment.audio.sounds()
        assertEquals(1, counter.frames)
    }

    @Test
    fun `a new listener replaces the one before`() = runTest {
        val (conversation, environment) = conversation()
        val first = Counter()
        val second = Counter()
        stream.listenTo(conversation, first)
        conversation.startSession(auth)
        environment.audio.sounds(millis = 10)

        stream.listenTo(conversation, second)
        environment.audio.sounds(millis = 20)
        runCurrent()
        environment.audio.sounds(millis = 20)
        assertEquals(1, first.frames)
        assertEquals(4, second.frames)
        assertEquals("one listener, tapped once", 1, stream.taps(environment.audio))
    }

    @Test
    fun `no callback arrives after endSession has returned`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        conversation.startSession(auth)
        val audio = environment.audio
        audio.sounds(millis = 10)

        conversation.endSession()
        // Before anything else has run, and whatever the ended call's audio still delivers.
        assertEquals(0, stream.listeners(audio).size)
        audio.sounds()
        assertEquals(1, counter.frames)
    }

    @Test
    fun `no callback arrives after the other side ended the call`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        conversation.startSession(auth)
        val audio = environment.audio

        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        runCurrent()
        assertEquals(ConversationStatus.ENDED, conversation.status.value)
        audio.sounds()
        assertEquals(0, counter.frames)
    }

    @Test
    fun `a listener that throws does not end the call and goes on being called`() = runTest {
        val (conversation, environment) = conversation()
        var calls = 0
        stream.listenTo(conversation) {
            calls += 1
            throw IllegalStateException("the app's listener")
        }
        conversation.startSession(auth)
        environment.audio.sounds(millis = 30)
        runCurrent()
        assertEquals(3, calls)
        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
    }

    @Test
    fun `with a transport that offers no call audio a listener is never called and nothing throws`() = runTest {
        val (conversation, environment) = conversation()
        environment.offersAudio = false
        val counter = Counter()
        stream.listenTo(conversation, counter)
        conversation.startSession(auth)
        runCurrent()
        stream.listenTo(conversation, null)
        stream.listenTo(conversation, counter)
        runCurrent()
        conversation.endSession()
        assertEquals(0, counter.frames)
    }

    @Test
    fun `a listener gets its own side of the call only`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        conversation.startSession(auth)
        stream.otherSound(environment.audio, 0.5, 30)
        assertEquals(0, counter.frames)
    }

    @Test
    fun `frames and the level are taken from the same audio side by side`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        stream.listenTo(conversation, counter)
        backgroundScope.launch { stream.level(conversation).collect {} }
        conversation.startSession(auth)
        runCurrent()

        stream.sound(environment.audio, 1.0, 30)
        runCurrent()
        assertEquals(3, counter.frames)
        assertEquals(0.7071f, stream.level(conversation).value, 0.001f)

        stream.listenTo(conversation, null)
        runCurrent()
        stream.sound(environment.audio, 0.5, 30)
        runCurrent()
        assertEquals("the level goes on without the listener", 0.3536f, stream.level(conversation).value, 0.001f)
        assertTrue(counter.frames == 3)
    }

    @Test
    fun `setting a listener on a closed conversation does nothing and does not throw`() = runTest {
        val (conversation, _) = conversation()
        conversation.close()
        stream.listenTo(conversation, Counter())
        stream.listenTo(conversation, null)
        runCurrent()
    }
}
