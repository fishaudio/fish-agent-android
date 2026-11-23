package com.fishaudio.agent

import androidx.annotation.DrawableRes
import java.util.Objects

/** Where the agent's voice plays. */
public enum class AudioOutputRoute {
    /** A connected Bluetooth or wired headset wins; otherwise the loudspeaker. */
    AUTO,

    /** The loudspeaker, even with a headset connected. */
    SPEAKER,

    /** The phone's receiver, held to the ear. */
    EARPIECE,
}

/**
 * The notification shown while a call keeps the microphone running in the background.
 *
 *     CallNotification { title = "Talking to support" }
 */
public class CallNotification internal constructor(builder: Builder) {
    public val title: String = builder.title
    public val text: String = builder.text

    /**
     * A drawable resource for the status bar icon. Android draws only its
     * shape, in one colour, so use a flat icon with a transparent background.
     * `0` uses the app's launcher icon, which usually shows as a plain square.
     */
    @DrawableRes
    public val smallIcon: Int = builder.smallIcon

    /** The name of the notification channel, as the user sees it in the system settings. Translate it. */
    public val channelName: String = builder.channelName

    /** A builder that starts from these values. */
    public fun toBuilder(): Builder = Builder().also {
        it.title = title
        it.text = text
        it.smallIcon = smallIcon
        it.channelName = channelName
    }

    override fun equals(other: Any?): Boolean =
        other is CallNotification &&
            title == other.title &&
            text == other.text &&
            smallIcon == other.smallIcon &&
            channelName == other.channelName

    override fun hashCode(): Int = Objects.hash(title, text, smallIcon, channelName)

    override fun toString(): String =
        "CallNotification(title=$title, text=$text, smallIcon=$smallIcon, channelName=$channelName)"

    /** Collects the values of a [CallNotification]. */
    public class Builder {
        public var title: String = "Call in progress"
        public var text: String = ""

        @DrawableRes
        public var smallIcon: Int = 0
        public var channelName: String = "Voice calls"

        public fun build(): CallNotification = CallNotification(this)
    }
}

/** Builds a [CallNotification]: `CallNotification { title = "Talking to support" }`. */
public fun CallNotification(configure: CallNotification.Builder.() -> Unit = {}): CallNotification =
    CallNotification.Builder().apply(configure).build()

/**
 * What a phone needs around a call, on top of [SessionOptions].
 *
 *     MobileOptions { audioOutput = AudioOutputRoute.SPEAKER }
 */
public class MobileOptions internal constructor(builder: Builder) {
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
        other is MobileOptions && audioOutput == other.audioOutput && callNotification == other.callNotification

    override fun hashCode(): Int = Objects.hash(audioOutput, callNotification)

    override fun toString(): String = "MobileOptions(audioOutput=$audioOutput, callNotification=$callNotification)"

    /** Collects the values of [MobileOptions]. Every property is described on [MobileOptions]. */
    public class Builder {
        public var audioOutput: AudioOutputRoute = AudioOutputRoute.AUTO
        public var callNotification: CallNotification? = CallNotification()

        public fun build(): MobileOptions = MobileOptions(this)
    }
}

/** Builds [MobileOptions]: `MobileOptions { callNotification = null }`. Without a block, the defaults. */
public fun MobileOptions(configure: MobileOptions.Builder.() -> Unit = {}): MobileOptions =
    MobileOptions.Builder().apply(configure).build()

/** One entry of a chat log. Streaming entries are refined in place under the same [key]. */
public class ChatMessage internal constructor(
    /** Stable for one segment. Use it as the list key. */
    public val key: String,
    public val role: MessageRole,
    public val text: String,
    /** False while the segment is still streaming. */
    public val isFinal: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        other is ChatMessage && key == other.key && role == other.role && text == other.text && isFinal == other.isFinal

    override fun hashCode(): Int = Objects.hash(key, role, text, isFinal)

    override fun toString(): String = "ChatMessage(key=$key, role=$role, text=$text, isFinal=$isFinal)"
}

/**
 * A call to [Conversation.startSession] ended without a call because
 * [Conversation.endSession] or [Conversation.close] ran while it was starting.
 * Nothing is wrong and there is nothing to show the user.
 */
public class ConversationStartCancelledException :
    IllegalStateException("The conversation start was cancelled by endSession")
