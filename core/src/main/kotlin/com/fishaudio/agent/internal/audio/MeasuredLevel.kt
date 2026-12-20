package com.fishaudio.agent.internal.audio

import com.fishaudio.agent.internal.transport.CallAudio
import com.fishaudio.agent.internal.transport.PcmListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The agent's voice as levels. See [levels]. */
internal fun CallAudio.agentLevels(): Flow<Float> = levels(::addAgentAudioListener, ::removeAgentAudioListener)

/** The microphone's audio as levels. See [levels]. */
internal fun CallAudio.microphoneLevels(): Flow<Float> =
    levels(::addMicrophoneAudioListener, ::removeMicrophoneAudioListener)

/**
 * One stream of audio as levels. The audio is tapped while the flow is
 * collected and at no other time. A collector that falls behind gets the
 * newest level, not a backlog.
 */
private fun levels(add: (PcmListener) -> Unit, remove: (PcmListener) -> Unit): Flow<Float> = callbackFlow {
    val meter = LevelMeter { level -> trySend(level) }
    add(meter)
    awaitClose { remove(meter) }
}.conflate()

/**
 * A level as an app reads it: a state that is 0 until somebody collects it
 * and measured while they do. Nothing touches the audio in between, so an app
 * that shows no meter pays nothing for it.
 *
 * @param scope the main dispatcher's scope; [flow] is updated on it.
 * @param audio the audio to measure right now. `null` when there is nothing to measure: without a call, for
 * a call whose transport offers no audio, and whenever the stream is not to be heard.
 * @param levels the levels to read from a call's audio.
 */
internal class MeasuredLevel(
    scope: CoroutineScope,
    audio: Flow<CallAudio?>,
    levels: (CallAudio) -> Flow<Float>,
) {
    private val level = MutableStateFlow(0f)

    val flow: StateFlow<Float> = level.asStateFlow()

    init {
        scope.launch {
            val collected = level.subscriptionCount.map { it > 0 }.distinctUntilChanged()
            combine(collected, audio) { isCollected, current -> current.takeIf { isCollected } }
                .collectLatest { current ->
                    if (current == null) return@collectLatest
                    try {
                        levels(current).collectLatest { value ->
                            level.value = value
                            // Audio that stops arriving is silence, not the last level heard.
                            delay(SILENCE_AFTER_MS)
                            level.value = 0f
                        }
                    } finally {
                        // The call ended, or the last collector left.
                        level.value = 0f
                    }
                }
        }
    }

    internal companion object {
        /** Several windows long, so a busy main thread does not make a steady voice flicker. */
        const val SILENCE_AFTER_MS = 200L
    }
}
