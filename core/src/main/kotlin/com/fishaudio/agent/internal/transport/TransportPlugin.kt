package com.fishaudio.agent.internal.transport

import com.fishaudio.agent.audio.AudioOutputRoute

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
 * What one call gets from a plugin: its transport, the handle that routes its
 * audio and, when the plugin's technology gives access to samples, its audio.
 */
internal class CallTransport(
    val transport: Transport,
    val router: AudioRouter,
    /** `null` when the plugin has no access to PCM. Everything built on it then stays quiet, without an error. */
    val audio: CallAudio? = null,
)

/** One kind of realtime connection, as the rest of the SDK holds it. */
internal interface TransportPlugin {
    /** The value of `transport` in the session tokens this plugin serves. */
    val name: String

    /** A fresh transport for one call, with its audio already routed to [route]. */
    fun createTransport(route: AudioOutputRoute): CallTransport
}
