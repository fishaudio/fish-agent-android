package com.fishaudio.agent.example

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fishaudio.agent.CallNotification
import com.fishaudio.agent.ClientToolHandler
import com.fishaudio.agent.Conversation
import com.fishaudio.agent.ConversationOptions
import com.fishaudio.agent.ConversationStartCancelledException
import com.fishaudio.agent.ConversationStatus
import com.fishaudio.agent.ExperimentalFishAgentApi
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * Holds the Conversation, and starts its calls, for as long as the screen
 * exists, not for as long as one Activity instance does. Android destroys and
 * recreates an Activity when the device rotates and at other configuration
 * changes; neither a call nor the start of one must end with it.
 */
class CallViewModel(application: Application) : AndroidViewModel(application) {
    val settings = StoredSettings(application)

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
        mutedSpeechDetection = settings[Settings.mutedSpeechDetection]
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

    // ---- starting a call ----

    /**
     * Starts a call. Ask for the microphone permission first: that takes an
     * Activity. Nothing from here on does, so it runs in this ViewModel's
     * scope. In the Activity's, a rotation while the session request is on
     * its way would drop the start without a word.
     */
    fun startCall(microphone: Boolean, source: SessionSource, parameters: SessionParameters) {
        viewModelScope.launch {
            showError(null)
            showingWhatFails {
                val auth = sessionAuth(source, parameters)
                conversationForNextCall().startSession(auth, callOptions(source, parameters, microphone))
            }
        }
    }

    /** Hangs up and calls again at once, the way a "call again" button would. */
    fun restartCall() {
        viewModelScope.launch {
            showError(null)
            showingWhatFails {
                val source = settings.sessionSource()
                val parameters = settings.sessionParameters()
                val microphone = settings[Settings.microphone]
                // The session first, so that the new call starts right behind the end of the old one.
                val auth = sessionAuth(source, parameters)
                current.value.endSession()
                conversationForNextCall().startSession(auth, callOptions(source, parameters, microphone))
            }
        }
    }

    private suspend fun showingWhatFails(start: suspend () -> Unit) {
        try {
            start()
        } catch (_: ConversationStartCancelledException) {
            // Hung up while the call was starting. Nothing to show.
        } catch (error: CancellationException) {
            // The screen is gone for good.
            throw error
        } catch (error: FishAgentException) {
            showError("${error.code.value}: ${error.message}")
        } catch (error: Exception) {
            showError(error.message ?: error.toString())
        }
    }

    /**
     * What the SDK starts the call from: a session token from your backend,
     * or the ID of a public agent, which needs no backend. Anyone with that ID
     * can start sessions, so prefer a backend for an app with signed-in users.
     */
    private suspend fun sessionAuth(source: SessionSource, parameters: SessionParameters): SessionAuth =
        when (source) {
            is SessionSource.Backend -> SessionAuth.Token(fetchSessionToken(source, parameters))
            is SessionSource.ApiKey -> SessionAuth.Token(createSession(source, parameters))
            is SessionSource.PublicAgent -> {
                require(source.agentId.isNotEmpty()) { "There is no agent ID. Type one in the settings." }
                SessionAuth.AgentId(source.agentId)
            }
        }

    /**
     * The options of one call. With a token, only the microphone and the
     * client tools are the app's to choose: the backend chose the rest when it
     * created the session. For a public agent the SDK creates the session, so
     * the rest is given here. `origin` is only for an agent that restricts
     * origins; the option is experimental, so using it is opted into.
     */
    @OptIn(ExperimentalFishAgentApi::class)
    private fun callOptions(
        source: SessionSource,
        parameters: SessionParameters,
        microphone: Boolean,
    ): SessionOptions.Builder.() -> Unit = {
        this.microphone = microphone
        settings.clientToolTimeout()?.let { clientToolTimeout = it }
        if (source is SessionSource.PublicAgent) {
            serverUrl = source.serverUrl
            origin = source.origin
            parameters.applyTo(this)
        }
    }

    /**
     * The Conversation to start a call on. When the settings made it a new
     * one, the screen moves over to it first: events are not replayed, and the
     * first ones of the call would otherwise be gone.
     */
    private suspend fun conversationForNextCall(): Conversation {
        val before = current.value
        val next = forNextCall()
        if (next !== before) yield()
        return next
    }

    /**
     * The Conversation for a call that is about to start. It is a new one when
     * the settings now ask for other options and no call is in progress: the
     * one before is closed, and whoever follows [conversation] moves over.
     */
    private fun forNextCall(): Conversation {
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

    /**
     * What went wrong last, or null. It is kept here, so that the Activity
     * that is there when something fails shows it, also when that is not the
     * one the user tapped in.
     */
    val error: StateFlow<ShownError?> get() = shownError.asStateFlow()
    private val shownError = MutableStateFlow<ShownError?>(null)

    fun showError(message: String?) {
        shownError.value = message?.let(::ShownError)
        if (message != null) note("error shown: $message")
    }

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

/** An error on the screen. Each failure is one of its own: the same message twice is shown twice. */
class ShownError(val message: String)

/** What the lower half of the screen shows. */
enum class Tab(val title: String) {
    CHAT("Chat"),
    TRANSCRIPT("Transcript"),
    EVENTS("Events"),
    AUDIO("Audio"),
}
