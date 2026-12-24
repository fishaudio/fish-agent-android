package com.fishaudio.agent.internal.audio

import com.fishaudio.agent.audio.AudioFrame
import com.fishaudio.agent.audio.AudioFrameListener
import com.fishaudio.agent.internal.FakeCallAudio
import com.fishaudio.agent.internal.TEST_SAMPLE_RATE
import com.fishaudio.agent.internal.pcm
import com.fishaudio.agent.internal.transport.CallAudio
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ReadOnlyBufferException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTapTest {
    private val failures = ArrayList<Throwable>()
    private val tap = FrameTap(
        CallAudio::addAgentAudioListener,
        CallAudio::removeAgentAudioListener,
        onFailure = { failures.add(it) },
    )
    private val audio = FakeCallAudio()

    /** What a listener kept of a frame: the samples are copied, as an app must. */
    private class Heard(frame: AudioFrame) {
        val samples: List<Short> = frame.buffer.asShortBuffer().let { shorts -> List(shorts.remaining()) { shorts.get(it) } }
        val sampleRate = frame.sampleRate
        val channelCount = frame.channelCount
        val sampleCount = frame.sampleCount
    }

    private val heard = ArrayList<Heard>()
    private val recorder = AudioFrameListener { heard.add(Heard(it)) }

    private val samples = shortArrayOf(1, -2, 300, -32768, 32767, 0)

    @Test
    fun `without a listener a call's audio is not listened to`() {
        tap.follow(audio)
        assertEquals(0, audio.agentTaps)
        tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1)
        assertEquals(0, heard.size)
    }

    @Test
    fun `it listens while there is a listener, and only then`() {
        tap.setListener(recorder)
        tap.follow(audio)
        assertEquals(listOf(tap), audio.agentListeners)

        tap.setListener(null)
        tap.follow(audio)
        assertEquals(0, audio.agentListeners.size)

        tap.setListener(recorder)
        tap.follow(audio)
        tap.follow(audio)
        assertEquals("following the same audio again adds nothing", 1, audio.agentListeners.size)
        assertEquals(2, audio.agentTaps)
    }

    @Test
    fun `it moves from one call's audio to the next, and to none`() {
        val next = FakeCallAudio()
        tap.setListener(recorder)
        tap.follow(audio)
        tap.follow(next)
        assertEquals(0, audio.agentListeners.size)
        assertEquals(1, next.agentListeners.size)

        tap.follow(null)
        assertEquals(0, next.agentListeners.size)
    }

    @Test
    fun `a frame is the audio with its format`() {
        tap.setListener(recorder)
        tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1)
        val mono = heard.single()
        assertEquals(samples.toList(), mono.samples)
        assertEquals(TEST_SAMPLE_RATE, mono.sampleRate)
        assertEquals(1, mono.channelCount)
        assertEquals(6, mono.sampleCount)

        tap.onPcm(pcm(samples), 44_100, 2)
        val stereo = heard.last()
        assertEquals(44_100, stereo.sampleRate)
        assertEquals(2, stereo.channelCount)
        assertEquals("samples per channel", 3, stereo.sampleCount)
        assertEquals("all of them are in the buffer", 6, stereo.samples.size)
    }

    @Test
    fun `the buffer is little-endian whatever order the call's buffer has, and read-only`() {
        val orders = ArrayList<ByteOrder>()
        val readOnly = ArrayList<Boolean>()
        tap.setListener { frame ->
            orders.add(frame.buffer.order())
            readOnly.add(frame.buffer.isReadOnly)
        }
        tap.onPcm(pcm(samples).order(ByteOrder.BIG_ENDIAN), TEST_SAMPLE_RATE, 1)
        tap.onPcm(pcm(samples).order(ByteOrder.LITTLE_ENDIAN), TEST_SAMPLE_RATE, 1)
        assertEquals(listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.LITTLE_ENDIAN), orders)
        assertEquals(listOf(true, true), readOnly)
    }

    @Test
    fun `a frame holds the buffer from its position to its limit`() {
        val buffer = pcm(samples)
        buffer.position(2).limit(8)
        tap.setListener(recorder)
        tap.onPcm(buffer, TEST_SAMPLE_RATE, 1)
        assertEquals(listOf<Short>(-2, 300, -32768), heard.single().samples)
        assertEquals(3, heard.single().sampleCount)
    }

    @Test
    fun `what a listener reads or tries to write leaves the call's audio as it was`() {
        val buffer = pcm(samples)
        val before = buffer.duplicate()
        tap.setListener { frame ->
            // Reads all of it, moving the frame's position, then tries to write.
            while (frame.buffer.hasRemaining()) frame.buffer.get()
            frame.buffer.put(0, 1)
        }
        tap.onPcm(buffer, TEST_SAMPLE_RATE, 1)
        assertEquals("whoever gets the audio next finds it where it was", 0, buffer.position())
        assertEquals(before, buffer)
        assertTrue(failures.single() is ReadOnlyBufferException)
    }

    @Test
    fun `a listener that throws is called again and reported once`() {
        var calls = 0
        tap.setListener {
            calls += 1
            throw IllegalStateException("listener $calls")
        }
        repeat(5) { tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1) }
        assertEquals("nothing escaped to the audio thread, and the audio keeps coming", 5, calls)
        assertEquals(listOf("listener 1"), failures.map { it.message })
    }

    @Test
    fun `a listener that fails with an Error is handled like one that throws an exception`() {
        var calls = 0
        tap.setListener {
            calls += 1
            // What a listener can fail with besides an exception: TODO(), assert, a missing native library.
            when (calls) {
                1 -> TODO("not written yet")
                2 -> throw AssertionError("checked")
                else -> throw UnsatisfiedLinkError("no encoder")
            }
        }
        repeat(3) { tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1) }
        assertEquals("nothing escaped to the audio thread, and the audio keeps coming", 3, calls)
        assertTrue(failures.single() is NotImplementedError)
    }

    @Test
    fun `a new listener's failure is reported anew`() {
        tap.setListener { throw IllegalStateException("first") }
        repeat(2) { tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1) }
        tap.setListener { throw IllegalStateException("second") }
        repeat(2) { tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1) }
        assertEquals(listOf("first", "second"), failures.map { it.message })
    }

    @Test
    fun `a removed listener is not called even when the call's audio still delivers`() {
        tap.setListener(recorder)
        tap.follow(audio)
        tap.setListener(null)
        // Not yet told to stop listening: that happens on the main dispatcher, later.
        assertSame(tap, audio.agentListeners.single())
        audio.agentSpeaks(amplitude = 0.5)
        assertEquals(0, heard.size)
    }

    @Test
    fun `a replaced listener gets nothing more`() {
        val later = ArrayList<Heard>()
        tap.setListener(recorder)
        tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1)
        tap.setListener { later.add(Heard(it)) }
        tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1)
        assertEquals(1, heard.size)
        assertEquals(1, later.size)
    }

    @Test
    fun `a listener can remove itself from inside its callback`() {
        var calls = 0
        tap.setListener {
            calls += 1
            tap.setListener(null)
        }
        repeat(3) { tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1) }
        assertEquals(1, calls)
    }

    @Test(timeout = 10_000)
    fun `removing a listener from another thread waits for the callback in progress`() {
        val inCallback = CountDownLatch(1)
        val letCallbackEnd = CountDownLatch(1)
        val callbackEnded = AtomicBoolean(false)
        val endedWhenRemoved = AtomicBoolean(false)
        tap.setListener {
            inCallback.countDown()
            letCallbackEnd.await()
            callbackEnded.set(true)
        }
        val audioThread = thread { tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 1) }
        assertTrue(inCallback.await(5, TimeUnit.SECONDS))

        val removed = CountDownLatch(1)
        val remover = thread {
            tap.setListener(null)
            endedWhenRemoved.set(callbackEnded.get())
            removed.countDown()
        }
        assertFalse("the removal has not returned while the listener is at work", removed.await(200, TimeUnit.MILLISECONDS))

        letCallbackEnd.countDown()
        audioThread.join()
        remover.join()
        assertTrue(endedWhenRemoved.get())
    }

    @Test
    fun `audio without a channel count is not handed out`() {
        tap.setListener(recorder)
        tap.onPcm(pcm(samples), TEST_SAMPLE_RATE, 0)
        assertEquals(0, heard.size)
        assertEquals(0, failures.size)
    }

    @Test
    fun `a frame says what it is`() {
        var text = ""
        tap.setListener { text = it.toString() }
        tap.onPcm(ByteBuffer.allocate(960), TEST_SAMPLE_RATE, 1)
        assertEquals("AudioFrame(sampleRate=48000, channelCount=1, sampleCount=480)", text)
    }
}
