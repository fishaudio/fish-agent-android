package com.fishaudio.agent.audio

import java.io.Serializable

/**
 * Where the agent's voice plays: a type of place, not one device. [value] is
 * the route as the React Native SDK spells it, for example `"speaker"`.
 *
 * Not an enum, so that a route added in a minor release does not break an
 * app. Compare with the constants and keep an `else` branch.
 */
public class AudioOutputRoute private constructor(public val value: String) : Serializable {
    override fun equals(other: Any?): Boolean = other is AudioOutputRoute && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        /** A connected Bluetooth or wired headset wins; otherwise the loudspeaker. */
        @JvmField public val AUTO: AudioOutputRoute = AudioOutputRoute("auto")

        /** The loudspeaker, even with a headset connected. */
        @JvmField public val SPEAKER: AudioOutputRoute = AudioOutputRoute("speaker")

        /** The phone's receiver, held to the ear. */
        @JvmField public val EARPIECE: AudioOutputRoute = AudioOutputRoute("earpiece")

        /** A headset on a cable or by USB. */
        @JvmField public val WIRED_HEADSET: AudioOutputRoute = AudioOutputRoute("wired_headset")

        /**
         * A Bluetooth headset, and on Android 12 and later also a Bluetooth hearing
         * aid. With more than one connected, Android chooses among them.
         */
        @JvmField public val BLUETOOTH: AudioOutputRoute = AudioOutputRoute("bluetooth")

        // Fixed, since the default is computed from the constants and would change with every new one.
        private const val serialVersionUID: Long = 1L
    }
}
