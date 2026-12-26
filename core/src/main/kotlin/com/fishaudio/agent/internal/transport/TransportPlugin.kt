package com.fishaudio.agent.internal.transport

import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode

// How the SDK gets a transport without knowing which one it is. A session
// token names its transport, the registry maps that name to a plugin, and the
// plugin builds what one call needs. Everything that knows the technology
// behind a transport lives in the plugin's own package. Not part of the
// public API.

/** Where call audio plays. Separate from [Transport] because the session has no part in it. */
internal fun interface AudioRouter {
    fun route(route: AudioOutputRoute)
}

/**
 * How a call captures the microphone, as far as an app has a say. It is fixed
 * when the call starts. A plugin applies what its technology can and ignores
 * the rest: one that captures no audio ignores all of it.
 */
internal class CaptureOptions(
    val echoCancellation: EchoCancellationMode = EchoCancellationMode.AUTO,
    /**
     * Mute is silence put in the microphone's audio, and speech into a muted
     * microphone is reported through [CallAudio.setMutedSpeechListener].
     */
    val mutedSpeechDetection: Boolean = false,
)

/**
 * What one call gets from a plugin: its transport, the handle that routes its
 * audio when the plugin does that, and, when the plugin's technology gives
 * access to samples, its audio.
 */
internal class CallTransport(
    val transport: Transport,
    /** `null` when the plugin was asked for no route: the SDK's audio session routes the call. */
    val router: AudioRouter?,
    /** `null` when the plugin has no access to PCM. Everything built on it then stays quiet, without an error. */
    val audio: CallAudio? = null,
)

/** One kind of realtime connection, as the rest of the SDK holds it. */
internal interface TransportPlugin {
    /** The value of `transport` in the session tokens this plugin serves. */
    val name: String

    /**
     * A fresh transport for one call, with its microphone set up as [capture] says.
     *
     * With a [route], the plugin's technology sets up the phone's audio for the
     * call and has it routed there already. With `null`, the SDK's audio session
     * does all of that, and the plugin leaves the phone's audio mode, audio focus
     * and route alone.
     */
    fun createTransport(route: AudioOutputRoute?, capture: CaptureOptions): CallTransport
}
