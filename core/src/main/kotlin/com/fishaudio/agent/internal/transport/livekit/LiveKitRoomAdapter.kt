package com.fishaudio.agent.internal.transport.livekit

import android.content.Context
import android.media.AudioFormat
import com.fishaudio.agent.FishAgentErrorCode
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.CaptureProcessor
import com.fishaudio.agent.internal.protocol.Protocol
import com.fishaudio.agent.internal.transport.AudioRouter
import com.fishaudio.agent.internal.transport.CallAudio
import com.fishaudio.agent.internal.transport.PcmListener
import io.livekit.android.AudioOptions
import io.livekit.android.AudioType
import io.livekit.android.LiveKit
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.LiveKitOverrides
import io.livekit.android.audio.AudioBufferCallback
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.audio.NoAudioHandler
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.LocalParticipant
import io.livekit.android.room.track.AudioTrack
import io.livekit.android.room.track.DataPublishReliability
import io.livekit.android.room.track.LocalAudioTrack
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.Track
import java.nio.ByteBuffer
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
    /**
     * Whether LiveKit sets the phone's audio mode, asks for audio focus and
     * routes call audio, as it does by itself. Without it LiveKit touches none
     * of them, and [route] does nothing: the SDK's audio session has them.
     */
    handlesPhoneAudio: Boolean,
) : RoomAdapter, AudioRouter, CallAudio {
    private val work: CoroutineScope = scope + SupervisorJob(scope.coroutineContext.job)

    private val room: Room = LiveKit.create(
        appContext = context.applicationContext,
        overrides = LiveKitOverrides(
            audioOptions = AudioOptions(
                // A voice call: communication audio mode, voice-call stream, speech attributes.
                audioOutputType = AudioType.CallAudioType(),
                // `null` is LiveKit's own handler, the audio switch.
                audioHandler = if (handlesPhoneAudio) null else NoAudioHandler(),
                javaAudioDeviceModuleCustomizer = customizer(audioDevice),
            ),
        ),
    )

    private var released = false

    /** The agent's voice: its microphone-source track, while it is subscribed. A reconnect can replace it. */
    private val agentVoice = TrackTap()

    /** The phone's microphone: the local microphone track, once it is published. */
    private val microphone = TrackTap()

    /** The gain on what the agent sends, as WebRTC counts it: 1 plays a track as it arrives. */
    private var agentVolume = 1.0

    private var mutedSpeechListener: ((Float) -> Unit)? = null

    /** The capture processor is on the microphone's way to the call. It stays there for the room's life. */
    private var captureProcessorInstalled = false

    /** `null` unless the call was set up for it. Then nothing of the SDK is on the microphone's way to the call. */
    private val captureProcessor: CaptureProcessor? = if (!audioDevice.captureProcessor) null else {
        // It reports on the audio record thread. The listener is called on the main dispatcher.
        CaptureProcessor { level -> work.launch { mutedSpeechListener?.invoke(level) } }
    }

    /** What LiveKit calls with each captured buffer before it goes to WebRTC, once it is installed. */
    private val captureCallback: AudioBufferCallback? = captureProcessor?.let { processor ->
        object : AudioBufferCallback {
            override fun onBuffer(
                buffer: ByteBuffer,
                audioFormat: Int,
                channelCount: Int,
                sampleRate: Int,
                bytesRead: Int,
                captureTimeNs: Long,
            ): Long {
                val sixteenBit = audioFormat == AudioFormat.ENCODING_PCM_16BIT || audioFormat == AudioFormat.ENCODING_DEFAULT
                processor.process(buffer, bytesRead, sampleRate, channelCount, sixteenBit)
                // What LiveKit answers when no callback is set, so that the
                // call's timing is the same with the processor as without.
                return 0L
            }
        }
    }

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
            is RoomEvent.TrackSubscribed -> (event.track as? RemoteAudioTrack)?.let { track ->
                // A track starts at full volume, also the one a reconnect brings.
                if (agentVolume != 1.0) track.setVolume(agentVolume)
                if (event.publication.source == Track.Source.MICROPHONE) agentVoice.follow(track)
            }
            is RoomEvent.TrackUnsubscribed -> if (agentVoice.isOn(event.track)) agentVoice.follow(null)
            // A reconnect publishes the microphone again.
            is RoomEvent.Reconnected -> followMicrophone()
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
     * Routes call audio through LiveKit's audio switch, in a room that has
     * one. The preference order applies from the next device change on (and
     * before the call starts); selecting the first available device of that
     * order applies it now.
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

    override fun addAgentAudioListener(listener: PcmListener) {
        if (!released) agentVoice.add(listener)
    }

    override fun removeAgentAudioListener(listener: PcmListener) = agentVoice.remove(listener)

    // A sink on the local track gets what the audio device recorded, through
    // the samples callback LiveKit sets on it: the phone's capture, before
    // WebRTC processes it. It keeps arriving while the track is muted.
    override fun addMicrophoneAudioListener(listener: PcmListener) {
        if (!released) microphone.add(listener)
    }

    override fun removeMicrophoneAudioListener(listener: PcmListener) = microphone.remove(listener)

    // The gain is WebRTC's on each remote track. It is applied to the decoded
    // audio after the track's sinks have had it, so listeners are not scaled.
    override fun setAgentVolume(volume: Float) {
        if (released) return
        agentVolume = volume.toDouble()
        room.remoteParticipants.values
            .flatMap { participant -> participant.audioTrackPublications }
            .forEach { (_, track) -> (track as? RemoteAudioTrack)?.setVolume(agentVolume) }
    }

    override fun setMutedSpeechListener(listener: ((level: Float) -> Unit)?) {
        mutedSpeechListener = listener
    }

    override fun setMicrophoneSilenced(silenced: Boolean): Boolean {
        val processor = captureProcessor?.takeIf { captureProcessorInstalled } ?: return false
        processor.muted = silenced
        return true
    }

    private fun publishedMicrophone(): LocalAudioTrack? =
        room.localParticipant.getTrackPublication(Track.Source.MICROPHONE)?.track as? LocalAudioTrack

    /** The microphone's track is known, or known again: taps follow it, and the capture processor is put on it. */
    private fun followMicrophone() {
        val track = publishedMicrophone()
        microphone.follow(track)
        if (captureCallback != null && track != null) {
            // LiveKit keeps one callback for the room's microphone, whichever track it is set through.
            track.setAudioBufferCallback(captureCallback)
            captureProcessorInstalled = true
        }
    }

    override suspend fun connect(url: String, token: String) {
        room.connect(url, token)
    }

    override fun disconnect() {
        if (released) return
        released = true
        // The sinks go first: nothing is delivered once the call is over.
        agentVoice.close()
        microphone.close()
        mutedSpeechListener = null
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
        // The first enable creates and publishes the track. Muting keeps it.
        followMicrophone()
    }

    /**
     * The listeners of one stream of the call's audio and the track that
     * carries it right now. Listeners outlive tracks: they can be added before
     * there is a track and move along when it is replaced. Used on the main
     * dispatcher only.
     */
    private class TrackTap {
        private var track: AudioTrack? = null
        private val sinks = LinkedHashMap<PcmListener, AudioTrackSink>()

        fun isOn(track: Track?): Boolean = track != null && this.track === track

        fun follow(track: AudioTrack?) {
            val previous = this.track
            if (previous === track) return
            sinks.values.forEach { sink -> previous?.removeSink(sink) }
            this.track = track
            sinks.values.forEach { sink -> track?.addSink(sink) }
        }

        fun add(listener: PcmListener) {
            if (listener in sinks) return
            // 16-bit PCM in the device's byte order, which is little-endian on every Android ABI.
            val sink = AudioTrackSink { audioData, bitsPerSample, sampleRate, numberOfChannels, _, _ ->
                if (bitsPerSample == 16) listener.onPcm(audioData, sampleRate, numberOfChannels)
            }
            sinks[listener] = sink
            track?.addSink(sink)
        }

        fun remove(listener: PcmListener) {
            val sink = sinks.remove(listener) ?: return
            track?.removeSink(sink)
        }

        /** Nothing is delivered from here on. */
        fun close() {
            follow(null)
            sinks.clear()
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
