package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioOutputRoute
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

    /** A builder that starts from these values. */
    public fun toBuilder(): Builder = Builder().also {
        it.audioOutput = audioOutput
        it.callNotification = callNotification
    }

    override fun equals(other: Any?): Boolean =
        other is ConversationOptions && audioOutput == other.audioOutput && callNotification == other.callNotification

    override fun hashCode(): Int = Objects.hash(audioOutput, callNotification)

    override fun toString(): String = "ConversationOptions(audioOutput=$audioOutput, callNotification=$callNotification)"

    /** Collects the values of [ConversationOptions]. Every property is described on [ConversationOptions]. */
    @FishAgentDsl
    public class Builder {
        public var audioOutput: AudioOutputRoute = AudioOutputRoute.AUTO
        public var callNotification: CallNotification? = CallNotification()

        public fun build(): ConversationOptions = ConversationOptions(this)
    }
}

/** Builds [ConversationOptions]: `ConversationOptions { callNotification = null }`. Without a block, the defaults. */
public fun ConversationOptions(configure: ConversationOptions.Builder.() -> Unit = {}): ConversationOptions =
    ConversationOptions.Builder().apply(configure).build()
