package com.fishaudio.agent.internal.audio

import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Mute, applied to the microphone's audio itself, and an ear for whoever
 * speaks into a muted microphone.
 *
 * While [muted], each captured buffer is measured and then filled with
 * silence. The call goes on sending audio, all of it silent, so nothing the
 * user says leaves the phone, and the SDK still hears that they spoke. While
 * not muted, a buffer passes untouched.
 *
 * [process] runs on the audio record thread and allocates nothing. [muted] is
 * set from the main thread and takes effect with the next buffer.
 *
 * @param onMutedSpeech called on the audio record thread with the level of
 * the speech, on the scale of [LevelMeter].
 */
internal class CaptureProcessor(private val onMutedSpeech: (level: Float) -> Unit) {
    @Volatile
    var muted: Boolean = false

    /** Buffers in a row, up to now, that were louder than the threshold. */
    private var loudBuffers = 0
    private var loudSumOfSquares = 0.0
    private var loudSamples = 0L

    /** Audio that has passed since the last report, in ms. Starts past the interval: the first speech is reported. */
    private var sinceReportMs = MIN_INTERVAL_MS.toDouble()

    /**
     * One captured buffer, on its way to the call. Changed in place while muted.
     *
     * @param pcm the buffer. Its first [length] bytes are the audio; its position and limit are not looked at.
     * @param sixteenBit whether the audio is 16-bit little-endian PCM. Any
     * other format is still silenced while muted, but cannot be measured.
     */
    fun process(pcm: ByteBuffer, length: Int, sampleRate: Int, channels: Int, sixteenBit: Boolean = true) {
        val samples = length / 2
        if (sampleRate > 0 && channels > 0) {
            sinceReportMs = (sinceReportMs + samples * 1000.0 / (sampleRate.toLong() * channels))
                .coerceAtMost(MIN_INTERVAL_MS.toDouble())
        }
        if (!muted) {
            forgetSpeech()
            return
        }
        var sumOfSquares = 0.0
        if (sixteenBit) {
            var index = 0
            while (index + 1 < length) {
                val sample = (pcm.get(index).toInt() and 0xFF) or (pcm.get(index + 1).toInt() shl 8)
                sumOfSquares += sample.toDouble() * sample
                index += 2
            }
        }
        for (index in 0 until length) pcm.put(index, 0)

        if (samples == 0 || !sixteenBit) return
        if (sqrt(sumOfSquares / samples) / FULL_SCALE <= THRESHOLD) {
            forgetSpeech()
            return
        }
        loudBuffers += 1
        loudSumOfSquares += sumOfSquares
        loudSamples += samples
        if (loudBuffers < LOUD_BUFFERS || sinceReportMs < MIN_INTERVAL_MS) return
        val level = (sqrt(loudSumOfSquares / loudSamples) / FULL_SCALE).toFloat().coerceAtMost(1f)
        forgetSpeech()
        sinceReportMs = 0.0
        onMutedSpeech(level)
    }

    private fun forgetSpeech() {
        loudBuffers = 0
        loudSumOfSquares = 0.0
        loudSamples = 0
    }

    internal companion object {
        /** How loud a buffer must be to count as speech: -35 dB of full scale, as an RMS level. */
        val THRESHOLD: Float = 10.0.pow(-35 / 20.0).toFloat()

        /** How many buffers in a row must be that loud. 40 ms with WebRTC's 10 ms buffers: longer than a click. */
        const val LOUD_BUFFERS = 4

        /** The least audio between two reports. */
        const val MIN_INTERVAL_MS = 3_000

        private const val FULL_SCALE = 32768.0
    }
}
