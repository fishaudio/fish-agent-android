package com.fishaudio.agent.internal.audio

import com.fishaudio.agent.internal.TEST_SAMPLE_RATE
import com.fishaudio.agent.internal.sine
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureProcessorTest {
    private val reports = ArrayList<Float>()
    private val processor = CaptureProcessor { reports.add(it) }

    /** Speech: well above the threshold. */
    private val loud = 0.5

    /** Room noise: well below it. */
    private val quiet = 0.005

    /** Captures [buffers] buffers of 10 ms at [amplitude] and returns the last one as the call gets it. */
    private fun capture(amplitude: Double, buffers: Int = 1): ByteBuffer {
        lateinit var last: ByteBuffer
        repeat(buffers) {
            last = sine(amplitude)
            processor.process(last, last.capacity(), TEST_SAMPLE_RATE, 1)
        }
        return last
    }

    private fun ByteBuffer.bytes(): List<Byte> = (0 until capacity()).map(::get)
    private fun ByteBuffer.isSilence(): Boolean = bytes().all { it == 0.toByte() }

    @Test
    fun `while not muted the audio passes untouched and nothing is reported`() {
        val expected = sine(loud).bytes()
        val got = capture(loud, buffers = 50)
        assertEquals(expected, got.bytes())
        assertEquals(emptyList<Float>(), reports)
    }

    @Test
    fun `while muted the call gets silence`() {
        processor.muted = true
        assertTrue(capture(loud).isSilence())
        assertTrue(capture(quiet).isSilence())
    }

    @Test
    fun `speech into a muted microphone is reported with its level`() {
        processor.muted = true
        capture(loud, buffers = CaptureProcessor.LOUD_BUFFERS - 1)
        assertEquals("three buffers are not yet speech", emptyList<Float>(), reports)
        capture(loud)
        assertEquals(1, reports.size)
        // The RMS of a sine wave is its peak over the square root of 2.
        assertEquals(0.3536f, reports.single(), 0.001f)
    }

    @Test
    fun `sound below the threshold is not speech`() {
        processor.muted = true
        capture(quiet, buffers = 500)
        assertEquals(emptyList<Float>(), reports)
    }

    @Test
    fun `the threshold is -35 dB`() {
        assertEquals(0.01778f, CaptureProcessor.THRESHOLD, 0.00001f)
        processor.muted = true
        // A sine wave's RMS is 0.7071 of its peak: these two are just under and just over.
        capture(0.024, buffers = 100)
        assertEquals("-35.4 dB", emptyList<Float>(), reports)
        capture(0.026, buffers = 4)
        assertEquals("-34.7 dB", 1, reports.size)
    }

    @Test
    fun `a click is not speech`() {
        processor.muted = true
        repeat(100) {
            capture(loud, buffers = CaptureProcessor.LOUD_BUFFERS - 1)
            capture(quiet)
        }
        assertEquals("the loud buffers must come in a row", emptyList<Float>(), reports)
    }

    @Test
    fun `speech that goes on is reported at most once every 3 seconds`() {
        processor.muted = true
        capture(loud, buffers = 299)
        assertEquals("2.99 s of speech", 1, reports.size)
        capture(loud, buffers = 5)
        assertEquals("3.04 s", 2, reports.size)
        capture(loud, buffers = 600)
        assertEquals("9.04 s", 4, reports.size)
    }

    @Test
    fun `the 3 seconds also pass while the microphone is on`() {
        processor.muted = true
        capture(loud, buffers = 4)
        assertEquals(1, reports.size)

        processor.muted = false
        capture(loud, buffers = 300)
        processor.muted = true
        capture(loud, buffers = 4)
        assertEquals("muted again after 3 s of talking: reported at once", 2, reports.size)
    }

    @Test
    fun `muting again within 3 seconds does not report twice`() {
        processor.muted = true
        capture(loud, buffers = 4)
        processor.muted = false
        capture(loud, buffers = 100)
        processor.muted = true
        capture(loud, buffers = 100)
        assertEquals("2.04 s since the report", 1, reports.size)
    }

    @Test
    fun `unmuting restores the audio with the next buffer`() {
        processor.muted = true
        assertTrue(capture(loud).isSilence())
        processor.muted = false
        assertEquals(sine(loud).bytes(), capture(loud).bytes())
    }

    @Test
    fun `speech that began before the unmute is not counted after the next mute`() {
        processor.muted = true
        capture(loud, buffers = 3)
        processor.muted = false
        capture(loud)
        processor.muted = true
        capture(loud, buffers = 3)
        assertEquals(emptyList<Float>(), reports)
        capture(loud)
        assertEquals(1, reports.size)
    }

    @Test
    fun `only the bytes that were captured are looked at and silenced`() {
        processor.muted = true
        val buffer = sine(loud)
        val untouched = buffer.get(buffer.capacity() - 1)
        val half = buffer.capacity() / 2
        processor.process(buffer, half, TEST_SAMPLE_RATE, 1)
        assertTrue((0 until half).all { buffer.get(it) == 0.toByte() })
        assertEquals("the rest is not this buffer's audio", untouched, buffer.get(buffer.capacity() - 1))
        assertEquals("and its position is left alone", 0, buffer.position())
    }

    @Test
    fun `audio in another format is silenced all the same, and not measured`() {
        processor.muted = true
        repeat(10) {
            val buffer = sine(loud)
            processor.process(buffer, buffer.capacity(), TEST_SAMPLE_RATE, 1, sixteenBit = false)
            assertTrue(buffer.isSilence())
        }
        assertEquals(emptyList<Float>(), reports)
    }

    @Test
    fun `an empty buffer does nothing`() {
        processor.muted = true
        processor.process(ByteBuffer.allocate(0), 0, TEST_SAMPLE_RATE, 1)
        processor.process(ByteBuffer.allocate(0), 0, 0, 0)
        assertEquals(emptyList<Float>(), reports)
    }
}
