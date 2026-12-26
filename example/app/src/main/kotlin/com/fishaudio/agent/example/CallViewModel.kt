package com.fishaudio.agent.example

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import com.fishaudio.agent.CallNotification
import com.fishaudio.agent.ClientToolHandler
import com.fishaudio.agent.Conversation
import com.fishaudio.agent.ConversationOptions
import com.fishaudio.agent.ConversationStatus
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Holds the Conversation for as long as the screen exists, not for as long as
 * one Activity instance does. Android destroys and recreates an Activity when
 * the device rotates and at other configuration changes; a call must not end
 * with it.
 */
class CallViewModel(application: Application, launch: SavedStateHandle) : AndroidViewModel(application) {
    val settings = StoredSettings(application)

    /**
     * A scripted check can turn muted-speech detection on with the launch that
     * creates the screen: `--es muted-speech-detection on`. It then stays on
     * for as long as the screen exists, whatever the settings say.
     */
    private val detectionAtLaunch =
        BuildConfig.AUTOMATION && launch.get<String>("muted-speech-detection") == "on"

    // Tools the agent can call in the app. Configure a client tool with the
    // same name on the agent for it to be used.
    private val deviceInfo = ClientToolHandler { _, _ ->
        mapOf(
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "androidVersion" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT,
        )
    }

    // Every other client tool the agent calls ends up here, with its name. An
    // app whose tools are only known at run time would look the tool up and
    // run it.
    private val fallback = ClientToolHandler { _, tool ->
        "The example app has no tool named ${tool.toolName}."
    }

    /** The options the Conversation in use was made with. */
    private var options = conversationOptions()
    private val current = MutableStateFlow(newConversation(options))

    /**
     * The Conversation in use. An app of your own makes one and keeps it. Here
     * the settings can change the options a Conversation is made with, and a
     * Conversation keeps its options, so [forNextCall] makes another.
     */
    val conversation: StateFlow<Conversation> = current.asStateFlow()

    /** Whether the Conversation in use tells the app about speech into a muted microphone. */
    val mutedSpeechDetection: Boolean get() = options.mutedSpeechDetection

    val echoCancellation: EchoCancellationMode get() = options.echoCancellation

    private fun conversationOptions(): ConversationOptions = ConversationOptions {
        audioOutput = when (settings[Settings.audioOutput]) {
            "speaker" -> AudioOutputRoute.SPEAKER
            "earpiece" -> AudioOutputRoute.EARPIECE
            "wired_headset" -> AudioOutputRoute.WIRED_HEADSET
            "bluetooth" -> AudioOutputRoute.BLUETOOTH
            else -> AudioOutputRoute.AUTO
        }
        callNotification = if (settings[Settings.callNotification]) {
            CallNotification {
                title = "Fish Agent call in progress"
                // A flat, one-colour icon. Without it Android shows the launcher icon as a square.
                smallIcon = android.R.drawable.stat_sys_phone_call
            }
        } else {
            null
        }
        // An app sets this only when users of some phones hear the agent cut
        // itself off or answer its own words.
        if (settings[Settings.echoCancellation] == "software") echoCancellation = EchoCancellationMode.SOFTWARE
        // It changes how mute works, so an app turns it on only to tell its
        // user "you are muted".
        mutedSpeechDetection = detectionAtLaunch || settings[Settings.mutedSpeechDetection]
        holdOnAudioFocusLoss = settings[Settings.holdOnAudioFocusLoss]
    }

    private fun newConversation(options: ConversationOptions) = Conversation(
        context = getApplication<Application>(),
        defaults = SessionOptions {
            clientTools = mapOf(DEVICE_INFO to deviceInfo)
            fallbackClientTool = fallback
        },
        options = options,
    )

    /**
     * The Conversation for a call that is about to start. It is a new one when
     * the settings now ask for other options and no call is in progress: the
     * one before is closed, and whoever follows [conversation] moves over.
     */
    fun forNextCall(): Conversation {
        val wanted = conversationOptions()
        val inUse = current.value
        val calling = when (inUse.status.value) {
            ConversationStatus.CONNECTING, ConversationStatus.CONNECTED, ConversationStatus.RECONNECTING -> true
            else -> false
        }
        if (wanted != options && !calling) {
            inUse.close()
            options = wanted
            current.value = newConversation(wanted)
        }
        // Tools can be added and removed at any time, also during a call.
        return current.value.also { conversation ->
            if (settings[Settings.deviceInfoTool]) {
                conversation.registerClientTool(DEVICE_INFO, deviceInfo)
            } else {
                conversation.unregisterClientTool(DEVICE_INFO)
            }
            conversation.setFallbackClientTool(if (settings[Settings.fallbackTool]) fallback else null)
        }
    }

    /** The screen is gone for good: end the call, if any, and stop the call service. */
    override fun onCleared() = current.value.close()

    // ---- what the screen shows, kept across a rotation ----

    /** The newest lines of what happened, for the Events tab. */
    val happened: StateFlow<List<String>> get() = lines.asStateFlow()
    private val lines = MutableStateFlow<List<String>>(emptyList())
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun note(what: String) {
        val line = "${clock.format(Date())}  $what"
        lines.update { (it + line).takeLast(KEPT_LINES) }
    }

    fun forgetWhatHappened() {
        lines.value = emptyList()
    }

    var tab: Tab = Tab.CHAT

    /** Whether both sides' audio frames are being counted. */
    val countingFrames = MutableStateFlow(false)

    private companion object {
        const val DEVICE_INFO = "get_device_info"
        const val KEPT_LINES = 400
    }
}

/** What the lower half of the screen shows. */
enum class Tab(val title: String) {
    CHAT("Chat"),
    TRANSCRIPT("Transcript"),
    EVENTS("Events"),
    AUDIO("Audio"),
}
