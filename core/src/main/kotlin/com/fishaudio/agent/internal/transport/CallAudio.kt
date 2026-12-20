package com.fishaudio.agent.internal.transport

import java.nio.ByteBuffer

// A call's audio as samples. It is a second handle beside [Transport], not
// part of it: the session deals in messages and connection state and never
// sees PCM, and a transport whose technology gives no access to samples simply
// offers no handle. Not part of the public API.

/** Receives one side of a call's audio as it passes. */
internal fun interface PcmListener {
    /**
     * Called on an audio thread, once per buffer (10 ms of audio with WebRTC).
     * It must return quickly and must not keep [pcm].
     *
     * @param pcm 16-bit little-endian samples, interleaved when there is more
     * than one channel, from the buffer's position to its limit. Valid only
     * during this call. The buffer's own byte order says nothing; read bytes.
     * @param sampleRate samples per second, per channel.
     */
    fun onPcm(pcm: ByteBuffer, sampleRate: Int, channels: Int)
}

/** The audio of one call, for what works on samples. Its methods are called on the main dispatcher. */
internal interface CallAudio {
    /**
     * Delivers the agent's voice to [listener] from now on. It can be added
     * before the agent has joined, and it stays through reconnects, until it
     * is removed or the call ends.
     */
    fun addAgentAudioListener(listener: PcmListener)

    /** No call reaches [listener] once this returns. */
    fun removeAgentAudioListener(listener: PcmListener)

    /**
     * Delivers the microphone's audio to [listener] from now on: what the
     * phone captures, after the phone's own processing and before the
     * transport's. It can be added before the microphone is captured, and it
     * stays until it is removed or the call ends.
     *
     * A microphone that is muted for the call may still deliver here, since a
     * transport mutes what it sends and not what the phone captures. Whoever
     * must not see a muted microphone removes its listener while it is muted.
     */
    fun addMicrophoneAudioListener(listener: PcmListener)

    /** No call reaches [listener] once this returns. */
    fun removeMicrophoneAudioListener(listener: PcmListener)

    /**
     * Sets how loud the agent plays in this call: a gain from 0 (silent) to 1
     * (as it arrives) on everything the agent sends, its voice and any other
     * audio. It holds for audio that starts later and through reconnects.
     *
     * Listeners on the agent's audio get it as it arrived, before this gain.
     */
    fun setAgentVolume(volume: Float)

    /**
     * Who to tell when somebody speaks into a muted microphone, with the
     * level of the speech; `null` for nobody. The listener is called on the
     * main dispatcher. Only a call created with
     * [CaptureOptions.mutedSpeechDetection] ever calls it.
     */
    fun setMutedSpeechListener(listener: ((level: Float) -> Unit)?)
}
