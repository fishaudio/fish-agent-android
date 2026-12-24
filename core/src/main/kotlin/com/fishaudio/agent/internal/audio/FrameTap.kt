package com.fishaudio.agent.internal.audio

import android.util.Log
import com.fishaudio.agent.audio.AudioFrame
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.internal.transport.CallAudio
import com.fishaudio.agent.internal.transport.PcmListener
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One side of the calls' audio, handed to an app's listener as frames.
 *
 * It listens to a call's audio only while there is a listener, so that with
 * none no frame is touched. The listener outlives calls: [follow] moves this
 * from one call's audio to the next.
 *
 * Frames are delivered under a lock that [setListener] takes too. So once
 * [setListener] has returned, the listener it replaced is not called again,
 * whichever thread it was called from and whatever the call's audio still
 * delivers.
 *
 * @param add how this starts listening to a call's audio, and [remove] how it stops.
 * @param onFailure told when a listener throws, once per listener.
 */
internal class FrameTap(
    private val add: (CallAudio, PcmListener) -> Unit,
    private val remove: (CallAudio, PcmListener) -> Unit,
    private val onFailure: (Throwable) -> Unit = { Log.w(TAG, "An audio frame listener threw", it) },
) : PcmListener {
    private val lock = Any()

    // Both under the lock.
    private var listener: AudioFrameListener? = null
    private var failureReported = false

    /** The call audio this listens to right now. Main dispatcher only. */
    private var tapped: CallAudio? = null

    /**
     * Sets the listener, or removes it with `null`. From any thread. It waits
     * for a delivery in progress on another thread; called from inside the
     * listener itself, it does not wait.
     */
    fun setListener(listener: AudioFrameListener?) {
        synchronized(lock) {
            this.listener = listener
            failureReported = false
        }
    }

    /**
     * Listens to [audio] if there is a listener, and to nothing otherwise or
     * with `null`. Call it when the call's audio changes and after
     * [setListener]. Main dispatcher only.
     */
    fun follow(audio: CallAudio?) {
        val wanted = audio.takeIf { synchronized(lock) { listener != null } }
        if (wanted === tapped) return
        tapped?.let { remove(it, this) }
        tapped = wanted
        wanted?.let { add(it, this) }
    }

    override fun onPcm(pcm: ByteBuffer, sampleRate: Int, channels: Int) {
        synchronized(lock) {
            val listener = listener ?: return
            if (channels <= 0) return
            try {
                // A view of its own: the listener cannot write to the call's
                // audio, and what it reads moves no position but its own.
                val buffer = pcm.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
                listener.onAudioFrame(AudioFrame(buffer, sampleRate, channels, buffer.remaining() / 2 / channels))
            } catch (failure: Throwable) {
                // On an audio thread nothing may escape, an Error no more than
                // an exception (a TODO(), a native library that fails to
                // load): it would take the app down. Rethrowing even an
                // OutOfMemoryError here would only do the same.
                if (!failureReported) {
                    failureReported = true
                    onFailure(failure)
                }
            }
        }
    }

    private companion object {
        const val TAG = "FishAgent"
    }
}
