package com.fishaudio.agent.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fishaudio.agent.ChatMessage
import com.fishaudio.agent.Conversation
import com.fishaudio.agent.ConversationEvent
import com.fishaudio.agent.ConversationStartCancelledException
import com.fishaudio.agent.ConversationStatus
import com.fishaudio.agent.ExperimentalFishAgentApi
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.FishAgentPermissions
import com.fishaudio.agent.MessageRole
import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.audio.AudioFrame
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.audio.AudioOutputRoute
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield

/**
 * One screen for a call: start it, talk or type, hang up, and try what the SDK
 * offers during a call. The call lives in [CallViewModel]; the options of a
 * call are on the settings screen ([SettingsActivity]).
 *
 * An app of your own never holds the Fish API key. It asks a backend of yours
 * for a session token (see the README) and hands the response to the SDK as it
 * is: [SessionSource.Backend], the way this app works unless told otherwise.
 */
class MainActivity : ComponentActivity() {
    private val model: CallViewModel by viewModels()
    private val settings: StoredSettings get() = model.settings
    private val conversation: Conversation get() = model.conversation.value

    /** The routes on the Audio tab. The SDK can add routes in a later release. */
    private val audioRoutes = listOf(
        AudioOutputRoute.AUTO,
        AudioOutputRoute.SPEAKER,
        AudioOutputRoute.EARPIECE,
        AudioOutputRoute.WIRED_HEADSET,
        AudioOutputRoute.BLUETOOTH,
    )
    private val routeIds = audioRoutes.map { View.generateViewId() }

    private lateinit var statusView: TextView
    private lateinit var holdView: TextView
    private lateinit var sessionView: TextView
    private lateinit var errorView: TextView
    private lateinit var callButton: Button
    private lateinit var againButton: Button
    private lateinit var muteButton: Button
    private lateinit var interruptButton: Button
    private lateinit var agentLevel: ProgressBar
    private lateinit var microphoneLevel: ProgressBar
    private lateinit var messagesView: TextView
    private lateinit var transcriptView: TextView
    private lateinit var eventsView: TextView
    private lateinit var activeRouteView: TextView
    private lateinit var routeGroup: RadioGroup
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeView: TextView
    private lateinit var framesBox: CheckBox
    private lateinit var framesView: TextView
    private lateinit var optionsView: TextView
    private lateinit var input: EditText
    private lateinit var spokenReply: CheckBox
    private val tabButtons = HashMap<Tab, Button>()
    private val panels = HashMap<Tab, ScrollView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildLayout())
        showTab(model.tab)
        // The settings can replace the Conversation between calls. Everything
        // that reads it starts over with the new one.
        lifecycleScope.launch { model.conversation.collectLatest { observe(it) } }
        lifecycleScope.launch {
            model.happened.collect { lines ->
                if (model.tab == Tab.EVENTS) show(eventsView, lines.joinToString("\n"))
                // Events can come many times a second. The screen follows at its own pace.
                delay(100)
            }
        }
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

    /**
     * Starts a call the way the settings say, or the way a scripted check asks
     * for. [byHand] is a tap on the screen, which may be answered with a dialog.
     */
    private fun startCall(
        microphone: Boolean = settings[Settings.microphone],
        source: SessionSource = settings.sessionSource(),
        parameters: SessionParameters = settings.sessionParameters(),
        byHand: Boolean = false,
    ) {
        lifecycleScope.launch {
            showError(null)
            try {
                // Android 13 and later show the call notification only when the app may post notifications.
                if (byHand) askForNotificationsOnce()
                // The SDK does not ask for the microphone permission itself.
                if (microphone && !FishAgentPermissions.requestMicrophonePermission(this@MainActivity)) {
                    showError("The microphone permission is needed for a voice call.")
                    return@launch
                }
                val auth = sessionAuth(source, parameters)
                conversationForNextCall().startSession(auth, callOptions(source, parameters, microphone))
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
        val before = conversation
        val next = model.forNextCall()
        if (next !== before) yield()
        return next
    }

    /** Hangs up and calls again at once, the way a "call again" button would. */
    private fun restartCall() {
        lifecycleScope.launch {
            showError(null)
            try {
                val source = settings.sessionSource()
                val parameters = settings.sessionParameters()
                val microphone = settings[Settings.microphone]
                // The session first, so that the new call starts right behind the end of the old one.
                val auth = sessionAuth(source, parameters)
                conversation.endSession()
                conversationForNextCall().startSession(auth, callOptions(source, parameters, microphone))
            } catch (_: ConversationStartCancelledException) {
            } catch (error: FishAgentException) {
                showError("${error.code.value}: ${error.message}")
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

    private fun send() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        // The agent answers a typed message in text unless asked to speak.
        conversation.sendUserMessage(text, audio = spokenReply.isChecked)
        input.text.clear()
    }

    /**
     * The agent takes a long silence for idleness and hangs up. Someone who is
     * typing is not idle, so the agent is told, at most once a second.
     */
    private fun typing() {
        val now = SystemClock.elapsedRealtime()
        if (input.text.isEmpty() || now - toldOfActivity < 1_000) return
        if (conversation.status.value != ConversationStatus.CONNECTED) return
        toldOfActivity = now
        conversation.sendUserActivity()
        model.note("sendUserActivity()")
    }

    private var toldOfActivity = 0L

    /** Once, and only when someone taps: the dialog would get in the way of a scripted check. */
    private suspend fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (!settings.firstAskForNotifications()) return
        suspendCancellableCoroutine { continuation ->
            lateinit var request: ActivityResultLauncher<String>
            request = activityResultRegistry.register("notifications", ActivityResultContracts.RequestPermission()) {
                request.unregister()
                // Allowed or not, the call goes on. Without the permission it only has no visible notification.
                if (continuation.isActive) continuation.resume(Unit)
            }
            continuation.invokeOnCancellation { request.unregister() }
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // ---- state to screen ----

    /** Turns one Conversation's flows into what is on screen, until another Conversation takes its place. */
    private suspend fun observe(conversation: Conversation): Unit = coroutineScope {
        optionsView.text = "Echo cancellation: ${model.echoCancellation.value}. " +
            "Muted-speech detection: ${if (model.mutedSpeechDetection) "on" else "off"}. " +
            "Both are in the settings, and a change applies from the next call."
        log("conversation", "echoCancellation" to model.echoCancellation.value, "mutedSpeechDetection" to model.mutedSpeechDetection)
        launch {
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
                againButton.isEnabled = live
                muteButton.isEnabled = live
                muteButton.text = if (muted) "Unmute" else "Mute"
                interruptButton.isEnabled = live
                routeGroup.check(routeIds.getOrElse(audioRoutes.indexOf(route)) { View.NO_ID })
                statusView.text = buildString {
                    append(status.name.lowercase())
                    if (live) append(" · agent ${mode.name.lowercase()}")
                    endReason?.let { append(" · ${it.value}") }
                }
                showSession(conversation)
                log("state", "status" to status.name, "mode" to mode.name, "muted" to muted, "route" to route.value, "endReason" to endReason?.value)
            }.collect {}
        }
        launch {
            conversation.outputVolume.collect { volume ->
                volumeBar.progress = (volume * volumeBar.max).roundToInt()
                volumeView.text = String.format(Locale.US, " %.2f", volume)
                log("volume", "value" to volume)
            }
        }
        launch { meter(conversation.outputLevel, agentLevel, logAs = "agent-level") }
        launch { meter(conversation.inputLevel, microphoneLevel, logAs = "microphone-level") }
        launch {
            conversation.messages.collect { messages ->
                show(messagesView, messages.joinToString("\n\n") { it.render() })
            }
        }
        launch {
            // A hold starts and ends by itself. The app only shows it.
            conversation.onHold.collect { held ->
                holdView.visibility = if (held) View.VISIBLE else View.GONE
                log("hold", "onHold" to held)
            }
        }
        launch {
            combine(conversation.activeAudioOutput, conversation.availableAudioOutputs) { active, available ->
                activeRouteView.text = active?.let(::routeName) ?: "Nothing: there is no call"
                // Before a call any route can be asked for. During one, the routes the call can play on.
                audioRoutes.forEachIndexed { index, route ->
                    routeGroup.findViewById<View>(routeIds[index]).isEnabled =
                        active == null || route == AudioOutputRoute.AUTO || route in available
                }
                log("routes", "active" to active?.value, "available" to available.joinToString(",") { it.value })
            }.collect {}
        }
        launch {
            conversation.events.collect { event ->
                model.note(event.toString())
                when (event) {
                    // A failure that does not end the call. The end of a call arrives as Disconnect.
                    is ConversationEvent.Error ->
                        if (event.error.recovered != true) showError("${event.error.code.value}: ${event.error.message}")
                    is ConversationEvent.Message -> log("message", "role" to event.role.name, "text" to event.text)
                    is ConversationEvent.ToolCallStarted -> log("tool.started", "tool" to event.toolName, "source" to event.source.value)
                    is ConversationEvent.ToolCallCompleted -> log("tool.completed", "tool" to event.toolName, "output" to event.output)
                    is ConversationEvent.ToolCallFailed -> log("tool.failed", "tool" to event.toolName, "error" to event.error)
                    is ConversationEvent.Connect -> {
                        showSession(conversation)
                        log("connect", "sessionId" to event.sessionId)
                    }
                    is ConversationEvent.Disconnect -> log("disconnect", "reason" to event.reason.value)
                    // At most one every 3 seconds while the user goes on talking.
                    is ConversationEvent.MutedSpeech -> {
                        log("muted-speech", "level" to event.level)
                        Toast.makeText(this@MainActivity, "You are muted", Toast.LENGTH_SHORT).show()
                    }
                    else -> Unit
                }
                if (event is ConversationEvent.Error) log("error", "code" to event.error.code.value, "recovered" to event.error.recovered)
                if (model.tab == Tab.TRANSCRIPT) showTranscript()
            }
        }
        launch {
            model.countingFrames.collectLatest { counting ->
                framesBox.isChecked = counting
                if (counting) countFrames(conversation) else framesView.text = ""
            }
        }
    }

    /**
     * Shows a level on a bar. The SDK measures a level only while it is
     * collected, so the meter collects it only while the screen is visible.
     */
    private suspend fun meter(level: StateFlow<Float>, bar: ProgressBar, logAs: String) {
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

    /**
     * Listens to both sides of the call's audio and shows, once a second, how
     * many frames each side delivered and in what format. A real app would
     * copy the samples out here, to record or to draw them.
     */
    private suspend fun countFrames(conversation: Conversation) {
        val agent = FrameCounter()
        val microphone = FrameCounter()
        conversation.setAgentAudioFrameListener(agent)
        conversation.setMicrophoneAudioFrameListener(microphone)
        try {
            while (true) {
                delay(1_000)
                val fromAgent = agent.frames.getAndSet(0)
                val fromMicrophone = microphone.frames.getAndSet(0)
                framesView.text = "Agent: $fromAgent frames a second, ${agent.format}\n" +
                    "Microphone: $fromMicrophone frames a second, ${microphone.format}"
                log(
                    "frames",
                    "agent" to fromAgent,
                    "agent-format" to agent.format,
                    "microphone" to fromMicrophone,
                    "microphone-format" to microphone.format,
                )
            }
        } finally {
            // Nobody reads the counters any more.
            conversation.setAgentAudioFrameListener(null)
            conversation.setMicrophoneAudioFrameListener(null)
        }
    }

    private fun ChatMessage.render(): String {
        val who = if (role == MessageRole.USER) "You" else "Agent"
        return "$who: $text${if (isFinal) "" else " …"}"
    }

    /** The session's ID is what a call is looked up by afterwards, so it can be selected and copied. */
    private fun showSession(conversation: Conversation) {
        sessionView.text = conversation.sessionId?.let { "session $it" }.orEmpty()
    }

    /** Every segment either side said, as the SDK holds it. It is a snapshot, so it is read again when shown. */
    private fun showTranscript() {
        show(
            transcriptView,
            conversation.transcript.joinToString("\n") { segment ->
                val who = if (segment.role == MessageRole.USER) "user " else "agent"
                "$who ${if (segment.isFinal) "final  " else "partial"} ${segment.segmentId}\n      ${segment.text}"
            },
        )
    }

    /** Puts text on one of the tabs. The tab follows its newest line, unless someone scrolled up to read. */
    private fun show(view: TextView, text: String) {
        val scroll = view.parent as ScrollView
        val atEnd = scroll.scrollY + scroll.height >= view.height - dp(24)
        view.text = text
        // Not fullScroll, which also moves the focus, away from a message that is being typed.
        if (atEnd) scroll.post { scroll.scrollTo(0, view.height) }
    }

    private fun showTab(tab: Tab) {
        model.tab = tab
        for ((each, panel) in panels) panel.visibility = if (each == tab) View.VISIBLE else View.GONE
        for ((each, button) in tabButtons) {
            button.setTypeface(null, if (each == tab) Typeface.BOLD else Typeface.NORMAL)
            button.alpha = if (each == tab) 1f else 0.6f
        }
        when (tab) {
            Tab.TRANSCRIPT -> showTranscript()
            Tab.EVENTS -> show(eventsView, model.happened.value.joinToString("\n"))
            else -> Unit
        }
    }

    private fun showError(message: String?) {
        errorView.text = message.orEmpty()
        errorView.visibility = if (message == null) View.GONE else View.VISIBLE
        if (message != null) {
            log("shown-error", "message" to message)
            model.note("error shown: $message")
        }
    }

    // ---- layout ----

    private fun buildLayout(): View {
        val padding = dp(16)
        statusView = TextView(this).apply {
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
        }
        holdView = TextView(this).apply {
            text = "On hold: another app has the audio. The call resumes by itself."
            visibility = View.GONE
        }
        sessionView = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
        }
        val settingsButton = button("Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(
                LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(statusView)
                    addView(holdView)
                    addView(sessionView)
                },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
            )
            addView(settingsButton)
        }
        errorView = TextView(this).apply {
            setTextColor(0xFFB3261E.toInt())
            setTextIsSelectable(true)
            visibility = View.GONE
        }

        callButton = button("Start call", narrow = true) {
            when (conversation.status.value) {
                ConversationStatus.CONNECTING, ConversationStatus.CONNECTED, ConversationStatus.RECONNECTING -> endCall()
                else -> startCall(byHand = true)
            }
        }
        againButton = button("Call again", narrow = true) { restartCall() }
        muteButton = button("Mute", narrow = true) { setMuted(!conversation.micMuted.value) }
        // Stops the agent's current reply.
        interruptButton = button("Interrupt", narrow = true) { conversation.interrupt() }
        val buttons = evenRow(callButton, againButton, muteButton, interruptButton)

        agentLevel = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        microphoneLevel = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val levels = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply { text = "Agent " })
            addView(agentLevel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply { text = "  You " })
            addView(microphoneLevel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }

        val tabs = evenRow(
            *Tab.values().map { tab ->
                Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                    text = tab.title
                    narrow()
                    setOnClickListener { showTab(tab) }
                    tabButtons[tab] = this
                }
            }.toTypedArray(),
        )
        messagesView = TextView(this).apply { textSize = 15f }
        transcriptView = logView()
        eventsView = logView()
        val panelArea = FrameLayout(this).apply {
            addView(panel(Tab.CHAT, messagesView))
            addView(panel(Tab.TRANSCRIPT, transcriptView))
            addView(panel(Tab.EVENTS, eventsView))
            addView(panel(Tab.AUDIO, buildAudioTab()))
        }

        input = EditText(this).apply {
            hint = "Message"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(text: Editable?) = typing()
            })
        }
        spokenReply = CheckBox(this).apply { text = "Spoken reply" }
        val composer = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(input, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(spokenReply)
            addView(button("Send") { send() })
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            keepClearOfSystemBars(padding)
            addView(top)
            addView(errorView)
            addView(buttons)
            addView(levels)
            addView(tabs)
            addView(panelArea, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(composer)
        }
    }

    /** Where the agent plays, how loud, and the audio itself as frames. */
    private fun buildAudioTab(): View {
        activeRouteView = TextView(this)
        routeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            audioRoutes.forEachIndexed { index, route ->
                addView(
                    RadioButton(this@MainActivity).apply {
                        id = routeIds[index]
                        text = routeName(route)
                    },
                )
            }
            // Also called when the screen follows the Conversation, which changes nothing.
            setOnCheckedChangeListener { _, id ->
                val route = audioRoutes.getOrNull(routeIds.indexOf(id))
                if (route != null && route != conversation.audioOutput.value) conversation.setAudioOutput(route)
            }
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
        volumeView = TextView(this)
        val volume = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(volumeBar, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(volumeView)
        }
        framesBox = CheckBox(this).apply {
            text = "Count the audio frames of both sides"
            setOnCheckedChangeListener { _, checked -> model.countingFrames.value = checked }
        }
        framesView = TextView(this)
        optionsView = TextView(this).apply { textSize = 12f }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading("The agent plays on"))
            addView(activeRouteView)
            addView(heading("Ask for"))
            addView(routeGroup)
            addView(heading("The agent's volume"))
            addView(volume)
            addView(framesBox)
            addView(framesView)
            addView(optionsView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        }
    }

    private fun button(text: String, narrow: Boolean = false, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        if (narrow) narrow()
        setOnClickListener { onClick() }
    }

    /** Four of these fit side by side on a phone 320 dp wide, each with its name on one line. */
    private fun Button.narrow() {
        isAllCaps = false
        textSize = 13f
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(2), paddingTop, dp(2), paddingBottom)
    }

    /** A row whose views share the width evenly, so that it fits a narrow phone. */
    private fun evenRow(vararg views: View) = LinearLayout(this).apply {
        for (view in views) addView(view, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    /** A route as the screen names it: "Wired headset" for `wired_headset`. */
    private fun routeName(route: AudioOutputRoute): String = route.value.replace('_', ' ').replaceFirstChar { it.uppercase() }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(8), 0, 0)
    }

    private fun logView() = TextView(this).apply {
        textSize = 12f
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
    }

    private fun panel(tab: Tab, content: View) = ScrollView(this).apply {
        addView(content)
        panels[tab] = this
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // ---- scripted checks ----

    /** One line per state change and event, for reading with `adb logcat -s FishExample`. */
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
        val text = intent.getStringExtra("text")
        // A key is not for the log.
        log("cmd", "cmd" to command, "text" to if (command == "start-key") "…" else text)
        // text is "first|second|third"; an empty or missing part is none.
        fun part(index: Int): String? = text.orEmpty().split("|").getOrNull(index)?.ifEmpty { null }
        when (command) {
            "start" -> startCall(microphone = true)
            "start-text" -> startCall(microphone = false)
            // text is "agentId|serverUrl|origin"; the last two are optional.
            "start-public" -> startCall(
                microphone = true,
                source = SessionSource.PublicAgent(part(0).orEmpty(), part(1), part(2)),
                parameters = SessionParameters(),
            )
            // text is "apiKey|agentId|serverUrl"; the last one is optional.
            "start-key" -> startCall(
                microphone = true,
                source = SessionSource.ApiKey(part(0).orEmpty(), part(1).orEmpty(), part(2)),
                parameters = SessionParameters(),
            )
            "hangup" -> endCall()
            "restart" -> restartCall()
            "mute" -> setMuted(true)
            "unmute" -> setMuted(false)
            "msg" -> conversation.sendUserMessage(text.orEmpty())
            "interrupt" -> conversation.interrupt()
            "route" -> audioRoutes.firstOrNull { it.value == text }?.let(conversation::setAudioOutput)
            // text is on or off: logs once a second how many audio frames each side of the call delivered.
            "frames" -> model.countingFrames.value = text != "off"
            // text is a number from 0 to 1.
            "volume" -> text?.toFloatOrNull()?.takeUnless { it.isNaN() }?.let(conversation::setOutputVolume)
            // text is chat, transcript, events or audio.
            "tab" -> Tab.values().firstOrNull { it.name.equals(text, ignoreCase = true) }?.let(::showTab)
            "settings" -> startActivity(Intent(this, SettingsActivity::class.java))
            // text is "name=value": a setting, by the name it is stored under in Settings.kt.
            "set" -> settings.store(text.orEmpty().substringBefore('='), text.orEmpty().substringAfter('=', ""))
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
