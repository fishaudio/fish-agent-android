package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioFrame
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.validToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What only the microphone's frame listener does: it is not called for a muted microphone. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationMicrophoneFramesTest {
    private val auth = SessionAuth.Token(validToken())

    @After
    fun releaseTheCallSlot() = CallSlot.clearForTests()

    private fun TestScope.conversation(detection: Boolean = false): Pair<Conversation, FakeEnvironment> {
        val environment = FakeEnvironment(this)
        val options = ConversationOptions { mutedSpeechDetection = detection }
        return Conversation(SessionOptions(), options, environment) to environment
    }

    private class Counter : AudioFrameListener {
        var frames = 0
        override fun onAudioFrame(frame: AudioFrame) {
            frames += 1
        }
    }

    @Test
    fun `a muted microphone is not handed out, with or without muted-speech detection`() = runTest {
        for (detection in listOf(false, true)) {
            CallSlot.clearForTests()
            val (conversation, environment) = conversation(detection)
            val microphone = Counter()
            conversation.setMicrophoneAudioFrameListener(microphone)
            conversation.startSession(auth)
            environment.audio.userSpeaks(amplitude = 0.5, millis = 10)
            assertEquals(1, microphone.frames)

            conversation.setMicMuted(true)
            // From the moment the mute returns. The phone goes on capturing.
            assertEquals("detection=$detection", 0, environment.audio.microphoneListeners.size)
            environment.audio.userSpeaks(amplitude = 0.5)
            assertEquals("detection=$detection", 1, microphone.frames)

            conversation.setMicMuted(false)
            environment.audio.userSpeaks(amplitude = 0.5, millis = 20)
            assertEquals("detection=$detection", 3, microphone.frames)
            conversation.endSession()
        }
    }

    @Test
    fun `the agent's frames go on while the microphone is muted`() = runTest {
        val (conversation, environment) = conversation()
        val agent = Counter()
        conversation.setAgentAudioFrameListener(agent)
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        environment.audio.agentSpeaks(amplitude = 0.5, millis = 30)
        assertEquals(3, agent.frames)
    }

    @Test
    fun `a call started without the microphone hands out nothing until the first unmute`() = runTest {
        val (conversation, environment) = conversation()
        val counter = Counter()
        conversation.setMicrophoneAudioFrameListener(counter)
        conversation.startSession(auth) { microphone = false }
        runCurrent()
        assertTrue(conversation.micMuted.value)
        assertEquals(0, environment.audio.microphoneListeners.size)
        environment.audio.userSpeaks(amplitude = 0.5)
        assertEquals(0, counter.frames)

        conversation.setMicMuted(false)
        environment.audio.userSpeaks(amplitude = 0.5, millis = 10)
        assertEquals(1, counter.frames)
    }

    @Test
    fun `a listener set while muted is called from the unmute on`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        val microphone = Counter()
        conversation.setMicrophoneAudioFrameListener(microphone)
        runCurrent()
        environment.audio.userSpeaks(amplitude = 0.5)
        assertEquals(0, microphone.frames)

        conversation.setMicMuted(false)
        environment.audio.userSpeaks(amplitude = 0.5, millis = 10)
        assertEquals(1, microphone.frames)
    }

    @Test
    fun `a call that ended muted does not keep the next call's microphone from its listener`() = runTest {
        val (conversation, environment) = conversation()
        val microphone = Counter()
        conversation.setMicrophoneAudioFrameListener(microphone)
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        conversation.endSession()

        conversation.startSession(auth)
        environment.audio.userSpeaks(amplitude = 0.5, millis = 10)
        assertEquals(1, microphone.frames)
    }
}
