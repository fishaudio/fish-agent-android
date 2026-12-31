package com.fishaudio.agent.internal.transport.livekit

import android.content.Context
import com.fishaudio.agent.internal.transport.CallTransport
import com.fishaudio.agent.internal.transport.CaptureOptions
import com.fishaudio.agent.internal.transport.TransportPlugin
import kotlinx.coroutines.CoroutineScope

/** Serves session tokens whose `transport` is `livekit`: a LiveKit room per call. */
internal class LiveKitTransportPlugin(
    context: Context,
    /** The main dispatcher's scope. The room delivers what it sees on it, and the transport runs on it. */
    private val scope: CoroutineScope,
    /** Current time in epoch ms. */
    private val now: () -> Long,
) : TransportPlugin {
    private val context = context.applicationContext

    override val name: String get() = NAME

    override fun createTransport(capture: CaptureOptions): CallTransport {
        val setup = AudioDeviceSetup.of(capture)
        val room = LiveKitRoomAdapter(context, scope, setup)
        val transport = LiveKitTransport(room, scope, now, muteBySilence = setup.captureProcessor)
        return CallTransport(transport, audio = room)
    }

    companion object {
        const val NAME = "livekit"
    }
}
