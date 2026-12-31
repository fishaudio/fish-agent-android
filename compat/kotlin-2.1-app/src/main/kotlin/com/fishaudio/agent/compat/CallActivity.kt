package com.fishaudio.agent.compat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.fishaudio.agent.CallNotification
import com.fishaudio.agent.ClientToolHandler
import com.fishaudio.agent.Conversation
import com.fishaudio.agent.ConversationEvent
import com.fishaudio.agent.ConversationOptions
import com.fishaudio.agent.ConversationStartCancelledException
import com.fishaudio.agent.ConversationStatus
import com.fishaudio.agent.EndReason
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.FishAgentPermissions
import com.fishaudio.agent.FishAgentSdk
import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.SessionToken
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import kotlinx.coroutines.launch

/**
 * What an app writes against the SDK, compiled by Kotlin 2.1: the options
 * blocks, a call from start to end, the flows, the events, a client tool and
 * the call's audio. Nothing here is run.
 */
class CallActivity : ComponentActivity() {
    private lateinit var conversation: Conversation

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "SDK ${FishAgentSdk.VERSION}"
        conversation = Conversation(
            applicationContext,
            defaults = SessionOptions {
                language = "en"
                dynamicVariables = mapOf("name" to "Ada")
                fallbackClientTool = ClientToolHandler { _, context -> "no tool named ${context.toolName}" }
            },
            options = ConversationOptions {
                audioOutput = AudioOutputRoute.SPEAKER
                echoCancellation = EchoCancellationMode.SOFTWARE
                mutedSpeechDetection = true
                callNotification = CallNotification { title = "On a call" }
            },
        )
        conversation.registerClientTool("add") { params, _ -> (params["a"] as Long) + (params["b"] as Long) }
        conversation.setAgentAudioFrameListener { frame -> check(frame.sampleRate > 0 && frame.buffer.remaining() >= 0) }
        show()
        lifecycleScope.launch { call("""{"transport": "livekit", "session_id": "s", "livekit_url": "wss://example.invalid", "token": "t"}""") }
    }

    private suspend fun call(tokenJson: String) {
        if (!FishAgentPermissions.requestMicrophonePermission(this)) return
        try {
            val sessionId = conversation.startSession(SessionAuth.Token(SessionToken.fromJson(tokenJson))) { microphone = true }
            conversation.sendUserMessage("Hello from $sessionId")
            conversation.setMicMuted(true)
            conversation.setAudioOutput(AudioOutputRoute.AUTO)
            conversation.setOutputVolume(0.5f)
            conversation.endSession()
        } catch (_: ConversationStartCancelledException) {
            // Hung up while the call was starting.
        } catch (error: FishAgentException) {
            title = "${error.code}: ${error.message}"
        }
    }

    private fun show() {
        lifecycleScope.launch {
            conversation.status.collect { status ->
                title = when (status) {
                    ConversationStatus.IDLE -> "idle"
                    ConversationStatus.CONNECTING -> "connecting"
                    ConversationStatus.CONNECTED -> "connected, ${conversation.messages.value.size} messages"
                    ConversationStatus.RECONNECTING -> "reconnecting"
                    ConversationStatus.ENDED ->
                        if (conversation.endReason.value == EndReason.USER_HANGUP) "hung up" else "ended"
                }
            }
        }
        lifecycleScope.launch {
            conversation.events.collect { event ->
                when (event) {
                    is ConversationEvent.MutedSpeech -> title = "muted, level ${event.level}"
                    is ConversationEvent.Error -> title = event.toString()
                    else -> Unit
                }
            }
        }
        lifecycleScope.launch { conversation.outputLevel.collect { level -> window.decorView.alpha = 0.5f + level / 2 } }
    }

    override fun onDestroy() {
        conversation.close()
        super.onDestroy()
    }
}
