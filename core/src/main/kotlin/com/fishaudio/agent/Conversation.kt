package com.fishaudio.agent

import android.content.Context
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.FrameTap
import com.fishaudio.agent.internal.audio.MeasuredLevel
import com.fishaudio.agent.internal.audio.agentLevels
import com.fishaudio.agent.internal.audio.microphoneLevels
import com.fishaudio.agent.internal.audio.session.AudioRoutes
import com.fishaudio.agent.internal.audio.session.AudioSessionListener
import com.fishaudio.agent.internal.audio.session.CallAudioSession
import com.fishaudio.agent.internal.platform.AndroidEnvironment
import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.platform.ConversationEnvironment
import com.fishaudio.agent.internal.session.AgentSession
import com.fishaudio.agent.internal.session.SessionDependencies
import com.fishaudio.agent.internal.transport.CallAudio
import com.fishaudio.agent.internal.transport.CaptureOptions
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A voice conversation with a Fish Audio agent, and what a phone needs around
 * it: audio routing and, for calls with the microphone on, the foreground
 * service that keeps the microphone running in the background.
 *
 * Create one and keep it (in a ViewModel, for example). It can make any number
 * of calls, one at a time. Read state from the flows; [events] tells what
 * happened. Call [close] when you are done with it.
 *
 * ```
 * val conversation = Conversation(context)
 * if (FishAgentPermissions.requestMicrophonePermission(activity)) {
 *     conversation.startSession(SessionAuth.Token(SessionToken.fromJson(responseBody)))
 * }
 * ```
 *
 * Methods can be called from any thread. The work, the flows' updates and
 * client tools run on the main thread.
 *
 * Only one call can run in an app at a time, whichever `Conversation` makes it.
 */
public class Conversation internal constructor(
    private val defaults: SessionOptions,
    private val options: ConversationOptions,
    private val environment: ConversationEnvironment,
) : AutoCloseable {
    /**
     * @param context any context; only the application context is kept.
     * @param defaults options for every call. [startSession] can adjust them per call.
     * @param options what the conversation needs from the phone around its calls.
     */
    public constructor(
        context: Context,
        defaults: SessionOptions = SessionOptions(),
        options: ConversationOptions = ConversationOptions(),
    ) : this(defaults, options, AndroidEnvironment(context))

    private val scope = environment.scope
    private val dispatcher = checkNotNull(scope.coroutineContext[ContinuationInterceptor])

    private val _status = MutableStateFlow(ConversationStatus.IDLE)
    private val _mode = MutableStateFlow(AgentMode.LISTENING)
    private val _micMuted = MutableStateFlow(false)
    private val _audioOutput = MutableStateFlow(options.audioOutput)
    private val _activeAudioOutput = MutableStateFlow<AudioOutputRoute?>(null)
    private val _availableAudioOutputs = MutableStateFlow<Set<AudioOutputRoute>>(emptySet())
    private val _onHold = MutableStateFlow(false)
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val _endReason = MutableStateFlow<EndReason?>(null)

    /** The audio of the call that holds the platform. `null` without one, and when its transport offers none. */
    private val callAudio = MutableStateFlow<CallAudio?>(null)
    private val _outputVolume = MutableStateFlow(1f)
    private val _events = MutableSharedFlow<ConversationEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** `IDLE` before the first call and after a start that failed. Stays `ENDED` after a call until the next one starts. */
    public val status: StateFlow<ConversationStatus> = _status.asStateFlow()

    /** What the agent is doing. `LISTENING` when there is no call: it goes back to that when a call ends. */
    public val mode: StateFlow<AgentMode> = _mode.asStateFlow()

    /**
     * Whether the microphone is muted in the current or last call. It changes
     * once [setMicMuted] has done what it asked, also while a call is starting.
     */
    public val micMuted: StateFlow<Boolean> = _micMuted.asStateFlow()

    /** The route that was asked for. Where the agent's voice plays right now is [activeAudioOutput]. */
    public val audioOutput: StateFlow<AudioOutputRoute> = _audioOutput.asStateFlow()

    /**
     * Where the agent's voice plays in the current call: `SPEAKER`,
     * `EARPIECE`, `WIRED_HEADSET` or `BLUETOOTH`, never `AUTO`. `null` when
     * there is no call, and for the first moment of one.
     *
     * It is the route the call's audio was last sent to. It differs from
     * [audioOutput] when that is `AUTO`, and when the route that was asked
     * for is not there: a call always plays somewhere.
     */
    public val activeAudioOutput: StateFlow<AudioOutputRoute?> = _activeAudioOutput.asStateFlow()

    /**
     * The routes the current call can play on, for a picker: what
     * [setAudioOutput] takes right now, besides `AUTO`. They come in the
     * order `AUTO` prefers them. A headset is in it while it is connected,
     * `EARPIECE` on a phone that has one and no wired headset plugged in.
     * Empty when there is no call.
     */
    public val availableAudioOutputs: StateFlow<Set<AudioOutputRoute>> = _availableAudioOutputs.asStateFlow()

    /**
     * Whether the current call is on hold. A call is held while another app
     * has the audio for a while and Android has promised to give it back: an
     * incoming phone call, for one. Its microphone is then muted and the
     * agent is silent, what the agent was saying is interrupted, and the
     * connection is kept. The call resumes by itself when the audio comes
     * back; there is nothing to call to start or end a hold.
     *
     * [micMuted] and [outputVolume] do not change with a hold: they stay the
     * app's own choices, and apply again when the call resumes.
     *
     * The SDK sends nothing to the agent during a hold, so an agent that
     * hangs up after a time of silence does so on a held call too.
     *
     * `false` when there is no call, and always with
     * [ConversationOptions.holdOnAudioFocusLoss] off.
     */
    public val onHold: StateFlow<Boolean> = _onHold.asStateFlow()

    /**
     * The chat log of the current call, streaming entries included (see
     * [ChatMessage.isFinal]). It stays after the call ends and is emptied when
     * the next call starts. For finished messages only, collect
     * [ConversationEvent.Message] from [events].
     */
    public val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    /**
     * Why the last call ended. `null` during a call and before the first one.
     * It is set before [status] becomes `ENDED`, so it can be read as soon as that shows.
     */
    public val endReason: StateFlow<EndReason?> = _endReason.asStateFlow()

    /**
     * How loud the agent plays in this conversation's calls, from 0 (silent)
     * to 1, the default, which plays the agent's audio as it arrives. Change
     * it with [setOutputVolume].
     */
    public val outputVolume: StateFlow<Float> = _outputVolume.asStateFlow()

    private val agentFrames = FrameTap(CallAudio::addAgentAudioListener, CallAudio::removeAgentAudioListener)
    private val microphoneFrames =
        FrameTap(CallAudio::addMicrophoneAudioListener, CallAudio::removeMicrophoneAudioListener)

    /**
     * How loud the agent's voice is right now, from 0 to 1, for a waveform or
     * an orb. It is the RMS of the agent's audio over the last 30 ms: silence
     * reads 0 and a full-scale sine wave 0.71. Speech stays far below full
     * scale, so a meter usually magnifies the value.
     *
     * The level is measured only while this flow is collected, and it then
     * changes about 30 times a second. It is 0 when nobody collects it (so
     * reading `value` alone always gives 0), while the agent is silent and
     * when there is no call. Stop collecting when the meter is not on screen.
     *
     * It is the level of the agent's voice as it arrives, before
     * [outputVolume] is applied: a lower volume does not lower it.
     */
    public val outputLevel: StateFlow<Float> = MeasuredLevel(scope, callAudio) { it.agentLevels() }.flow

    /**
     * How loud the microphone is right now, from 0 to 1, to show the user
     * that they are heard. It is measured like [outputLevel], and under the
     * same rule: only while this flow is collected.
     *
     * The level is taken from the audio as the phone captures it, after the
     * phone's own processing and before WebRTC's echo canceller, noise
     * suppression and gain control. Where the phone's echo canceller is not
     * in use, the agent's voice coming out of the loudspeaker shows in it.
     *
     * It is 0 while the microphone is muted, while the call is on hold, when
     * there is no call and when nobody collects it.
     */
    public val inputLevel: StateFlow<Float> = MeasuredLevel(
        scope,
        // A muted microphone is not listened to at all, nor is that of a held call: the agent hears neither.
        combine(callAudio, _micMuted, _onHold) { audio, muted, held -> audio.takeUnless { muted || held } },
    ) { it.microphoneLevels() }.flow

    /**
     * What happens during calls. Nothing is replayed: an event emitted before
     * you started collecting is gone, so read state from the flows above. A
     * collector that falls more than 256 events behind loses the oldest ones.
     */
    public val events: SharedFlow<ConversationEvent> = _events.asSharedFlow()

    public val isSpeaking: Boolean get() = _mode.value == AgentMode.SPEAKING

    /** The ID of the current or last call's session. */
    public val sessionId: String? get() = session?.sessionId

    /** Every transcript segment of the current or last call, in conversation order. A snapshot, later segments are not added to it. */
    public val transcript: List<TranscriptSegment> get() = session?.getTranscript().orEmpty()

    /** How far a call has come, and how it ended. */
    private enum class CallPhase {
        /** [startSession] is on its way: getting a session token, connecting. */
        STARTING,

        /** Connected. */
        LIVE,

        /** [endSession] ran. The call shows as ended, and nothing its session still does is shown. */
        HUNG_UP,

        /** It ended without being hung up: its start failed, or the other side or the network ended it. */
        ENDED,
    }

    /**
     * One call, from [startSession] until it has let go of everything it held.
     * Of a conversation's calls only the latest can be starting or live. The
     * one before may still be letting go: the latest waits for that before it
     * takes anything.
     */
    private class Call(
        /** Whether the user's microphone is muted, as asked. Kept here before there is a session to tell. */
        var micMuted: Boolean,
    ) {
        var phase = CallPhase.STARTING

        /** Whether the call is on hold. Its microphone is muted for the session then, whatever [micMuted] says. */
        var held = false

        /**
         * Whether the hold the call is on still has its interrupt to send. A
         * hold interrupts the agent as it begins, which a call that is not
         * live yet cannot do.
         */
        var interruptOwed = false

        /**
         * Taken to tell the session about the microphone. Two things decide
         * it, the app's mute and a hold, and each is told with the other as
         * it is at that moment, one change after the other.
         */
        val microphone = Mutex()

        /**
         * The session ID, or why there is none. Exists before anything about
         * the start is shown, and is completed by the start itself, however it ends.
         */
        val result = CompletableDeferred<String>()

        /** Completed once the call holds nothing anymore. Fails when hanging up failed. */
        val released = CompletableDeferred<Unit>()

        /** The coroutine that runs the start. */
        var job: Job? = null

        /**
         * The session, from the moment it exists. That is before it connects:
         * the agent can call a tool, and the user can type, before the start returns.
         */
        var session: AgentSession? = null

        /** What was asked of the call before [session] existed, in order. */
        val untilCreated = ArrayList<(AgentSession) -> Unit>()

        /** Does [command] to the session now, or as soon as it exists. */
        fun onSession(command: (AgentSession) -> Unit) {
            val created = session
            if (created != null) command(created) else untilCreated.add(command)
        }
    }

    // Everything below is written on the main dispatcher only. `session` is
    // also read by sessionId and transcript, from any thread.

    /** The session of the current or last call that connected. */
    @Volatile
    private var session: AgentSession? = null
    private var latestCall: Call? = null

    /** The call that holds the audio session, the audio route, the call's audio and the call service. */
    private var platformOwner: Call? = null

    /** That call's audio session, from when the phone is set up for the call until it is put back. */
    private var audioSession: CallAudioSession? = null
    private var serviceRunning = false
    private var closed = false
    private val tools = LinkedHashMap(defaults.clientTools)
    private var fallbackTool: ClientToolHandler? = defaults.fallbackClientTool

    /** The call that is starting or live. What is asked of a call goes to it. */
    private val activeCall: Call?
        get() = latestCall?.takeIf { it.phase == CallPhase.STARTING || it.phase == CallPhase.LIVE }

    private val liveSession: AgentSession? get() = latestCall?.takeIf { it.phase == CallPhase.LIVE }?.session

    /**
     * Starts a call and returns its session ID once it is connected. The agent
     * may still be joining then; messages sent early are held until it is ready.
     *
     * Calling this again while a start is on its way, or while a call is live,
     * joins that call and returns its ID. While a call is being hung up, this
     * starts the next one, which waits for the call before to let go of the
     * room and the phone. The start belongs to the conversation, not to the
     * caller: cancelling the calling coroutine stops the wait, not the call.
     * Use [endSession] to hang up.
     *
     * @param configure adjusts [SessionOptions] for this call, starting from the conversation's defaults:
     * `startSession(auth) { microphone = false }`. Client tools set here are added to the conversation's
     * tools for this call, and win over a tool of the same name.
     * @throws FishAgentException when the call cannot be set up. [status] goes back to `IDLE`.
     * @throws ConversationStartCancelledException when [endSession] ran while this was starting.
     * @throws IllegalStateException when another `Conversation` has a call in progress, or after [close].
     */
    public suspend fun startSession(
        auth: SessionAuth,
        configure: SessionOptions.Builder.() -> Unit = {},
    ): String {
        val start = withContext(dispatcher) { beginStart(auth, configure) }
        try {
            return start.await()
        } catch (cancelled: CancellationException) {
            // Either the caller's own coroutine was cancelled, or endSession or close stopped the start.
            currentCoroutineContext().ensureActive()
            throw ConversationStartCancelledException()
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun beginStart(auth: SessionAuth, configure: SessionOptions.Builder.() -> Unit): Deferred<String> {
        check(!closed) { "This Conversation is closed" }
        activeCall?.let { return it.result }
        // The conversation's tools and its fallback tool apply to every call:
        // the block starts from them, and what it sets wins for this call.
        // Tools it names are added to the conversation's, not put in their place.
        // Built before the call slot is claimed: a block that throws leaves nothing held.
        val sessionOptions = defaults.toBuilder()
            .apply {
                clientTools = tools.toMap()
                fallbackClientTool = fallbackTool
            }
            .apply(configure)
            .apply { clientTools = tools + clientTools }
            .build()
        check(CallSlot.claim(this)) {
            "Another Conversation has a call in progress. Only one call can run in an app at a time."
        }

        val previous = latestCall
        val call = Call(micMuted = !sessionOptions.microphone)
        latestCall = call
        _messages.value = emptyList()
        _endReason.value = null
        _micMuted.value = call.micMuted
        _status.value = ConversationStatus.CONNECTING
        // Atomic, so that it runs even when it is hung up on before it began:
        // every start lets go of what it holds and completes its result.
        call.job = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                call.result.complete(runStart(call, previous, auth, sessionOptions))
            } catch (error: Throwable) {
                call.result.completeExceptionally(error)
            }
        }
        return call.result
    }

    private suspend fun runStart(
        call: Call,
        previous: Call?,
        auth: SessionAuth,
        sessionOptions: SessionOptions,
    ): String {
        try {
            // The call before lets go of the room and the phone before this one
            // takes them. Not cancellable: when this one is hung up on while it
            // waits, it still must not give up the call slot before that.
            withContext(NonCancellable) { previous?.released?.join() }
            if (call.phase != CallPhase.STARTING) throw ConversationStartCancelledException()
            if (sessionOptions.microphone && !environment.hasMicrophonePermission()) {
                throw FishAgentException(
                    FishAgentErrorCode.MIC_PERMISSION_DENIED,
                    "The microphone permission is not granted. Ask for it first, for example with " +
                        "FishAgentPermissions.requestMicrophonePermission",
                )
            }
            platformOwner = call
            // Also for a call started without the microphone and unmuted while it waited.
            if (sessionOptions.microphone || !call.micMuted) startCallService()
            val started = AgentSession.start(
                auth,
                sessionOptions,
                SessionDependencies(
                    // Created only once a session token is in hand: a failed session request costs no room.
                    createTransport = { token ->
                        val created = environment.transportRegistry.plugin(token.transport).createTransport(
                            CaptureOptions(options.echoCancellation, options.mutedSpeechDetection),
                        )
                        // A call hung up on by now shows nothing of its audio, and does not set the phone up for one.
                        if (call.phase == CallPhase.STARTING) {
                            // Before the transport connects, so that the phone is set up for a call when the agent's audio arrives.
                            audioSession = environment.audioSession().also { it.start(_audioOutput.value, audioSessionListener(call)) }
                            // Before the agent's first sound, so the call never plays at another volume.
                            created.audio?.setAgentVolume(_outputVolume.value)
                            if (options.mutedSpeechDetection) {
                                created.audio?.setMutedSpeechListener { level -> onMutedSpeech(call, level) }
                            }
                            callAudio.value = created.audio
                            feedFrameListeners()
                        }
                        created.transport
                    },
                    tokens = environment.tokens,
                    scope = scope,
                    onEvent = { event -> onSessionEvent(call, event) },
                    onCreated = { created -> onSessionCreated(call, created) },
                ),
            )
            when {
                // Live since its session connected, and perhaps hung up since: a hangup lets go by itself.
                session === started -> Unit
                // endSession or close ran before it connected. That late
                // session never becomes the conversation's: it is closed
                // before it can keep the microphone or the connection, and
                // before the call slot is given up, cancelled or not.
                call.phase == CallPhase.HUNG_UP -> {
                    withContext(NonCancellable) {
                        try {
                            started.end()
                        } catch (_: Throwable) {
                        }
                    }
                    throw ConversationStartCancelledException()
                }
                // Connect returned while the connection is being restored: live all the same.
                started.status == ConversationStatus.RECONNECTING -> goLive(call, started)
                // It ended while connecting.
                else -> {
                    session = started
                    call.phase = CallPhase.ENDED
                    letGo(call)
                    showEnded(started.endReason)
                }
            }
            return started.sessionId
        } catch (error: Throwable) {
            // A start that was hung up on already shows that the call ended.
            val failed = call.phase == CallPhase.STARTING
            if (failed) call.phase = CallPhase.ENDED
            letGo(call)
            if (failed) {
                // The agent may have begun to think before the start failed.
                resetMode()
                _status.value = ConversationStatus.IDLE
            }
            throw error
        }
    }

    /** [call]'s session has connected: from here on the call is the conversation's, and what is asked of it goes to its session. */
    private fun goLive(call: Call, started: AgentSession) {
        session = started
        call.phase = CallPhase.LIVE
    }

    /** What was asked of [call] before its session existed is done to the session, before it connects. */
    private suspend fun onSessionCreated(call: Call, created: AgentSession) {
        call.session = created
        call.microphone.withLock {
            val muted = call.micMuted || call.held
            if (created.micMuted != muted) created.setMicMuted(muted)
        }
        call.untilCreated.forEach { command -> command(created) }
        call.untilCreated.clear()
    }

    /**
     * Shows that the call is over. The reason and the mode come first, so
     * that whoever sees `ENDED` reads them as they are for the ended call.
     */
    private fun showEnded(reason: EndReason?) {
        _endReason.value = reason
        resetMode()
        _status.value = ConversationStatus.ENDED
    }

    /** Without a call the agent does nothing: what it was doing when the call ended does not go on. */
    private fun resetMode() {
        if (_mode.value == AgentMode.LISTENING) return
        _mode.value = AgentMode.LISTENING
        _events.tryEmit(ConversationEvent.ModeChange(AgentMode.LISTENING))
    }

    private fun onSessionEvent(call: Call, event: ConversationEvent) {
        // A call that was hung up already shows that it ended.
        if (call.phase == CallPhase.HUNG_UP) return
        when (event) {
            is ConversationEvent.StatusChange -> when (event.status) {
                // A call can also end from the other side or the network. The
                // session has its reason by now; the Disconnect event follows.
                // Before the call is live, an end is a failed start; runStart
                // reports that as IDLE.
                ConversationStatus.ENDED -> if (call.phase == CallPhase.LIVE) {
                    call.phase = CallPhase.ENDED
                    letGo(call)
                    showEnded(call.session?.endReason)
                }
                // The session reads CONNECTED once connect has returned. The
                // call is live before anyone sees it connected, and can talk to it.
                ConversationStatus.CONNECTED -> {
                    if (call.phase == CallPhase.STARTING) goLive(call, checkNotNull(call.session))
                    _status.value = event.status
                    interruptIntoHold(call)
                }
                else -> _status.value = event.status
            }
            is ConversationEvent.ModeChange -> {
                _mode.value = event.mode
                interruptIntoHold(call)
            }
            is ConversationEvent.UserTranscript ->
                upsertMessage("user-${event.segmentId}", MessageRole.USER, event.text, event.isFinal)
            is ConversationEvent.AgentResponseDelta ->
                upsertMessage("agent-${event.segmentId}", MessageRole.AGENT, event.text, false)
            is ConversationEvent.AgentResponse ->
                upsertMessage("agent-${event.segmentId}", MessageRole.AGENT, event.text, true)
            else -> Unit
        }
        // Also when whoever was told of it just now hung up: the end, which
        // the hangup has emitted, stays the last thing the call emits.
        if (call.phase != CallPhase.HUNG_UP) _events.tryEmit(event)
    }

    private fun onMutedSpeech(call: Call, level: Float) {
        // Only for the call that is live, and only while it is muted: a report
        // that was on its way when the user unmuted or hung up says nothing.
        // Nor on hold: its microphone is muted then without the user having muted it.
        if (call.phase != CallPhase.LIVE || !call.micMuted || call.held) return
        _events.tryEmit(ConversationEvent.MutedSpeech(level))
    }

    /** What [call]'s audio session tells, brought to the conversation's dispatcher. */
    private fun audioSessionListener(call: Call) = object : AudioSessionListener {
        override fun onRoutes(routes: AudioRoutes) {
            scope.launch { onAudioRoutes(call, routes) }
        }

        override fun onWaitingForFocus(waiting: Boolean) {
            scope.launch { onWaitingForFocus(call, waiting) }
        }
    }

    /** A call is held for as long as it waits for audio focus that Android will give it. */
    private suspend fun onWaitingForFocus(call: Call, waiting: Boolean) {
        if (!options.holdOnAudioFocusLoss) return
        // Only for a call that still has the phone's audio: one that ended is not held or resumed anymore.
        if (platformOwner !== call || (call.phase != CallPhase.STARTING && call.phase != CallPhase.LIVE)) return
        if (call.held == waiting) return
        call.held = waiting
        showHold(waiting)
        callAudio.value?.setAgentVolume(agentVolume())
        feedFrameListeners()
        // What the agent was saying when the hold began is not said into it. A call that is not
        // live yet has no agent to interrupt: it does when the agent begins to speak into the hold.
        if (waiting && call.phase == CallPhase.LIVE) call.session?.interrupt()
        call.interruptOwed = waiting && call.phase != CallPhase.LIVE
        try {
            call.microphone.withLock { call.session?.setMicMuted(call.micMuted || call.held) }
        } catch (error: FishAgentException) {
            if (call.phase != CallPhase.HUNG_UP) _events.tryEmit(ConversationEvent.Error(error))
        }
    }

    /**
     * A call that started held interrupts the agent once it speaks: its
     * greeting, which the user would not hear. That is the one interrupt of
     * the hold, sent when there is something to interrupt.
     */
    private fun interruptIntoHold(call: Call) {
        if (!call.interruptOwed || call.phase != CallPhase.LIVE || _mode.value != AgentMode.SPEAKING) return
        call.interruptOwed = false
        call.session?.interrupt()
    }

    private fun showHold(held: Boolean) {
        if (_onHold.value == held) return
        _onHold.value = held
        _events.tryEmit(ConversationEvent.HoldChange(held))
    }

    /** How loud the agent plays right now: as [outputVolume] says, and not at all while the call is held. */
    private fun agentVolume(): Float = if (_onHold.value) 0f else _outputVolume.value

    private fun onAudioRoutes(call: Call, routes: AudioRoutes) {
        // Only for a call that still shows its audio: a report that was on
        // its way when the call ended says nothing.
        if (platformOwner !== call || (call.phase != CallPhase.STARTING && call.phase != CallPhase.LIVE)) return
        showAudioRoutes(routes.active, routes.available)
    }

    private fun showAudioRoutes(active: AudioOutputRoute?, available: Set<AudioOutputRoute>) {
        if (active == _activeAudioOutput.value && available == _availableAudioOutputs.value) return
        _activeAudioOutput.value = active
        _availableAudioOutputs.value = available
        _events.tryEmit(ConversationEvent.AudioOutputChange(active, available))
    }

    private fun upsertMessage(key: String, role: MessageRole, text: String, isFinal: Boolean) {
        val entry = ChatMessage(key, role, text, isFinal)
        val current = _messages.value
        val index = current.indexOfFirst { it.key == key }
        _messages.value = if (index == -1) current + entry else current.toMutableList().also { it[index] = entry }
    }

    private fun startCallService() {
        val notification = options.callNotification ?: return
        if (serviceRunning) return
        serviceRunning = environment.startCallService(notification)
    }

    /** Stops showing [call]'s audio: its levels, its frames, its muted speech, its routes. Its room may still be on its way out. */
    private fun detachAudio(call: Call) {
        if (platformOwner !== call) return
        callAudio.value?.setMutedSpeechListener(null)
        callAudio.value = null
        showHold(false)
        feedFrameListeners()
        showAudioRoutes(null, emptySet())
    }

    /**
     * [call] has let go of its room. Releases what it still holds of the
     * phone, and the call slot unless the next call is on its way.
     */
    private fun letGo(call: Call, failure: Throwable? = null) {
        detachAudio(call)
        if (platformOwner === call) {
            platformOwner = null
            audioSession?.end()
            audioSession = null
            if (serviceRunning) {
                serviceRunning = false
                environment.stopCallService()
            }
        }
        if (activeCall == null) CallSlot.release(this)
        if (failure == null) call.released.complete(Unit) else call.released.completeExceptionally(failure)
    }

    /** Ends [call] for the conversation at once. It lets go of the room and the phone in the background. */
    private fun hangUp(call: Call) {
        val wasLive = call.phase == CallPhase.LIVE
        call.phase = CallPhase.HUNG_UP
        detachAudio(call)
        if (!wasLive) {
            showEnded(null)
            // Stops the session request or the connect where it is, before the
            // microphone is captured. The start lets go of what it holds as it stops.
            call.job?.cancel()
            return
        }
        showEnded(EndReason.USER_HANGUP)
        // What the session reports as it ends, reported now: from here on nothing of it is shown.
        _events.tryEmit(ConversationEvent.StatusChange(ConversationStatus.ENDED))
        _events.tryEmit(ConversationEvent.Disconnect(EndReason.USER_HANGUP))
        val hungUp = checkNotNull(call.session)
        scope.launch {
            val failure = try {
                hungUp.end()
                null
            } catch (error: Throwable) {
                error
            }
            letGo(call, failure)
        }
    }

    /**
     * Hangs up. Safe to call at any time, also while a call is still starting:
     * that start is stopped where it is, fails with
     * [ConversationStartCancelledException], and its session, if one was
     * created, is closed. Does nothing when there is no call.
     *
     * The call shows as ended at once: [status] is `ENDED`, with [endReason]
     * `USER_HANGUP` for a call that had connected, and nothing more is sent
     * to it. This returns once the call has let go of the room and the phone.
     * [startSession] does not have to wait for that.
     */
    public suspend fun endSession(): Unit = withContext(dispatcher) {
        val call = activeCall?.also(::hangUp)
            // Hung up already and still letting go: this waits for it too.
            ?: latestCall?.takeIf { it.phase == CallPhase.HUNG_UP && !it.released.isCompleted }
            ?: return@withContext
        call.released.await()
    }

    /**
     * Mutes or unmutes the microphone. After a start without the microphone,
     * the first unmute captures it. While a call is starting, this takes effect
     * before the microphone is captured: a call muted then captures nothing
     * until it is unmuted. Does nothing when there is no call.
     *
     * While the call is on hold ([onHold]) its microphone stays muted for the
     * agent. [micMuted] has the new choice at once, and the choice applies
     * when the call resumes.
     */
    public suspend fun setMicMuted(muted: Boolean): Unit = withContext(dispatcher) {
        val call = activeCall ?: return@withContext
        if (!muted) {
            if (!environment.hasMicrophonePermission()) {
                throw FishAgentException(
                    FishAgentErrorCode.MIC_PERMISSION_DENIED,
                    "The microphone permission is not granted. Ask for it first, for example with " +
                        "FishAgentPermissions.requestMicrophonePermission",
                )
            }
            // A call started without the microphone runs no service; it needs one from here on.
            if (platformOwner === call) startCallService()
        }
        // Before the session exists, the call keeps it, and the session is created with it.
        // On hold the session's microphone stays muted, and this choice applies when the call resumes.
        call.microphone.withLock {
            call.session?.setMicMuted(muted || call.held)
            call.micMuted = muted
        }
        // Unless the call was hung up meanwhile: the flows are the next call's by now.
        if (call === activeCall) {
            _micMuted.value = muted
            feedFrameListeners()
        }
    }

    /**
     * Sends a typed message. The agent answers in text only unless [audio] is
     * true. A message sent while the call is starting is held until the agent
     * is ready. Does nothing when there is no call.
     */
    public fun sendUserMessage(text: String, audio: Boolean = false) {
        scope.launch { activeCall?.onSession { it.sendUserMessage(text, audio) } }
    }

    /**
     * Tells the agent the user is active (typing, for one), so silence is not
     * taken for idleness. Does nothing until the call has connected.
     */
    public fun sendUserActivity() {
        scope.launch { liveSession?.sendUserActivity() }
    }

    /** Stops the agent's current reply. Does nothing until the call has connected. */
    public fun interrupt() {
        scope.launch { liveSession?.interrupt() }
    }

    /**
     * Changes where the agent's voice plays, now and for later calls.
     *
     * During a call, a route that is not in [availableAudioOutputs] is not
     * taken: [audioOutput] and [activeAudioOutput] stay as they are, and
     * [events] has a [ConversationEvent.Error] with
     * [FishAgentErrorCode.DEVICE_CHANGE_FAILED]. `AUTO` is always taken.
     *
     * Without a call any route is taken, for the next call. A call that
     * starts with a route the phone does not have then, a headset that is
     * not connected for one, plays where it can and moves to that route when
     * it comes.
     */
    public fun setAudioOutput(route: AudioOutputRoute) {
        scope.launch {
            // Known once the call's audio session has reported its routes.
            val inCall = _activeAudioOutput.value != null
            if (inCall && route != AudioOutputRoute.AUTO && route !in _availableAudioOutputs.value) {
                _events.tryEmit(
                    ConversationEvent.Error(
                        FishAgentException(
                            FishAgentErrorCode.DEVICE_CHANGE_FAILED,
                            "The call cannot play on $route right now. It can play on: ${_availableAudioOutputs.value.joinToString()}",
                        ),
                    ),
                )
                return@launch
            }
            _audioOutput.value = route
            audioSession?.route(route)
        }
    }

    /**
     * Sets how loud the agent plays, from 0 (silent) to 1 (as its audio
     * arrives), for the current call and every later one. A value outside
     * that range is brought into it. [outputVolume] has the new value when
     * this returns.
     *
     * It is a gain on the agent's audio in this conversation's calls and
     * nothing else: the phone's volume setting and other apps' audio stay as
     * they are, and the phone's volume buttons work on top of it.
     * [outputLevel] is measured before this gain.
     *
     * @throws IllegalArgumentException when [volume] is not a number.
     */
    public fun setOutputVolume(volume: Float) {
        require(!volume.isNaN()) { "The volume is not a number" }
        _outputVolume.value = volume.coerceIn(0f, 1f)
        // The newest value, whichever call to this method gets here last.
        scope.launch { callAudio.value?.setAgentVolume(agentVolume()) }
    }

    /**
     * Sets who receives the agent's audio as PCM frames, to record, draw or
     * analyse it, or nobody with `null`. One listener at a time: a new one
     * replaces the one before. It is used for the call in progress and for
     * every later call, and can be set before the first.
     *
     * The frames are the agent's voice as it arrives, before [outputVolume]
     * is applied. The listener is called on an audio thread; see
     * [AudioFrameListener.onAudioFrame] for what it must not do. A listener
     * that throws does not end the call.
     *
     * Once this returns, the listener that was set before is not called
     * again. Nor is any listener called after [endSession] has returned, until
     * the next call. Called from another thread while the previous listener is
     * at work, this waits for it to return.
     */
    public fun setAgentAudioFrameListener(listener: AudioFrameListener?) {
        agentFrames.setListener(listener)
        scope.launch { feedFrameListeners() }
    }

    /**
     * Sets who receives the microphone's audio as PCM frames, or nobody with
     * `null`. The rules are those of [setAgentAudioFrameListener].
     *
     * The frames are the audio as the phone captures it, like [inputLevel]:
     * after the phone's own processing, before the call's. The listener is not
     * called while the microphone is muted, nor in a call started without the
     * microphone until the first unmute.
     */
    public fun setMicrophoneAudioFrameListener(listener: AudioFrameListener?) {
        microphoneFrames.setListener(listener)
        scope.launch { feedFrameListeners() }
    }

    /**
     * Points the frame listeners at the call's audio as it is now: none
     * without a call, and none for a muted microphone, which is not handed
     * out. To be called on every change of the call's audio, of mute and of a
     * listener.
     */
    private fun feedFrameListeners() {
        val audio = callAudio.value
        agentFrames.follow(audio)
        microphoneFrames.follow(audio.takeUnless { _micMuted.value || _onHold.value })
    }

    /** Registers a client tool for the current call, also one that is still starting, and every later one. */
    public fun registerClientTool(name: String, handler: ClientToolHandler) {
        scope.launch {
            tools[name] = handler
            activeCall?.onSession { it.registerClientTool(name, handler) }
        }
    }

    /**
     * Removes a client tool, for the current call and every later one. A call
     * to it that is already running finishes and sends its result. Later
     * calls go to the fallback tool when there is one (see
     * [setFallbackClientTool]) and fail as an unregistered tool
     * otherwise. Does nothing when no tool has that name.
     */
    public fun unregisterClientTool(name: String) {
        scope.launch {
            tools.remove(name)
            activeCall?.onSession { it.unregisterClientTool(name) }
        }
    }

    /**
     * Sets the tool that answers every call to a tool with no handler of its
     * own, for the current call and every later one. It takes the place of
     * [SessionOptions.fallbackClientTool] from the conversation's defaults.
     * `null` removes it.
     */
    public fun setFallbackClientTool(handler: ClientToolHandler?) {
        scope.launch {
            fallbackTool = handler
            activeCall?.onSession { it.setFallbackClientTool(handler) }
        }
    }

    /** Ends the call, if any, and releases the conversation. It cannot be used afterwards. */
    override fun close() {
        scope.launch {
            if (closed) return@launch
            closed = true
            try {
                endSession()
            } catch (_: Throwable) {
            } finally {
                // A closed conversation makes no call again: it never keeps
                // another one from starting, even when its hangup failed.
                CallSlot.release(this@Conversation)
                scope.cancel()
            }
        }
    }
}

/**
 * A call to [Conversation.startSession] ended without a call because
 * [Conversation.endSession] or [Conversation.close] ran while it was starting.
 * Nothing is wrong and there is nothing to show the user.
 */
public class ConversationStartCancelledException internal constructor() :
    IllegalStateException("The conversation start was cancelled by endSession")
