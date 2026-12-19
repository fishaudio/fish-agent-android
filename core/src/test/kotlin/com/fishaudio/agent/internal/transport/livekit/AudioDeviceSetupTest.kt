package com.fishaudio.agent.internal.transport.livekit

import com.fishaudio.agent.audio.EchoCancellationMode
import com.fishaudio.agent.internal.transport.CaptureOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a call's capture options change in the audio device of its LiveKit room. */
class AudioDeviceSetupTest {
    @Test
    fun `without options the audio device is LiveKit's own`() {
        val setup = AudioDeviceSetup.of(CaptureOptions())
        assertTrue("nothing is changed, as before there were options", setup.isLiveKitDefault)
        assertNull(setup.deviceEchoCanceller)
    }

    @Test
    fun `AUTO changes nothing`() {
        val setup = AudioDeviceSetup.of(CaptureOptions(EchoCancellationMode.AUTO))
        assertTrue(setup.isLiveKitDefault)
        assertNull(setup.deviceEchoCanceller)
    }

    @Test
    fun `SOFTWARE takes the phone's echo canceller off the microphone`() {
        val setup = AudioDeviceSetup.of(CaptureOptions(EchoCancellationMode.SOFTWARE))
        assertFalse(setup.isLiveKitDefault)
        assertEquals(false, setup.deviceEchoCanceller)
    }
}
