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

/** `Conversation.setOutputVolume`: how loud the agent plays, as a gain the call's audio is given. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationOutputVolumeTest {
    private val auth = SessionAuth.Token(validToken())

    @After
    fun releaseTheCallSlot() = CallSlot.clearForTests()

    private fun TestScope.conversation(): Pair<Conversation, FakeEnvironment> {
        val environment = FakeEnvironment(this)
        return Conversation(SessionOptions(), ConversationOptions(), environment) to environment
    }

    @Test
    fun `the volume starts at 1 and a call plays at it`() = runTest {
        val (conversation, environment) = conversation()
        assertEquals(1f, conversation.outputVolume.value)
        conversation.startSession(auth)
        assertEquals(listOf(1f), environment.audio.agentVolumes)
    }

    @Test
    fun `a volume set before a call is that call's volume from its start, and the next call's`() = runTest {
        val (conversation, environment) = conversation()
        conversation.setOutputVolume(0.3f)
        assertEquals("the flow has it when the setter returns", 0.3f, conversation.outputVolume.value)
        runCurrent()
        assertTrue("there is no call to apply it to", environment.audios.isEmpty())

        conversation.startSession(auth)
        assertEquals("never another volume first", listOf(0.3f), environment.audio.agentVolumes)

        conversation.endSession()
        conversation.startSession(auth)
        assertEquals(2, environment.audios.size)
        assertEquals(listOf(0.3f), environment.audio.agentVolumes)
        assertEquals(0.3f, conversation.outputVolume.value)
    }

    @Test
    fun `a volume set during a call reaches the call`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)

        conversation.setOutputVolume(0.5f)
        assertEquals(0.5f, conversation.outputVolume.value)
        runCurrent()
        assertEquals(listOf(1f, 0.5f), environment.audio.agentVolumes)

        conversation.setOutputVolume(0f)
        runCurrent()
        assertEquals(0f, environment.audio.agentVolumes.last())
        assertEquals(0f, conversation.outputVolume.value)
    }

    @Test
    fun `values outside 0 to 1 are brought into the range`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)

        conversation.setOutputVolume(1.5f)
        assertEquals(1f, conversation.outputVolume.value)
        conversation.setOutputVolume(-0.2f)
        assertEquals(0f, conversation.outputVolume.value)
        conversation.setOutputVolume(Float.POSITIVE_INFINITY)
        assertEquals(1f, conversation.outputVolume.value)
        conversation.setOutputVolume(Float.NEGATIVE_INFINITY)
        assertEquals(0f, conversation.outputVolume.value)
        runCurrent()
        assertTrue("the call only ever gets a gain from 0 to 1", environment.audio.agentVolumes.all { it in 0f..1f })
        assertEquals(0f, environment.audio.agentVolumes.last())
    }

    @Test
    fun `a volume that is not a number is refused and changes nothing`() = runTest {
        val (conversation, environment) = conversation()
        conversation.setOutputVolume(0.4f)
        conversation.startSession(auth)

        val error = runCatching { conversation.setOutputVolume(Float.NaN) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        runCurrent()
        assertEquals(0.4f, conversation.outputVolume.value)
        assertEquals(listOf(0.4f), environment.audio.agentVolumes)
    }

    @Test
    fun `several changes in a row leave the call at the last one`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        conversation.setOutputVolume(0.2f)
        conversation.setOutputVolume(0.8f)
        conversation.setOutputVolume(0.6f)
        runCurrent()
        assertEquals(0.6f, environment.audio.agentVolumes.last())
        assertEquals(0.6f, conversation.outputVolume.value)
    }

    @Test
    fun `a call that has ended is not given a volume`() = runTest {
        val (conversation, environment) = conversation()
        conversation.startSession(auth)
        conversation.endSession()
        val ended = environment.audio

        conversation.setOutputVolume(0.7f)
        runCurrent()
        assertEquals("the ended call's audio is not touched", listOf(1f), ended.agentVolumes)

        conversation.startSession(auth)
        assertEquals(listOf(0.7f), environment.audio.agentVolumes)
    }

    @Test
    fun `with a transport that offers no call audio the volume is kept and nothing throws`() = runTest {
        val (conversation, environment) = conversation()
        environment.offersAudio = false
        conversation.setOutputVolume(0.3f)
        conversation.startSession(auth)
        conversation.setOutputVolume(0.6f)
        runCurrent()

        assertEquals(ConversationStatus.CONNECTED, conversation.status.value)
        assertEquals(0.6f, conversation.outputVolume.value)
        assertTrue(environment.audios.isEmpty())
    }

    @Test
    fun `the agent's level is measured before the volume`() = runTest {
        val (conversation, environment) = conversation()
        backgroundScope.launch { conversation.outputLevel.collect {} }
        conversation.setOutputVolume(0.25f)
        conversation.startSession(auth)
        runCurrent()

        environment.audio.agentSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals("the level of the voice as it arrives", 0.7071f, conversation.outputLevel.value, 0.001f)

        conversation.setOutputVolume(0f)
        runCurrent()
        environment.audio.agentSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals("also when the agent is turned all the way down", 0.7071f, conversation.outputLevel.value, 0.001f)
    }
}
