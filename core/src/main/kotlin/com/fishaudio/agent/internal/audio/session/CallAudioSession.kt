package com.fishaudio.agent.internal.audio.session

import com.fishaudio.agent.audio.AudioOutputRoute

/** What a call's audio session tells the call. Its methods may be called on any thread, until the session's `end`. */
internal interface AudioSessionListener {
    /** The call's routes, once the session has them and each time they change. */
    fun onRoutes(routes: AudioRoutes)

    /**
     * Whether the call waits for audio focus that Android will give it:
     * another app has the focus for a while, or had it when the call asked.
     * Told when it changes; a call does not wait when it starts.
     */
    fun onWaitingForFocus(waiting: Boolean)
}

/**
 * The audio session of one call, as the conversation holds it: the phone's
 * audio mode, audio focus and the route of call audio, for as long as the call
 * lasts. One serves one call and is not started again.
 *
 * Its methods are called on the main dispatcher and return at once. What they
 * ask for happens in the order they were called, from one session to the next
 * too: a session that starts after another has ended finds the phone as that
 * one put it back.
 */
internal interface CallAudioSession {
    /** Sets the phone up for a call whose audio plays on [route], and tells [listener] about it until [end]. */
    fun start(route: AudioOutputRoute, listener: AudioSessionListener)

    /** Changes where the call's audio plays. Does nothing before [start] and after [end]. */
    fun route(route: AudioOutputRoute)

    /** Puts the phone back as it was before [start]. Does nothing for a session that was never started. */
    fun end()
}
