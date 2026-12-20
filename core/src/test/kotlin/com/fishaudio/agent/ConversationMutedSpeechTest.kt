package com.fishaudio.agent

import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.transport.DisconnectReasons
import com.fishaudio.agent.internal.transport.TransportConnectionState
import com.fishaudio.agent.internal.validToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `ConversationOptions.mutedSpeechDetection` and `ConversationEvent.MutedSpeech`. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationMutedSpeechTest {
    private val auth = SessionAuth.Token(validToken())

    @After
    fun releaseTheCallSlot() = CallSlot.clearForTests()

    /** A conversation with its events collected from the start. */
    private fun TestScope.conversation(
        detection: Boolean,
    ): Triple<Conversation, FakeEnvironment, List<ConversationEvent>> {
        val environment = FakeEnvironment(this)
        val conversation = Conversation(
            SessionOptions(),
            ConversationOptions { mutedSpeechDetection = detection },
            environment,
        )
        val events = ArrayList<ConversationEvent>()
        backgroundScope.launch { conversation.events.collect { events.add(it) } }
        runCurrent()
        return Triple(conversation, environment, events)
    }

    private fun List<ConversationEvent>.mutedSpeech(): List<Float> =
        filterIsInstance<ConversationEvent.MutedSpeech>().map { it.level }

    @Test
    fun `the option reaches the call's transport`() = runTest {
        val (conversation, environment, _) = conversation(detection = true)
        conversation.startSession(auth)
        assertTrue(environment.captures.single().mutedSpeechDetection)
    }

    @Test
    fun `without the option nothing is set up and mute is as before`() = runTest {
        val (conversation, environment, events) = conversation(detection = false)
        conversation.startSession(auth)
        assertFalse(environment.captures.single().mutedSpeechDetection)
        assertNull("nobody listens for muted speech", environment.audio.listenerForMutedSpeech)
        assertEquals(0, environment.audio.mutedSpeechListenerChanges)

        conversation.setMicMuted(true)
        runCurrent()
        assertTrue(conversation.micMuted.value)
        assertFalse(environment.transport.micEnabled)
        assertEquals(emptyList<Float>(), events.mutedSpeech())
    }

    @Test
    fun `speech into a muted microphone is an event with its level`() = runTest {
        val (conversation, environment, events) = conversation(detection = true)
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        runCurrent()

        environment.audio.reportsMutedSpeech(0.2f)
        runCurrent()
        assertEquals(listOf(0.2f), events.mutedSpeech())

        environment.audio.reportsMutedSpeech(0.4f)
        runCurrent()
        assertEquals(listOf(0.2f, 0.4f), events.mutedSpeech())
    }

    @Test
    fun `mute is the app's choice with detection on as with it off`() = runTest {
        for (detection in listOf(false, true)) {
            CallSlot.clearForTests()
            val (conversation, environment, _) = conversation(detection)
            conversation.startSession(auth)
            assertFalse(conversation.micMuted.value)

            conversation.setMicMuted(true)
            assertTrue("detection=$detection", conversation.micMuted.value)
            assertFalse("the transport is told to mute; how is its own matter", environment.transport.micEnabled)

            conversation.setMicMuted(false)
            assertFalse("detection=$detection", conversation.micMuted.value)
            assertTrue(environment.transport.micEnabled)
            conversation.endSession()
        }
    }

    @Test
    fun `a report that arrives when the microphone is on is dropped`() = runTest {
        val (conversation, environment, events) = conversation(detection = true)
        conversation.startSession(auth)
        environment.audio.reportsMutedSpeech(0.3f)
        runCurrent()
        assertEquals("not muted yet", emptyList<Float>(), events.mutedSpeech())

        conversation.setMicMuted(true)
        conversation.setMicMuted(false)
        // On its way when the user unmuted.
        environment.audio.reportsMutedSpeech(0.3f)
        runCurrent()
        assertEquals(emptyList<Float>(), events.mutedSpeech())
    }

    @Test
    fun `nothing is reported after the call`() = runTest {
        val (conversation, environment, events) = conversation(detection = true)
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        val audio = environment.audio
        val listener = audio.listenerForMutedSpeech!!

        conversation.endSession()
        runCurrent()
        assertNull("the call's audio is told to stop reporting", audio.listenerForMutedSpeech)
        // A report that was already on its way.
        listener(0.3f)
        runCurrent()
        assertEquals(emptyList<Float>(), events.mutedSpeech())
    }

    @Test
    fun `nothing is reported after the other side ended the call`() = runTest {
        val (conversation, environment, events) = conversation(detection = true)
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        val listener = environment.audio.listenerForMutedSpeech!!

        environment.transport.state(TransportConnectionState.DISCONNECTED, DisconnectReasons.ROOM_DELETED)
        runCurrent()
        assertNull(environment.audio.listenerForMutedSpeech)
        listener(0.3f)
        runCurrent()
        assertEquals(emptyList<Float>(), events.mutedSpeech())
    }

    @Test
    fun `the next call reports again, and an earlier call's report does not count for it`() = runTest {
        val (conversation, environment, events) = conversation(detection = true)
        conversation.startSession(auth)
        val first = environment.audio.listenerForMutedSpeech!!
        conversation.endSession()

        conversation.startSession(auth)
        conversation.setMicMuted(true)
        runCurrent()
        first(0.9f)
        runCurrent()
        assertEquals("the first call is over", emptyList<Float>(), events.mutedSpeech())
        environment.audio.reportsMutedSpeech(0.2f)
        runCurrent()
        assertEquals(listOf(0.2f), events.mutedSpeech())
    }

    @Test
    fun `the microphone's level reads 0 while muted with detection on`() = runTest {
        val (conversation, environment, _) = conversation(detection = true)
        backgroundScope.launch { conversation.inputLevel.collect {} }
        conversation.startSession(auth)
        runCurrent()
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertTrue(conversation.inputLevel.value > 0f)

        conversation.setMicMuted(true)
        runCurrent()
        environment.audio.userSpeaks(amplitude = 1.0)
        runCurrent()
        assertEquals(0f, conversation.inputLevel.value)
    }

    @Test
    fun `with a transport that offers no call audio the option does nothing and nothing throws`() = runTest {
        val (conversation, environment, events) = conversation(detection = true)
        environment.offersAudio = false
        conversation.startSession(auth)
        conversation.setMicMuted(true)
        runCurrent()
        assertTrue(conversation.micMuted.value)
        conversation.endSession()
        assertEquals(emptyList<Float>(), events.mutedSpeech())
    }
}
