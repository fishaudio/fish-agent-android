package com.fishaudio.agent.internal.audio.session

// The phone's audio as an audio session sees it: the seam under the session's
// logic. Tests replace it with a fake; the app gets the implementation for its
// Android version. Not part of the public API.

/** A type of place a call's audio can play, as a phone has them. */
internal enum class RouteType {
    SPEAKER,
    EARPIECE,

    /** On a cable or by USB. */
    WIRED_HEADSET,
    BLUETOOTH,
}

/** What Android tells a call about the audio focus it asked for, after the answer to the request. */
internal enum class AudioFocusChange {
    /** The call has the focus: granted after a delay, or returned. */
    GAINED,

    /** Another app has the focus for a while, a phone call for one, and Android returns it afterwards. */
    LOST_FOR_NOW,

    /** Another app has the focus, and Android does not return it. */
    LOST,
}

/**
 * Runs a task on the audio session's thread once some time has passed.
 * Calling what it returns takes the task back.
 */
internal typealias Later = (delayMillis: Long, task: () -> Unit) -> (() -> Unit)

/** What Android answered when a call asked for audio focus. */
internal enum class AudioFocusAnswer {
    GRANTED,

    /** Not now, but Android grants it once whoever holds it lets go: a phone call, for one. */
    DELAYED,
    REFUSED,
}

/**
 * The audio state a call changes. Android keeps it for the whole phone, not
 * for a call, so what an audio session changes here it puts back.
 *
 * Used on one thread only, the audio session's. [onRoutesChanged] is called on
 * that thread too.
 */
internal interface AudioPlatform {
    /** Android's audio mode: one of `AudioManager`'s `MODE_` values. */
    var mode: Int

    /** The phone's own microphone mute, which silences what every app captures. Not the call's mute. */
    var microphoneMuted: Boolean

    /** Whether this app has asked for the loudspeaker with Android's speakerphone switch. */
    var speakerphoneOn: Boolean

    /** Asks for audio focus for a voice call, to hold until [abandonFocus]. */
    fun requestFocus(): AudioFocusAnswer

    /**
     * Called with each change of the focus [requestFocus] asked for. `null`
     * for nobody. A loss that only asks other audio to play lower is not
     * told: a call does not play lower.
     */
    var onFocusChanged: ((AudioFocusChange) -> Unit)?

    fun abandonFocus()

    /** The routes call audio can be sent to right now. */
    fun availableRoutes(): Set<RouteType>

    /** Sends call audio to [route]. `false` when Android did not take the request. */
    fun select(route: RouteType): Boolean

    /**
     * Whether call audio goes to [route] by now, after [select] took the
     * request. A Bluetooth headset needs a voice link first, which takes a
     * moment to come up and may not come up at all. Later it tells whether
     * the request still stands: a link can drop, and Android lets go of a
     * device that is unplugged. [onRoutesChanged] is called when this may
     * have changed.
     */
    fun isActive(route: RouteType): Boolean

    /** Takes back what [select] asked for: Android chooses the route again. */
    fun clearSelection()

    /**
     * Called whenever [availableRoutes] or [isActive] may have changed, as
     * when a headset is connected or removed, or its voice link comes up or
     * drops. `null` for nobody.
     */
    var onRoutesChanged: (() -> Unit)?
}
