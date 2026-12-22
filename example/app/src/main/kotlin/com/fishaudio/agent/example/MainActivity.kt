package com.fishaudio.agent.example

import android.app.Application
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fishaudio.agent.CallNotification
import com.fishaudio.agent.ChatMessage
import com.fishaudio.agent.ClientToolHandler
import com.fishaudio.agent.Conversation
import com.fishaudio.agent.ConversationEvent
import com.fishaudio.agent.ConversationOptions
import com.fishaudio.agent.ConversationStartCancelledException
import com.fishaudio.agent.ConversationStatus
import com.fishaudio.agent.ExperimentalFishAgentApi
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.FishAgentPermissions
import com.fishaudio.agent.MessageRole
import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.SessionToken
import com.fishaudio.agent.audio.AudioFrame
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Holds the Conversation for as long as the screen exists, not for as long as
 * one Activity instance does. Android destroys and recreates an Activity when
 * the device rotates and at other configuration changes; a call must not end
 * with it.
 */
class CallViewModel(application: Application, launch: SavedStateHandle) : AndroidViewModel(application) {
    /**
     * A Conversation keeps the options it was created with, so this is decided
     * once, here. It changes how mute works, so an app turns it on only to tell
     * its user "you are muted". Here it is a build setting, which a scripted
     * check can also turn on with the launch that creates the screen:
     * `--es muted-speech-detection on`.
     */
    val mutedSpeechDetection: Boolean =
        BuildConfig.MUTED_SPEECH_DETECTION ||
            (BuildConfig.AUTOMATION && launch.get<String>("muted-speech-detection") == "on")

    val conversation = Conversation(
        context = application,
        defaults = SessionOptions {
            // Tools the agent can call in the app. Configure a client tool
            // with the same name on the agent for it to be used.
            clientTools = mapOf(
                "get_device_info" to ClientToolHandler { _, _ ->
                    mapOf(
                        "manufacturer" to Build.MANUFACTURER,
                        "model" to Build.MODEL,
                        "androidVersion" to Build.VERSION.RELEASE,
                        "sdk" to Build.VERSION.SDK_INT,
                    )
                },
            )
            // Every other client tool the agent calls ends up here, with its
            // name. An app whose tools are only known at run time would look
            // the tool up and run it.
            fallbackClientTool = ClientToolHandler { _, tool ->
                "The example app has no tool named ${tool.toolName}."
            }
        },
        options = ConversationOptions {
            callNotification = CallNotification {
                title = "Fish Agent call in progress"
                // A flat, one-colour icon. Without it Android shows the launcher icon as a square.
                smallIcon = android.R.drawable.stat_sys_phone_call
            }
            // An app sets this only when users of some phones hear the agent
            // cut itself off or answer its own words. Here it is a build setting.
            if (BuildConfig.ECHO_CANCELLATION == "software") echoCancellation = EchoCancellationMode.SOFTWARE
            mutedSpeechDetection = this@CallViewModel.mutedSpeechDetection
        },
    )

    /** The screen is gone for good: end the call, if any, and stop the call service. */
    override fun onCleared() = conversation.close()
}

/**
 * One screen: start a call, talk or type, hang up. The call lives in [CallViewModel].
 *
 * The app never holds the Fish API key. It asks a backend of yours for a
 * session token (see the README) and hands the response to the SDK as it is.
 */
class MainActivity : ComponentActivity() {
    private val model: CallViewModel by viewModels()
    private val conversation: Conversation get() = model.conversation

    /** The routes the button cycles through. The SDK can add routes in a later release. */
    private val audioRoutes = listOf(AudioOutputRoute.AUTO, AudioOutputRoute.SPEAKER, AudioOutputRoute.EARPIECE)

    private lateinit var statusView: TextView
    private lateinit var errorView: TextView
    private lateinit var messagesView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var callButton: Button
    private lateinit var muteButton: Button
    private lateinit var routeButton: Button
    private lateinit var agentLevel: ProgressBar
    private lateinit var microphoneLevel: ProgressBar
    private lateinit var volumeBar: SeekBar
    private lateinit var input: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        observe()
        // Only for a fresh start: a recreated Activity gets the same intent again.
        if (savedInstanceState == null) {
            log("launch", "mutedSpeechDetection" to model.mutedSpeechDetection)
            handleAutomation(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAutomation(intent)
    }

    // ---- the call ----

    private fun startCall(microphone: Boolean = true) {
        lifecycleScope.launch {
            showError(null)
            try {
                // The SDK does not ask for the microphone permission itself.
                if (microphone && !FishAgentPermissions.requestMicrophonePermission(this@MainActivity)) {
                    showError("The microphone permission is needed for a voice call.")
                    return@launch
                }
                val token = fetchSessionToken()
                conversation.startSession(SessionAuth.Token(token)) { this.microphone = microphone }
            } catch (_: ConversationStartCancelledException) {
                // Hung up while the call was starting. Nothing to show.
            } catch (error: FishAgentException) {
                showError("${error.code.value}: ${error.message}")
            } catch (error: Exception) {
                showError(error.message ?: error.toString())
            }
        }
    }

    /**
     * A public agent needs no backend: the SDK creates the session itself from
     * the agent's ID. Anyone with the ID can do the same, so prefer a backend
     * for an app with signed-in users. [origin] is only for an agent that
     * restricts origins. The option is experimental, so using it is opted into.
     */
    @OptIn(ExperimentalFishAgentApi::class)
    private fun startPublicCall(agentId: String, serverUrl: String? = null, origin: String? = null) {
        lifecycleScope.launch {
            showError(null)
            try {
                if (!FishAgentPermissions.requestMicrophonePermission(this@MainActivity)) {
                    showError("The microphone permission is needed for a voice call.")
                    return@launch
                }
                conversation.startSession(SessionAuth.AgentId(agentId)) {
                    this.serverUrl = serverUrl
                    this.origin = origin
                }
            } catch (_: ConversationStartCancelledException) {
            } catch (error: FishAgentException) {
                showError("${error.code.value}: ${error.message}")
            }
        }
    }

    /** Hangs up and calls again at once, the way a "call again" button would. */
    private fun restartCall() {
        lifecycleScope.launch {
            try {
                val token = fetchSessionToken()
                conversation.endSession()
                conversation.startSession(SessionAuth.Token(token))
            } catch (_: ConversationStartCancelledException) {
            } catch (error: Exception) {
                showError(error.message ?: error.toString())
            }
        }
    }

    private fun endCall() {
        lifecycleScope.launch {
            try {
                conversation.endSession()
            } catch (error: Exception) {
                showError(error.message ?: error.toString())
            }
        }
    }

    private fun setMuted(muted: Boolean) {
        lifecycleScope.launch {
            try {
                if (!muted && !FishAgentPermissions.requestMicrophonePermission(this@MainActivity)) {
                    showError("The microphone permission is needed to unmute.")
                    return@launch
                }
                conversation.setMicMuted(muted)
            } catch (error: FishAgentException) {
                showError("${error.code.value}: ${error.message}")
            }
        }
    }

    /** Your backend creates the session with your API key and returns the response unchanged. */
    private suspend fun fetchSessionToken(): SessionToken = withContext(Dispatchers.IO) {
        val connection = URL(BuildConfig.TOKEN_URL).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use { it.write("{}".toByteArray()) }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            check(status in 200..299) { "The token backend answered HTTP $status: $body" }
            SessionToken.fromJson(body)
        } finally {
            connection.disconnect()
        }
    }

    // ---- state to screen ----

    private fun observe() {
        lifecycleScope.launch {
            combine(
                conversation.status,
                conversation.mode,
                conversation.micMuted,
                conversation.audioOutput,
                conversation.endReason,
            ) { status, mode, muted, route, endReason ->
                val live = status == ConversationStatus.CONNECTED || status == ConversationStatus.RECONNECTING
                val calling = live || status == ConversationStatus.CONNECTING
                callButton.text = if (calling) "Hang up" else "Start call"
                muteButton.isEnabled = live
                muteButton.text = if (muted) "Unmute" else "Mute"
                routeButton.text = "Audio: ${route.value}"
                statusView.text = buildString {
                    append(status.name.lowercase())
                    if (live) append(" · agent ${mode.name.lowercase()}")
                    endReason?.let { append(" · ${it.value}") }
                }
                log("state", "status" to status.name, "mode" to mode.name, "muted" to muted, "route" to route.value, "endReason" to endReason?.value)
            }.collect {}
        }
        lifecycleScope.launch {
            conversation.outputVolume.collect { volume ->
                volumeBar.progress = (volume * volumeBar.max).roundToInt()
                log("volume", "value" to volume)
            }
        }
        meter(conversation.outputLevel, agentLevel, logAs = "agent-level")
        meter(conversation.inputLevel, microphoneLevel, logAs = "microphone-level")
        lifecycleScope.launch {
            conversation.messages.collect { messages ->
                messagesView.text = messages.joinToString("\n\n") { it.render() }
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        lifecycleScope.launch {
            conversation.events.collect { event ->
                when (event) {
                    // A failure that does not end the call. The end of a call arrives as Disconnect.
                    is ConversationEvent.Error ->
                        if (event.error.recovered != true) showError("${event.error.code.value}: ${event.error.message}")
                    is ConversationEvent.Message -> log("message", "role" to event.role.name, "text" to event.text)
                    is ConversationEvent.ToolCallStarted -> log("tool.started", "tool" to event.toolName, "source" to event.source.value)
                    is ConversationEvent.ToolCallCompleted -> log("tool.completed", "tool" to event.toolName, "output" to event.output)
                    is ConversationEvent.ToolCallFailed -> log("tool.failed", "tool" to event.toolName, "error" to event.error)
                    is ConversationEvent.Connect -> log("connect", "sessionId" to event.sessionId)
                    is ConversationEvent.Disconnect -> log("disconnect", "reason" to event.reason.value)
                    // At most one every 3 seconds while the user goes on talking.
                    is ConversationEvent.MutedSpeech -> {
                        log("muted-speech", "level" to event.level)
                        Toast.makeText(this@MainActivity, "You are muted", Toast.LENGTH_SHORT).show()
                    }
                    else -> Unit
                }
                if (event is ConversationEvent.Error) log("error", "code" to event.error.code.value, "recovered" to event.error.recovered)
            }
        }
    }

    /**
     * Shows a level on a bar. The SDK measures a level only while it is
     * collected, so the meter collects it only while the screen is visible.
     */
    private fun meter(level: StateFlow<Float>, bar: ProgressBar, logAs: String) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var loudest = 0f
                launch {
                    level.collect { value ->
                        // Speech sits far below full scale. A square root spreads the quiet end over the bar.
                        bar.progress = (sqrt(value) * bar.max).roundToInt()
                        loudest = maxOf(loudest, value)
                    }
                }
                // For scripted checks: the loudest level of each second in which something was heard.
                while (true) {
                    delay(1_000)
                    if (loudest > 0f) log(logAs, "loudest" to loudest)
                    loudest = 0f
                }
            }
        }
    }

    private fun ChatMessage.render(): String {
        val who = if (role == MessageRole.USER) "You" else "Agent"
        return "$who: $text${if (isFinal) "" else " …"}"
    }

    private fun showError(message: String?) {
        errorView.text = message.orEmpty()
        errorView.visibility = if (message == null) View.GONE else View.VISIBLE
        if (message != null) log("shown-error", "message" to message)
    }

    // ---- layout ----

    private fun buildLayout(): View {
        val padding = (16 * resources.displayMetrics.density).toInt()
        statusView = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
        }
        errorView = TextView(this).apply {
            setTextColor(0xFFB3261E.toInt())
            visibility = View.GONE
        }
        messagesView = TextView(this).apply { textSize = 15f }
        scrollView = ScrollView(this).apply { addView(messagesView) }
        callButton = Button(this).apply {
            setOnClickListener {
                when (conversation.status.value) {
                    ConversationStatus.CONNECTING, ConversationStatus.CONNECTED, ConversationStatus.RECONNECTING -> endCall()
                    else -> startCall()
                }
            }
        }
        muteButton = Button(this).apply { setOnClickListener { setMuted(!conversation.micMuted.value) } }
        routeButton = Button(this).apply {
            setOnClickListener {
                val next = (audioRoutes.indexOf(conversation.audioOutput.value) + 1) % audioRoutes.size
                conversation.setAudioOutput(audioRoutes[next])
            }
        }
        agentLevel = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        microphoneLevel = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val levels = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply { text = "Agent " })
            addView(agentLevel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply { text = "  You " })
            addView(microphoneLevel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        // The agent's volume in this app's calls. The phone's volume stays as it is.
        volumeBar = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) conversation.setOutputVolume(progress / 100f)
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        val volume = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply { text = "Agent volume " })
            addView(volumeBar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        input = EditText(this).apply { hint = "Type a message" }
        val send = Button(this).apply {
            text = "Send"
            setOnClickListener {
                conversation.sendUserMessage(input.text.toString())
                input.text.clear()
            }
        }
        val buttons = LinearLayout(this).apply {
            addView(callButton)
            addView(muteButton)
            addView(routeButton)
        }
        val composer = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(send)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding * 3, padding, padding)
            addView(statusView)
            addView(errorView)
            addView(buttons)
            addView(levels)
            addView(volume)
            addView(scrollView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(composer)
        }
    }

    // ---- scripted checks ----

    /** One JSON-like line per state change and event, for reading with `adb logcat -s FishExample`. */
    /**
     * For scripted checks: listens to both sides of the call's audio and logs,
     * once a second, how many frames each side delivered and in what format.
     * A real app would copy the samples out here, to record or to draw them.
     */
    private fun countFrames(on: Boolean) {
        frameCount?.cancel()
        frameCount = null
        conversation.setAgentAudioFrameListener(null)
        conversation.setMicrophoneAudioFrameListener(null)
        if (!on) return
        val agent = FrameCounter()
        val microphone = FrameCounter()
        conversation.setAgentAudioFrameListener(agent)
        conversation.setMicrophoneAudioFrameListener(microphone)
        frameCount = lifecycleScope.launch {
            try {
                while (true) {
                    delay(1_000)
                    log(
                        "frames",
                        "agent" to agent.frames.getAndSet(0),
                        "agent-format" to agent.format,
                        "microphone" to microphone.frames.getAndSet(0),
                        "microphone-format" to microphone.format,
                    )
                }
            } finally {
                // The screen is gone: nobody reads the counters any more.
                conversation.setAgentAudioFrameListener(null)
                conversation.setMicrophoneAudioFrameListener(null)
            }
        }
    }

    private var frameCount: Job? = null

    private fun log(what: String, vararg fields: Pair<String, Any?>) {
        Log.i("FishExample", "$what " + fields.joinToString(" ") { (key, value) -> "$key=$value" })
    }

    /**
     * Lets `adb` drive the app, so a call can be checked without touching the
     * screen (see the README):
     *
     *     adb shell am start -n com.fishaudio.agent.example/.MainActivity --es cmd start
     *
     * Only in builds made with automation on (debug builds by default).
     */
    private fun handleAutomation(intent: Intent?) {
        if (!BuildConfig.AUTOMATION) return
        val command = intent?.getStringExtra("cmd") ?: return
        log("cmd", "cmd" to command, "text" to intent.getStringExtra("text"))
        when (command) {
            "start" -> startCall()
            "start-text" -> startCall(microphone = false)
            // text is "agentId|serverUrl|origin"; the last two are optional.
            "start-public" -> intent.getStringExtra("text").orEmpty().split("|").let { parts ->
                startPublicCall(parts[0], parts.getOrNull(1)?.ifEmpty { null }, parts.getOrNull(2)?.ifEmpty { null })
            }
            "hangup" -> endCall()
            "restart" -> restartCall()
            "mute" -> setMuted(true)
            "unmute" -> setMuted(false)
            "msg" -> conversation.sendUserMessage(intent.getStringExtra("text").orEmpty())
            "interrupt" -> conversation.interrupt()
            "route" -> audioRoutes.firstOrNull { it.value == intent.getStringExtra("text") }?.let(conversation::setAudioOutput)
            // text is on or off.
            "frames" -> countFrames(intent.getStringExtra("text") != "off")
            // text is a number from 0 to 1.
            "volume" -> intent.getStringExtra("text")?.toFloatOrNull()?.takeUnless { it.isNaN() }?.let(conversation::setOutputVolume)
        }
    }
}

/**
 * Counts one side's audio frames. It runs on an audio thread, where the call's
 * audio waits for it: it only counts, and notes the format once.
 */
private class FrameCounter : AudioFrameListener {
    val frames = AtomicInteger()

    @Volatile
    var format: String = "none"

    private var seen = false

    override fun onAudioFrame(frame: AudioFrame) {
        frames.incrementAndGet()
        if (!seen) {
            seen = true
            format = "${frame.sampleRate}Hz/${frame.channelCount}ch/${frame.sampleCount}"
        }
    }
}
