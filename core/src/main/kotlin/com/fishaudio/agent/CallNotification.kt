package com.fishaudio.agent

import androidx.annotation.DrawableRes
import java.util.Objects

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
    @FishAgentDsl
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
