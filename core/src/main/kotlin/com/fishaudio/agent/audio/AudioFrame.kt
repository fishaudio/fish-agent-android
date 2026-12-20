package com.fishaudio.agent.audio

import java.nio.ByteBuffer

/**
 * A short piece of a call's audio, 10 ms as a rule, as an [AudioFrameListener]
 * receives it.
 *
 * A frame is valid only during the callback it is passed to: the memory behind
 * [buffer] is used again for the audio that follows. Copy what you want to
 * keep. Read [sampleRate] and [channelCount] from each frame: they are not the
 * same for the agent and for the microphone, and they can change between calls.
 */
public class AudioFrame internal constructor(
    /**
     * The samples: 16-bit signed PCM, little-endian, from the buffer's position
     * to its limit, with the channels interleaved. The buffer is read-only and
     * its byte order is set, so `asShortBuffer()` gives the samples.
     */
    public val buffer: ByteBuffer,
    /** Samples per second, for each channel. */
    public val sampleRate: Int,
    public val channelCount: Int,
    /** Samples per channel. [buffer] holds `sampleCount * channelCount` samples of 2 bytes. */
    public val sampleCount: Int,
) {
    override fun toString(): String =
        "AudioFrame(sampleRate=$sampleRate, channelCount=$channelCount, sampleCount=$sampleCount)"
}

/**
 * Receives one side of a call's audio, frame by frame. Set one with
 * `Conversation.setAgentAudioFrameListener` or
 * `Conversation.setMicrophoneAudioFrameListener`.
 */
public fun interface AudioFrameListener {
    /**
     * Called on an audio thread, about 100 times a second, and never on the
     * main thread. The call's audio waits for it to return, so it must be
     * quick and must not block: copy the samples and do the work elsewhere. A
     * slow listener is heard as glitches.
     *
     * [frame] and its buffer are valid only until this returns.
     */
    public fun onAudioFrame(frame: AudioFrame)
}
