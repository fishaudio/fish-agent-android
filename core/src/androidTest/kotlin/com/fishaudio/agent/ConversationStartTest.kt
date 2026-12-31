package com.fishaudio.agent

import android.Manifest
import android.media.AudioManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.fishaudio.agent.audio.EchoCancellationMode
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A `Conversation` with nothing replaced: the real call service, HTTP client
 * and LiveKit room. No backend is involved, so every start here fails, and
 * the tests look at how.
 */
@RunWith(AndroidJUnit4::class)
class ConversationStartTest {
    @get:Rule
    val microphone: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private lateinit var screen: ActivityScenario<ForegroundActivity>
    private lateinit var conversation: Conversation

    @Before
    fun setUp() {
        screen = ActivityScenario.launch(ForegroundActivity::class.java)
        conversation = Conversation(targetContext)
    }

    @After
    fun tearDown() {
        conversation.close()
        awaitNoCallService()
        screen.close()
    }

    @Test
    fun anExpiredTokenFailsTheStartAndLeavesNoService() {
        val token = SessionToken.fromJson(
            """
            {"transport": "livekit", "session_id": "device-test", "expires_at": "2020-01-01T00:00:00Z",
             "livekit_url": "ws://127.0.0.1:1", "token": "not-a-token"}
            """,
        )

        assertEquals(FishAgentErrorCode.SESSION_EXPIRED, startAndFail(token).code)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        awaitNoCallService()
    }

    /** Gets as far as LiveKit: the room is created, which loads its native library, and then released. */
    @Test
    fun aRoomThatCannotBeReachedFailsTheStartAndLeavesNoService() {
        val token = SessionToken.fromJson(
            """{"transport": "livekit", "session_id": "device-test", "livekit_url": "ws://127.0.0.1:1", "token": "not-a-token"}""",
        )

        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, startAndFail(token).code)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        awaitNoCallService()
    }

    /**
     * The same, with the audio device set up for the software echo canceller:
     * the real audio device builder takes the setting, on this Android version.
     */
    @Test
    fun aRoomWithTheSoftwareEchoCancellerIsCreatedAndReleased() {
        conversation.close()
        conversation = Conversation(
            targetContext,
            options = ConversationOptions { echoCancellation = EchoCancellationMode.SOFTWARE },
        )
        val token = SessionToken.fromJson(
            """{"transport": "livekit", "session_id": "device-test", "livekit_url": "ws://127.0.0.1:1", "token": "not-a-token"}""",
        )

        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, startAndFail(token).code)
        assertEquals(ConversationStatus.IDLE, conversation.status.value)
        awaitNoCallService()
    }

    @Test
    fun aConversationCanStartAgainAfterAFailedStart() {
        val token = SessionToken.fromJson(
            """{"transport": "livekit", "session_id": "device-test", "livekit_url": "ws://127.0.0.1:1", "token": "not-a-token"}""",
        )

        repeat(2) { assertEquals(FishAgentErrorCode.CONNECTION_FAILED, startAndFail(token).code) }
        awaitNoCallService()
    }

    /**
     * The start gets as far as the room, so the phone was set up for a call:
     * by the SDK's audio session on Android 12 and later, by LiveKit before.
     */
    @Test
    fun aFailedStartLeavesThePhonesAudioAsItWas() {
        val audioManager = targetContext.getSystemService(AudioManager::class.java)
        val modeBefore = audioManager.mode
        @Suppress("DEPRECATION")
        val speakerphoneBefore = audioManager.isSpeakerphoneOn
        val token = SessionToken.fromJson(
            """{"transport": "livekit", "session_id": "device-test", "livekit_url": "ws://127.0.0.1:1", "token": "not-a-token"}""",
        )

        assertEquals(FishAgentErrorCode.CONNECTION_FAILED, startAndFail(token).code)

        awaitCondition("the audio mode from before the call, $modeBefore") { audioManager.mode == modeBefore }
        @Suppress("DEPRECATION")
        awaitCondition("the speakerphone switch as before the call, $speakerphoneBefore") {
            audioManager.isSpeakerphoneOn == speakerphoneBefore
        }
    }

    private fun startAndFail(token: SessionToken): FishAgentException = runBlocking {
        try {
            withTimeout(60_000) { conversation.startSession(SessionAuth.Token(token)) }
            fail("The start succeeded")
            throw AssertionError()
        } catch (error: FishAgentException) {
            error
        }
    }
}
