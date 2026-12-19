package com.fishaudio.agent.internal.transport.livekit

import com.fishaudio.agent.audio.EchoCancellationMode
import com.fishaudio.agent.internal.transport.CaptureOptions

/**
 * What a call changes in the audio device that LiveKit builds for its room,
 * as plain values: this is decided here, where tests can read it, and applied
 * by the room adapter. `null` leaves LiveKit's own choice.
 */
internal class AudioDeviceSetup(
    /**
     * Whether Android's echo canceller is put on the microphone. LiveKit's own
     * choice is to use it on Android 10 and later, where the phone has one.
     * WebRTC runs its software echo canceller whenever the phone's is not used.
     */
    val deviceEchoCanceller: Boolean?,
) {
    /** Nothing is changed: the device is built exactly as LiveKit builds it. */
    val isLiveKitDefault: Boolean get() = deviceEchoCanceller == null

    companion object {
        fun of(capture: CaptureOptions): AudioDeviceSetup = AudioDeviceSetup(
            // A mode this version does not know is handled like AUTO. The
            // noise suppressor is LiveKit's choice in every mode.
            deviceEchoCanceller = if (capture.echoCancellation == EchoCancellationMode.SOFTWARE) false else null,
        )
    }
}
