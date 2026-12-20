package com.fishaudio.agent.internal.transport.livekit

import com.fishaudio.agent.audio.EchoCancellationMode
import com.fishaudio.agent.internal.transport.CaptureOptions

/**
 * What a call changes in how LiveKit's room captures audio, as plain values:
 * this is decided here, where tests can read it, and applied by the room
 * adapter and the transport. `null` leaves LiveKit's own choice.
 */
internal class AudioDeviceSetup(
    /**
     * Whether Android's echo canceller is put on the microphone. LiveKit's own
     * choice is to use it on Android 10 and later, where the phone has one.
     * WebRTC runs its software echo canceller whenever the phone's is not used.
     */
    val deviceEchoCanceller: Boolean?,
    /**
     * Whether the SDK's capture processor is put on the microphone's audio.
     * With it, mute is silence in a microphone that stays published; without
     * it, mute is LiveKit's own and nothing of the SDK touches the audio.
     */
    val captureProcessor: Boolean = false,
) {
    /** Nothing is changed: audio is captured exactly as LiveKit does by itself. */
    val isLiveKitDefault: Boolean get() = deviceEchoCanceller == null && !captureProcessor

    companion object {
        fun of(capture: CaptureOptions): AudioDeviceSetup = AudioDeviceSetup(
            // A mode this version does not know is handled like AUTO. The
            // noise suppressor is LiveKit's choice in every mode.
            deviceEchoCanceller = if (capture.echoCancellation == EchoCancellationMode.SOFTWARE) false else null,
            captureProcessor = capture.mutedSpeechDetection,
        )
    }
}
