package com.fishaudio.agent.internal.transport.livekit

import android.content.Context
import com.fishaudio.agent.FishAgentErrorCode
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.protocol.Protocol
import com.fishaudio.agent.internal.transport.AudioRouter
import com.fishaudio.agent.internal.transport.CallAudio
import com.fishaudio.agent.internal.transport.PcmListener
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.LiveKit
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.LocalParticipant
import io.livekit.android.room.track.DataPublishReliability
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import livekit.org.webrtc.AudioTrackSink
import livekit.org.webrtc.audio.JavaAudioDeviceModule

/**
 * The real room: `io.livekit:livekit-android` behind [RoomAdapter]. It holds
 * no logic of its own, only translation, because nothing here runs in unit
 * tests. LiveKit types must not leave this file.
 *
 * One adapter serves one call and is not reused after [disconnect].
 */
internal class LiveKitRoomAdapter(
    context: Context,
    /** The main dispatcher's scope. Facts are delivered on it. */
    scope: CoroutineScope,
    /** What this call changes in the audio device. It is built with the room and lives as long. */
    audioDevice: AudioDeviceSetup,
) : RoomAdapter, AudioRouter, CallAudio {
    private val work: CoroutineScope = scope + SupervisorJob(scope.coroutineContext.job)

    private val room: Room = LiveKit.create(
        appContext = context.applicationContext,
        overrides = LiveKitOverrides(
            audioOptions = AudioOptions(
                // A voice call: communication audio mode, voice-call stream, speech attributes.
                audioOutputType = AudioType.CallAudioType(),
                javaAudioDeviceModuleCustomizer = customizer(audioDevice),
            ),
        ),
    )

    private var released = false

    /** The track that carries the agent's voice, while it is subscribed. A reconnect can replace it. */
    private var agentTrack: RemoteAudioTrack? = null

    /** What listens to the agent's voice, each with the sink that feeds it. They outlive the track. */
    private val agentSinks = LinkedHashMap<PcmListener, AudioTrackSink>()

    override var listener: RoomListener? = null

    override val state: RoomState
        get() = when (room.state) {
            Room.State.CONNECTING -> RoomState.CONNECTING
            Room.State.CONNECTED -> RoomState.CONNECTED
            Room.State.RECONNECTING -> RoomState.RECONNECTING
            Room.State.DISCONNECTED -> RoomState.DISCONNECTED
        }

    override val remoteParticipantCount: Int get() = room.remoteParticipants.size

    override fun remoteParticipantAttributes(): List<Map<String, String>> =
        room.remoteParticipants.values.map { it.attributes }

    init {
        // Room events are collected on the main dispatcher. Text stream
        // handlers are called on a background thread, so each stream is moved
        // to the main dispatcher too: one queue, one order.
        work.launch { room.events.collect(::deliver) }
        room.registerTextStreamHandler(Protocol.TRANSCRIPTION_TOPIC) { reader, fromIdentity ->
            val streamId = reader.info.id
            val fromLocal = fromIdentity == room.localParticipant.identity
            val attributes = reader.info.attributes
            work.launch {
                listener?.onTextStreamOpened(streamId, reader.info.topic, fromLocal, attributes)
                val aborted = try {
                    reader.flow.collect { chunk -> listener?.onTextStreamChunk(streamId, chunk) }
                    false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Ended abnormally; what arrived is what was spoken.
                    true
                }
                listener?.onTextStreamClosed(streamId, aborted)
            }
        }
    }

    private fun deliver(event: RoomEvent) {
        // The agent's voice is followed whether or not anybody listens to the room.
        when (event) {
            is RoomEvent.TrackSubscribed ->
                if (event.publication.source == Track.Source.MICROPHONE) {
                    (event.track as? RemoteAudioTrack)?.let(::followAgentTrack)
                }
            is RoomEvent.TrackUnsubscribed -> if (event.track === agentTrack) followAgentTrack(null)
            else -> Unit
        }
        val listener = listener ?: return
        when (event) {
            is RoomEvent.Connected -> listener.onConnected()
            is RoomEvent.Reconnecting -> listener.onReconnecting()
            is RoomEvent.Reconnected -> listener.onReconnected()
            is RoomEvent.Disconnected -> listener.onDisconnected(event.reason.name)
            is RoomEvent.ParticipantConnected -> listener.onParticipantConnected(event.participant.attributes)
            is RoomEvent.ParticipantDisconnected -> listener.onParticipantDisconnected()
            is RoomEvent.ParticipantAttributesChanged ->
                listener.onAttributesChanged(event.participant is LocalParticipant, event.changedAttributes)
            is RoomEvent.TrackSubscribed ->
                if (event.track.kind == Track.Kind.AUDIO) {
                    listener.onAudioTrackSubscribed(event.publication.source == Track.Source.MICROPHONE)
                }
            is RoomEvent.DataReceived -> listener.onData(event.topic, event.data)
            else -> Unit
        }
    }

    /**
     * Routes call audio through LiveKit's audio switch. The preference order
     * applies from the next device change on (and before the call starts);
     * selecting the first available device of that order applies it now.
     */
    override fun route(route: AudioOutputRoute) {
        val handler = room.audioHandler as? AudioSwitchHandler ?: return
        val order: List<Class<out AudioDevice>> = when (route) {
            AudioOutputRoute.SPEAKER -> listOf(SPEAKER, BLUETOOTH, WIRED, EARPIECE)
            AudioOutputRoute.EARPIECE -> listOf(EARPIECE, BLUETOOTH, WIRED, SPEAKER)
            // AUTO, and any route this transport does not know.
            else -> listOf(BLUETOOTH, WIRED, SPEAKER, EARPIECE)
        }
        handler.preferredDeviceList = order
        val available = handler.availableAudioDevices
        order.firstNotNullOfOrNull { wanted -> available.firstOrNull { wanted.isInstance(it) } }
            ?.let(handler::selectDevice)
    }

    private fun followAgentTrack(track: RemoteAudioTrack?) {
        val previous = agentTrack
        if (previous === track) return
        agentSinks.values.forEach { sink -> previous?.removeSink(sink) }
        agentTrack = track
        agentSinks.values.forEach { sink -> track?.addSink(sink) }
    }

    override fun addAgentAudioListener(listener: PcmListener) {
        if (released || listener in agentSinks) return
        // WebRTC delivers 16-bit PCM in the device's byte order, which is little-endian on every Android ABI.
        val sink = AudioTrackSink { audioData, bitsPerSample, sampleRate, numberOfChannels, _, _ ->
            if (bitsPerSample == 16) listener.onPcm(audioData, sampleRate, numberOfChannels)
        }
        agentSinks[listener] = sink
        agentTrack?.addSink(sink)
    }

    override fun removeAgentAudioListener(listener: PcmListener) {
        val sink = agentSinks.remove(listener) ?: return
        agentTrack?.removeSink(sink)
    }

    override suspend fun connect(url: String, token: String) {
        room.connect(url, token)
    }

    override fun disconnect() {
        if (released) return
        released = true
        // The sinks go first: nothing is delivered once the call is over.
        followAgentTrack(null)
        agentSinks.clear()
        // release() disconnects and frees the room's native resources.
        room.release()
        work.cancel()
    }

    override fun setLocalAttributes(attributes: Map<String, String>) {
        room.localParticipant.updateAttributes(attributes)
    }

    override suspend fun publishData(payload: ByteArray, topic: String) {
        room.localParticipant.publishData(payload, DataPublishReliability.RELIABLE, topic).getOrThrow()
    }

    override suspend fun setMicrophoneEnabled(enabled: Boolean) {
        val applied = try {
            room.localParticipant.setMicrophoneEnabled(enabled)
        } catch (denied: SecurityException) {
            throw FishAgentException(
                FishAgentErrorCode.MIC_PERMISSION_DENIED,
                "The microphone permission is not granted",
                cause = denied,
            )
        }
        if (enabled && !applied) {
            throw FishAgentException(FishAgentErrorCode.CONNECTION_FAILED, "The microphone could not be published")
        }
    }

    private companion object {
        /**
         * Runs after LiveKit has set its own choices on the builder. `null`
         * when there is nothing to change, so that the device is then built
         * exactly as LiveKit builds it.
         */
        fun customizer(setup: AudioDeviceSetup): ((JavaAudioDeviceModule.Builder) -> Unit)? {
            val deviceEchoCanceller = setup.deviceEchoCanceller ?: return null
            return { builder -> builder.setUseHardwareAcousticEchoCanceler(deviceEchoCanceller) }
        }

        val BLUETOOTH = AudioDevice.BluetoothHeadset::class.java
        val WIRED = AudioDevice.WiredHeadset::class.java
        val SPEAKER = AudioDevice.Speakerphone::class.java
        val EARPIECE = AudioDevice.Earpiece::class.java
    }
}
