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
}
