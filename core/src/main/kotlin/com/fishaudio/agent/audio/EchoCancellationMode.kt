package com.fishaudio.agent.audio

import java.io.Serializable

/**
 * What keeps the agent's own voice, picked up by the microphone, from going
 * back to the agent. Set it with
 * [ConversationOptions.echoCancellation][com.fishaudio.agent.ConversationOptions.echoCancellation].
 *
 * Not an enum, so that a mode added in a minor release does not break an
 * app. Compare with the constants and keep an `else` branch.
 */
public class EchoCancellationMode private constructor(public val value: String) : Serializable {
    override fun equals(other: Any?): Boolean = other is EchoCancellationMode && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        /**
         * The phone's own echo canceller on Android 10 and later when the
         * phone has one, and WebRTC's software echo canceller otherwise.
         */
        @JvmField public val AUTO: EchoCancellationMode = EchoCancellationMode("auto")

        /**
         * WebRTC's software echo canceller on every phone. The phone's own is
         * not put on the microphone.
         *
         * For when users of some phones hear the agent cut itself off or
         * answer its own words: the phone's echo canceller lets the agent's
         * voice through, and the agent takes it for the user speaking. The
         * software canceller uses some more CPU during a call.
         */
        @JvmField public val SOFTWARE: EchoCancellationMode = EchoCancellationMode("software")

        // Fixed, since the default is computed from the constants and would change with every new one.
        private const val serialVersionUID: Long = 1L
    }
}
