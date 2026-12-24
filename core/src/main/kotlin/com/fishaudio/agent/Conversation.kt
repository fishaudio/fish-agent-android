package com.fishaudio.agent

import android.content.Context
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.FrameTap
import com.fishaudio.agent.internal.audio.MeasuredLevel
import com.fishaudio.agent.internal.audio.agentLevels
import com.fishaudio.agent.internal.audio.microphoneLevels
import com.fishaudio.agent.internal.platform.AndroidEnvironment
import com.fishaudio.agent.internal.platform.CallSlot
import com.fishaudio.agent.internal.platform.ConversationEnvironment
import com.fishaudio.agent.internal.session.AgentSession
import com.fishaudio.agent.internal.session.SessionDependencies
import com.fishaudio.agent.internal.transport.AudioRouter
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

    public val micMuted: StateFlow<Boolean> = _micMuted.asStateFlow()

    /** The route that was asked for. It is not the device audio is playing on right now. */
    public val audioOutput: StateFlow<AudioOutputRoute> = _audioOutput.asStateFlow()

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
     * It is 0 while the microphone is muted, when there is no call and when
     * nobody collects it.
     */
    public val inputLevel: StateFlow<Float> = MeasuredLevel(
        scope,
        // A muted microphone is not listened to at all.
        combine(callAudio, _micMuted) { audio, muted -> audio.takeUnless { muted } },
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

    /** One call to [startSession] that is still on its way. */
    private class PendingStart {
        /**
         * The session ID, or why there is none. Exists before anything about
         * the start is shown, and is completed by the start itself, however it ends.
         */
        val result = CompletableDeferred<String>()

        /** The coroutine that runs the start. */
        var job: Job? = null

        /** [endSession] or [close] ran while this was starting. */
        var cancelled = false

        /** This start's session became the conversation's session. */
        var published = false

        /**
         * The session, from the moment it exists. That is before it connects,
         * and the agent can call a tool before the start returns.
         */
        var session: AgentSession? = null

        /** Changes to the tools made before [session] existed. Its options were already taken. */
        val toolChanges = ArrayList<(AgentSession) -> Unit>()
    }

    // Everything below is written on the main dispatcher only. `session` is
    // also read by sessionId and transcript, from any thread.
    @Volatile
    private var session: AgentSession? = null
    private var sessionStart: PendingStart? = null
    private var starting: PendingStart? = null

    /** The start whose call holds the audio route and the call service. */
    private var platformOwner: PendingStart? = null
    private var router: AudioRouter? = null
    private var serviceRunning = false
    private var closed = false
    private val tools = LinkedHashMap(defaults.clientTools)
    private var fallbackTool: ClientToolHandler? = defaults.fallbackClientTool

    private val liveSession: AgentSession? get() = session?.takeIf { it.status != ConversationStatus.ENDED }

    /**
     * Starts a call and returns its session ID once it is connected. The agent
     * may still be joining then; messages sent early are held until it is ready.
     *
     * Calling this again while a start is on its way, or while a call is live,
     * joins that call and returns its ID. The start belongs to the
     * conversation, not to the caller: cancelling the calling coroutine stops
     * the wait, not the call. Use [endSession] to hang up.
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
        liveSession?.let { return CompletableDeferred(it.sessionId) }
        val previous = starting
        if (previous != null && !previous.cancelled) return previous.result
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

        val pending = PendingStart()
        starting = pending
        _messages.value = emptyList()
        _endReason.value = null
        _status.value = ConversationStatus.CONNECTING
        // Atomic, so that it runs even when it is hung up on before it began:
        // every start cleans up after itself and completes its result.
        pending.job = scope.launch(start = CoroutineStart.ATOMIC) {
            try {
                pending.result.complete(runStart(pending, previous, auth, sessionOptions))
            } catch (error: Throwable) {
                pending.result.completeExceptionally(error)
            }
        }
        return pending.result
    }

    private suspend fun runStart(
        pending: PendingStart,
        previous: PendingStart?,
        auth: SessionAuth,
        sessionOptions: SessionOptions,
    ): String {
        try {
            // A start that was hung up on releases what it holds before the next
            // one begins. Not cancellable: when this one is hung up on while it
            // waits, it still must not give up the call slot before that.
            withContext(NonCancellable) { previous?.result?.join() }
            if (pending.cancelled) throw ConversationStartCancelledException()
            if (sessionOptions.microphone && !environment.hasMicrophonePermission()) {
                throw FishAgentException(
                    FishAgentErrorCode.MIC_PERMISSION_DENIED,
                    "The microphone permission is not granted. Ask for it first, for example with " +
                        "FishAgentPermissions.requestMicrophonePermission",
                )
            }
            platformOwner = pending
            if (sessionOptions.microphone) startCallService()
            val started = AgentSession.start(
                auth,
                sessionOptions,
                SessionDependencies(
                    // Created only once a session token is in hand: a failed session request costs no room.
                    createTransport = { token ->
                        val call = environment.transportRegistry.plugin(token.transport).createTransport(
                            _audioOutput.value,
                            CaptureOptions(options.echoCancellation, options.mutedSpeechDetection),
                        )
                        if (platformOwner === pending) {
                            router = call.router
                            // Before the agent's first sound, so the call never plays at another volume.
                            call.audio?.setAgentVolume(_outputVolume.value)
                            if (options.mutedSpeechDetection) {
                                call.audio?.setMutedSpeechListener { level -> onMutedSpeech(pending, level) }
                            }
                            callAudio.value = call.audio
                            feedFrameListeners()
                        }
                        call.transport
                    },
                    tokens = environment.tokens,
                    scope = scope,
                    onEvent = { event -> onSessionEvent(pending, event) },
                    onCreated = { created ->
                        pending.session = created
                        pending.toolChanges.forEach { change -> change(created) }
                        pending.toolChanges.clear()
                    },
                ),
            )
            // endSession or close may have run while the session was being
            // set up. That late session never becomes the conversation's: it
            // is closed before it can keep the microphone or the connection.
            if (pending.cancelled) {
                try {
                    started.end()
                } catch (_: Throwable) {
                }
                throw ConversationStartCancelledException()
            }
            session = started
            sessionStart = pending
            pending.published = true
            // Mirror, do not assume: a start without the microphone joins muted.
            _micMuted.value = started.micMuted
            feedFrameListeners()
            if (started.status == ConversationStatus.ENDED) {
                // It ended while connecting.
                releasePlatform(pending)
                showEnded(started.endReason)
            } else {
                _mode.value = started.mode
                _status.value = started.status
            }
            return started.sessionId
        } catch (error: Throwable) {
            releasePlatform(pending)
            if (!pending.cancelled) {
                // The agent may have begun to think before the start failed.
                resetMode()
                _status.value = ConversationStatus.IDLE
            }
            throw error
        } finally {
            if (starting === pending) starting = null
        }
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

    private fun onSessionEvent(pending: PendingStart, event: ConversationEvent) {
        // A start that was hung up on shows nothing of what it still does.
        if (pending.cancelled) return
        when (event) {
            is ConversationEvent.StatusChange -> when {
                event.status != ConversationStatus.ENDED -> _status.value = event.status
                // A call can also end from the other side or the network. The
                // session has its reason by now; the Disconnect event follows.
                pending.published -> {
                    releasePlatform(pending)
                    showEnded(pending.session?.endReason)
                }
                // Before the session is published, an end is a failed start;
                // runStart reports that as IDLE.
                else -> Unit
            }
            is ConversationEvent.Disconnect -> if (pending.published) _endReason.value = event.reason
            is ConversationEvent.ModeChange -> _mode.value = event.mode
            is ConversationEvent.UserTranscript ->
                upsertMessage("user-${event.segmentId}", MessageRole.USER, event.text, event.isFinal)
            is ConversationEvent.AgentResponseDelta ->
                upsertMessage("agent-${event.segmentId}", MessageRole.AGENT, event.text, false)
            is ConversationEvent.AgentResponse ->
                upsertMessage("agent-${event.segmentId}", MessageRole.AGENT, event.text, true)
            else -> Unit
        }
        _events.tryEmit(event)
    }

    private fun onMutedSpeech(pending: PendingStart, level: Float) {
        // Only for the call that is live, and only while it is muted: a report
        // that was on its way when the user unmuted or hung up says nothing.
        if (pending.cancelled || sessionStart !== pending || liveSession == null || !_micMuted.value) return
        _events.tryEmit(ConversationEvent.MutedSpeech(level))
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

    /** Releases the audio route, the call's audio and the call service, if [owner]'s call still holds them. */
    private fun releasePlatform(owner: PendingStart) {
        if (platformOwner === owner) {
            platformOwner = null
            router = null
            callAudio.value?.setMutedSpeechListener(null)
            callAudio.value = null
            feedFrameListeners()
            if (serviceRunning) {
                serviceRunning = false
                environment.stopCallService()
            }
        }
        // The slot stays claimed while a newer start of this conversation is on its way.
        val newer = starting?.takeIf { it !== owner }
        if (newer == null && liveSession == null) CallSlot.release(this)
    }

    /**
     * Hangs up. Safe to call at any time, also while a call is still starting:
     * that start is stopped where it is, fails with
     * [ConversationStartCancelledException], and its session, if one was
     * created, is closed. Does nothing when there is no call.
     */
    public suspend fun endSession(): Unit = withContext(dispatcher) {
        val pending = starting
        val current = liveSession
        // The call being hung up. Read now: by the time the hangup is through,
        // a new call may have started, and its service is not this one's to stop.
        val owner = sessionStart
        if (pending != null) {
            pending.cancelled = true
            showEnded(null)
            // Stops the session request or the connect where it is, before the
            // microphone is captured. The start releases what it already holds.
            pending.job?.cancel()
        }
        try {
            current?.end()
        } finally {
            // The cancelled start releases what it holds as it finishes; its failure is its caller's to see.
            pending?.result?.join()
            owner?.let(::releasePlatform)
        }
    }

    /** After a start without the microphone, the first unmute captures it. Does nothing when there is no call. */
    public suspend fun setMicMuted(muted: Boolean): Unit = withContext(dispatcher) {
        val current = liveSession ?: return@withContext
        if (!muted) {
            if (!environment.hasMicrophonePermission()) {
                throw FishAgentException(
                    FishAgentErrorCode.MIC_PERMISSION_DENIED,
                    "The microphone permission is not granted. Ask for it first, for example with " +
                        "FishAgentPermissions.requestMicrophonePermission",
                )
            }
            // A call started without the microphone runs no service; it needs one from here on.
            if (platformOwner === sessionStart) startCallService()
        }
        current.setMicMuted(muted)
        _micMuted.value = muted
        feedFrameListeners()
    }

    /** Sends a typed message. The agent answers in text only unless [audio] is true. Does nothing when there is no call. */
    public fun sendUserMessage(text: String, audio: Boolean = false) {
        scope.launch { liveSession?.sendUserMessage(text, audio) }
    }

    /** Tells the agent the user is active (typing, for one), so silence is not taken for idleness. */
    public fun sendUserActivity() {
        scope.launch { liveSession?.sendUserActivity() }
    }

    /** Stops the agent's current reply. */
    public fun interrupt() {
        scope.launch { liveSession?.interrupt() }
    }

    /** Changes where the agent's voice plays, now and for later calls. */
    public fun setAudioOutput(route: AudioOutputRoute) {
        scope.launch {
            _audioOutput.value = route
            router?.route(route)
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
        scope.launch { callAudio.value?.setAgentVolume(_outputVolume.value) }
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
        microphoneFrames.follow(audio.takeUnless { _micMuted.value })
    }

    /** Applies a change of tools to the call that is live or still starting. Later calls read the conversation's own state. */
    private fun changeTools(change: (AgentSession) -> Unit) {
        val live = liveSession
        if (live != null) return change(live)
        val pending = starting ?: return
        val created = pending.session
        if (created != null) change(created) else pending.toolChanges.add(change)
    }

    /** Registers a client tool for the current call, also one that is still starting, and every later one. */
    public fun registerClientTool(name: String, handler: ClientToolHandler) {
        scope.launch {
            tools[name] = handler
            changeTools { it.registerClientTool(name, handler) }
        }
    }

    /**
     * Removes a client tool, for the current call and every later one. A call
     * to it that is already running finishes and sends its result. Later
     * calls go to the fallback tool when there is one (see
     * [registerFallbackClientTool]) and fail as an unregistered tool
     * otherwise. Does nothing when no tool has that name.
     */
    public fun unregisterClientTool(name: String) {
        scope.launch {
            tools.remove(name)
            changeTools { it.unregisterClientTool(name) }
        }
    }

    /**
     * Sets the tool that answers every call to a tool with no handler of its
     * own, for the current call and every later one. It takes the place of
     * [SessionOptions.fallbackClientTool] from the conversation's defaults.
     * `null` removes it.
     */
    public fun registerFallbackClientTool(handler: ClientToolHandler?) {
        scope.launch {
            fallbackTool = handler
            changeTools { it.setFallbackClientTool(handler) }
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
