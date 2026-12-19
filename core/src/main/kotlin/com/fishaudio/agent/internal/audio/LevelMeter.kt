package com.fishaudio.agent.internal.audio

import com.fishaudio.agent.internal.transport.PcmListener
import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * Turns PCM into levels. A level is the RMS of the samples of one window of
 * audio, on a scale from 0 to 1: silence reads 0, a full-scale sine wave 0.71
 * and a full-scale square wave 1.
 *
 * It runs on the audio thread and allocates nothing there.
 *
 * @param onLevel called on the audio thread, once per window.
 */
internal class LevelMeter(private val onLevel: (Float) -> Unit) : PcmListener {
    private var sumOfSquares = 0.0
    private var samples = 0

    // Synchronized because the agent's track is replaced on a reconnect, and
    // the old and the new one may deliver from different threads for a moment.
    @Synchronized
    override fun onPcm(pcm: ByteBuffer, sampleRate: Int, channels: Int) {
        var index = pcm.position()
        // A trailing odd byte is not a sample.
        val end = pcm.limit() - 1
        while (index < end) {
            val sample = (pcm.get(index).toInt() and 0xFF) or (pcm.get(index + 1).toInt() shl 8)
            sumOfSquares += sample.toDouble() * sample
            samples += 1
            index += 2
        }
        if (samples == 0 || samples < windowSamples(sampleRate, channels)) return
        val rms = sqrt(sumOfSquares / samples) / FULL_SCALE
        sumOfSquares = 0.0
        samples = 0
        onLevel(rms.toFloat().coerceAtMost(1f))
    }

    private fun windowSamples(sampleRate: Int, channels: Int): Long =
        sampleRate.toLong() * channels * WINDOW_MS / 1000

    internal companion object {
        /**
         * The audio one level covers. Short enough for a meter to follow
         * speech (about 33 levels a second from WebRTC's 10 ms buffers), long
         * enough to hold more than one period of a low voice.
         */
        const val WINDOW_MS = 30

        private const val FULL_SCALE = 32768.0
    }
}
