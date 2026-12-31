package com.fishaudio.agent

import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.validToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What `Conversation.inputLevel` does on top of the rules both levels share
 * (see [ConversationAudioLevelTest]): it reads 0 while the microphone is
 * muted, and it is a different stream from the agent's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationInputLevelTest {
    private val auth = SessionAuth.Token(validToken())

    @After
    fun releaseTheCallSlot() = CallSlot.clearForTests()

    private fun TestScope.conversation(): Pair<Conversation, FakeEnvironment> {
        val environment = FakeEnvironment(this)
        return Conversation(SessionOptions(), ConversationOptions(), environment) to environment
    }

    private fun TestScope.meterTheMicrophone(conversation: Conversation, seen: MutableList<Float> = ArrayList()) {
        backgroundScope.launch { conversation.inputLevel.collect { seen.add(it) } }
        runCurrent()
    }

    @Test
    fun `the microphone of a held call reads 0 and is not listened to`() = runTest {
        val (conversation, environment) = conversation()
        meterTheMicrophone(conversation)
        conversation.startSession(auth)
        runCurrent()
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0.7071f, conversation.inputLevel.value, 0.001f)

        // Another app has the audio for a while: the agent does not hear the user.
        environment.audioSessions.single().waitForFocus()
        runCurrent()
        assertEquals("at once, not after a silence", 0f, conversation.inputLevel.value)
        assertEquals(0, environment.audio.microphoneListeners.size)
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0f, conversation.inputLevel.value)

        environment.audioSessions.single().stopWaitingForFocus()
        runCurrent()
        environment.audio.userSpeaks(amplitude = 0.5)
        runCurrent()
        assertEquals(0.3536f, conversation.inputLevel.value, 0.001f)
    }

    @Test
    fun `a muted microphone reads 0 and is not listened to`() = runTest {
        val (conversation, environment) = conversation()
        meterTheMicrophone(conversation)
        conversation.startSession(auth)
        runCurrent()
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0.7071f, conversation.inputLevel.value, 0.001f)

        conversation.setMicMuted(true)
        runCurrent()
        assertEquals("at once, not after a silence", 0f, conversation.inputLevel.value)
        assertEquals("nothing listens to a muted microphone", 0, environment.audio.microphoneListeners.size)
        // The phone goes on capturing while the call has the microphone muted.
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0f, conversation.inputLevel.value)

        conversation.setMicMuted(false)
        runCurrent()
        assertEquals(1, environment.audio.microphoneListeners.size)
        environment.audio.userSpeaks(amplitude = 0.5)
        runCurrent()
        assertEquals(0.3536f, conversation.inputLevel.value, 0.001f)
    }

    @Test
    fun `a call started without the microphone reads 0 until the first unmute`() = runTest {
        val (conversation, environment) = conversation()
        val seen = ArrayList<Float>()
        meterTheMicrophone(conversation, seen)
        conversation.startSession(auth) { microphone = false }
        runCurrent()
        assertTrue(conversation.micMuted.value)
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(listOf(0f), seen)
        assertEquals(0, environment.audio.microphoneListeners.size)

        conversation.setMicMuted(false)
        runCurrent()
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0.7071f, conversation.inputLevel.value, 0.001f)
    }

    @Test
    fun `the microphone's level and the agent's level are measured apart`() = runTest {
        val (conversation, environment) = conversation()
        meterTheMicrophone(conversation)
        backgroundScope.launch { conversation.outputLevel.collect {} }
        conversation.startSession(auth)
        runCurrent()

        environment.audio.agentSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0.7071f, conversation.outputLevel.value, 0.001f)
        assertEquals("the agent's voice is not the microphone's level", 0f, conversation.inputLevel.value)

        environment.audio.userSpeaks(amplitude = 0.5)
        runCurrent()
        assertEquals(0.3536f, conversation.inputLevel.value, 0.001f)
        assertEquals("and the user's is not the agent's", 0.7071f, conversation.outputLevel.value, 0.001f)
    }

    @Test
    fun `muting leaves the agent's level alone`() = runTest {
        val (conversation, environment) = conversation()
        backgroundScope.launch { conversation.outputLevel.collect {} }
        conversation.startSession(auth)
        runCurrent()
        conversation.setMicMuted(true)
        runCurrent()

        environment.audio.agentSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0.7071f, conversation.outputLevel.value, 0.001f)
        assertEquals(1, environment.audio.agentListeners.size)
    }
}
