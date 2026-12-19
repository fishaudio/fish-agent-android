package com.fishaudio.agent.internal.audio

import com.fishaudio.agent.internal.TEST_SAMPLE_RATE
import com.fishaudio.agent.internal.pcm
import com.fishaudio.agent.internal.sine
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class LevelMeterTest {
    private val levels = ArrayList<Float>()
    private val meter = LevelMeter { levels.add(it) }

    /** Feeds [millis] ms in 10 ms buffers, as WebRTC delivers them. */
    private fun feed(millis: Int, buffer: () -> ByteBuffer) = repeat(millis / 10) {
        meter.onPcm(buffer(), TEST_SAMPLE_RATE, 1)
    }

    @Test
    fun `silence reads 0`() {
        feed(30) { sine(0.0) }
        assertEquals(listOf(0f), levels)
    }

    @Test
    fun `a full-scale sine wave reads about 0_71`() {
        feed(30) { sine(1.0) }
        assertEquals(1, levels.size)
        assertEquals(0.7071f, levels.single(), 0.001f)
    }

    @Test
    fun `the level follows the amplitude`() {
        feed(30) { sine(0.5) }
        feed(30) { sine(0.1) }
        assertEquals(0.3536f, levels[0], 0.001f)
        assertEquals(0.0707f, levels[1], 0.001f)
    }

    @Test
    fun `the loudest signal there is reads 1 and no more`() {
        feed(30) { pcm(ShortArray(480) { Short.MIN_VALUE }) }
        assertEquals(listOf(1f), levels)
    }

    @Test
    fun `one level covers 30 ms of audio`() {
        feed(20) { sine(1.0) }
        assertEquals("two buffers do not fill a window", emptyList<Float>(), levels)
        feed(10) { sine(1.0) }
        assertEquals(1, levels.size)
        feed(1000) { sine(1.0) }
        assertEquals("33 a second from 10 ms buffers", 34, levels.size)
    }

    @Test
    fun `a window is a stretch of time, whatever the format`() {
        // 10 ms of stereo at 16 kHz is 320 samples; three buffers make one window.
        val buffer = { pcm(ShortArray(320) { index -> if (index % 2 == 0) 16384 else -16384 }) }
        repeat(2) { meter.onPcm(buffer(), 16_000, 2) }
        assertEquals(emptyList<Float>(), levels)
        meter.onPcm(buffer(), 16_000, 2)
        assertEquals(listOf(0.5f), levels)
    }

    @Test
    fun `a window starts from nothing`() {
        feed(30) { sine(1.0) }
        feed(30) { sine(0.0) }
        assertEquals("the loud window leaves nothing behind", 0f, levels[1])
    }

    @Test
    fun `only the bytes between position and limit are read, and the buffer is left as it was`() {
        // Loud samples outside the slice, one quiet stretch inside it.
        val samples = ShortArray(1440 + 4) { index -> if (index < 2 || index >= 1442) Short.MAX_VALUE else 0 }
        val buffer = pcm(samples)
        buffer.position(4)
        buffer.limit(4 + 1440 * 2)
        meter.onPcm(buffer, TEST_SAMPLE_RATE, 1)
        assertEquals(listOf(0f), levels)
        assertEquals(4, buffer.position())
        assertEquals(4 + 1440 * 2, buffer.limit())
    }

    @Test
    fun `a trailing odd byte is not a sample`() {
        val bytes = ByteBuffer.allocate(1440 * 2 + 1)
        bytes.put(1440 * 2, 0x7F)
        meter.onPcm(bytes, TEST_SAMPLE_RATE, 1)
        assertEquals(listOf(0f), levels)
    }

    @Test
    fun `an empty buffer gives no level`() {
        meter.onPcm(ByteBuffer.allocate(0), TEST_SAMPLE_RATE, 1)
        meter.onPcm(ByteBuffer.allocate(0), 0, 0)
        assertEquals(emptyList<Float>(), levels)
    }
}
