package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.audio.EchoCancellationMode
import java.util.Objects

/**
 * What a phone needs around a call, on top of [SessionOptions].
 *
 *     ConversationOptions { audioOutput = AudioOutputRoute.SPEAKER }
 */
public class ConversationOptions internal constructor(builder: Builder) {
    /** Where the agent's voice plays when a call starts. Change it during a call with [Conversation.setAudioOutput]. */
    public val audioOutput: AudioOutputRoute = builder.audioOutput

    /**
     * During a call with the microphone on, the SDK runs a foreground service
     * with this notification: Android 14 and later silence an app's microphone
     * once it leaves the foreground otherwise. `null` runs no service; the
     * agent then hears nothing while the app is in the background.
     *
     * The notification is only visible when the app holds `POST_NOTIFICATIONS`
     * (Android 13 and later). The service works either way.
     */
    public val callNotification: CallNotification? = builder.callNotification

    /**
     * Which echo canceller a call's microphone goes through. Leave it at
     * [EchoCancellationMode.AUTO] unless users of some phones hear the agent
     * cut itself off or answer its own words; [EchoCancellationMode.SOFTWARE]
     * is for that. It applies to every call of the conversation and cannot be
     * changed during one.
     */
    public val echoCancellation: EchoCancellationMode = builder.echoCancellation

    /**
     * Whether the SDK listens for speech into a muted microphone and emits
     * [ConversationEvent.MutedSpeech], so that an app can tell its user "you
     * are muted". Off by default.
     *
     * With it on, mute works in another way. The microphone goes on being
     * captured and sent, and the SDK replaces its audio with silence: nothing
     * the user says leaves the phone, and the agent receives silence instead
     * of a muted microphone. With it off, mute is the transport's own.
     *
     * A microphone that has not been captured yet, in a call started without
     * it or muted before it connected, is not listened to until it is first unmuted.
     */
    public val mutedSpeechDetection: Boolean = builder.mutedSpeechDetection

    /**
     * Whether a call is held while another app has the audio for a while, an
     * incoming phone call for one: the microphone is muted, the agent is
     * silent and what it was saying is interrupted, until Android gives the
     * audio back (see [Conversation.onHold]). On by default. Off, a call
     * takes no notice of other apps' audio and goes on beside them.
     */
    public val holdOnAudioFocusLoss: Boolean = builder.holdOnAudioFocusLoss

    /** A builder that starts from these values. */
    public fun toBuilder(): Builder = Builder().also {
        it.audioOutput = audioOutput
        it.callNotification = callNotification
        it.echoCancellation = echoCancellation
        it.mutedSpeechDetection = mutedSpeechDetection
        it.holdOnAudioFocusLoss = holdOnAudioFocusLoss
    }

    override fun equals(other: Any?): Boolean =
        other is ConversationOptions &&
            audioOutput == other.audioOutput &&
            callNotification == other.callNotification &&
            echoCancellation == other.echoCancellation &&
            mutedSpeechDetection == other.mutedSpeechDetection &&
            holdOnAudioFocusLoss == other.holdOnAudioFocusLoss

    override fun hashCode(): Int =
        Objects.hash(audioOutput, callNotification, echoCancellation, mutedSpeechDetection, holdOnAudioFocusLoss)

    override fun toString(): String =
        "ConversationOptions(audioOutput=$audioOutput, callNotification=$callNotification, " +
            "echoCancellation=$echoCancellation, mutedSpeechDetection=$mutedSpeechDetection, " +
            "holdOnAudioFocusLoss=$holdOnAudioFocusLoss)"

    /** Collects the values of [ConversationOptions]. Every property is described on [ConversationOptions]. */
    @FishAgentDsl
    public class Builder {
        public var audioOutput: AudioOutputRoute = AudioOutputRoute.AUTO
        public var callNotification: CallNotification? = CallNotification()
        public var echoCancellation: EchoCancellationMode = EchoCancellationMode.AUTO
        public var mutedSpeechDetection: Boolean = false
        public var holdOnAudioFocusLoss: Boolean = true

        public fun build(): ConversationOptions = ConversationOptions(this)
    }
}

/** Builds [ConversationOptions]: `ConversationOptions { callNotification = null }`. Without a block, the defaults. */
public fun ConversationOptions(configure: ConversationOptions.Builder.() -> Unit = {}): ConversationOptions =
    ConversationOptions.Builder().apply(configure).build()
