package com.fishaudio.agent.internal.audio.session

import android.media.AudioManager
import android.util.Log
import com.fishaudio.agent.audio.AudioOutputRoute

private const val TAG = "FishAgent"

/**
 * The route call audio goes to when the app asked for [requested] and
 * [available] is what the phone has. Each requested route is an order of
 * preference, so that a call always plays somewhere: the loudspeaker on a
 * tablet asked for its earpiece, for one. `null` when the phone has no route
 * at all.
 */
internal fun routeFor(requested: AudioOutputRoute, available: Set<RouteType>): RouteType? {
    // With a wired headset plugged in, a call does not play on the earpiece, as on a phone's own call screen.
    val choosable = if (RouteType.WIRED_HEADSET in available) available - RouteType.EARPIECE else available
    val order = when (requested) {
        AudioOutputRoute.SPEAKER -> SPEAKER_FIRST
        AudioOutputRoute.EARPIECE -> EARPIECE_FIRST
        // AUTO, and any route this version does not know.
        else -> HEADSET_FIRST
    }
    return order.firstOrNull { it in choosable }
}

private val HEADSET_FIRST = listOf(RouteType.BLUETOOTH, RouteType.WIRED_HEADSET, RouteType.SPEAKER, RouteType.EARPIECE)
private val SPEAKER_FIRST = listOf(RouteType.SPEAKER, RouteType.BLUETOOTH, RouteType.WIRED_HEADSET, RouteType.EARPIECE)
private val EARPIECE_FIRST = listOf(RouteType.EARPIECE, RouteType.BLUETOOTH, RouteType.WIRED_HEADSET, RouteType.SPEAKER)

/**
 * The audio session of one call: it puts the phone in communication mode,
 * asks for audio focus and sends call audio to the requested route, and when
 * the call ends it puts the phone back as it was.
 *
 * Nothing Android refuses here fails the call: a call without audio focus or
 * on another route than asked is still a call. Each failure is logged, and
 * the steps after it still run, so that an ending call restores all it can.
 *
 * Used on one thread only, the one [platform] calls back on. One session
 * serves one call: [start], any number of [route], [end].
 */
internal class AudioSession(private val platform: AudioPlatform) {
    /** The phone's audio before the call. Set from [start] to [end]. */
    private var before: PhoneAudio? = null

    private var requested: AudioOutputRoute = AudioOutputRoute.AUTO

    /** Where this session last sent call audio. */
    private var selected: RouteType? = null

    /** Android's answer to the call's request for audio focus. `null` before [start] and after [end]. */
    var focus: AudioFocusAnswer? = null
        private set

    fun start(route: AudioOutputRoute) {
        if (before != null) return
        before = PhoneAudio(
            mode = attempt("read the audio mode") { platform.mode } ?: AudioManager.MODE_NORMAL,
            microphoneMuted = attempt("read the microphone mute") { platform.microphoneMuted } ?: false,
            speakerphoneOn = attempt("read the speakerphone switch") { platform.speakerphoneOn } ?: false,
        )
        requested = route
        // A microphone left muted for the whole phone would make a silent call.
        attempt("unmute the phone's microphone") { platform.microphoneMuted = false }
        focus = attempt("ask for audio focus") { platform.requestFocus() } ?: AudioFocusAnswer.REFUSED
        if (focus != AudioFocusAnswer.GRANTED) Log.w(TAG, "The call has no audio focus yet: Android answered $focus")
        attempt("enter communication mode") { platform.mode = AudioManager.MODE_IN_COMMUNICATION }
        attempt("watch the audio routes") { platform.onRoutesChanged = ::applyRoute }
        applyRoute()
    }

    /** Changes the requested route. Before [start] and after [end] it does nothing. */
    fun route(route: AudioOutputRoute) {
        if (before == null) return
        requested = route
        applyRoute()
    }

    /**
     * Sends call audio where the requested route says, given the routes the
     * phone has now. Also called when those change, so a headset that is
     * connected or removed moves the call's audio when the requested route says so.
     */
    private fun applyRoute() {
        if (before == null) return
        val available = attempt("read the audio routes") { platform.availableRoutes() } ?: return
        val route = routeFor(requested, available)
        if (route == selected) return
        selected = route
        if (route == null) return
        val taken = attempt("route call audio to $route") { platform.select(route) }
        if (taken == false) Log.w(TAG, "Android did not route call audio to $route")
    }

    fun end() {
        val before = before ?: return
        this.before = null
        selected = null
        focus = null
        attempt("stop watching the audio routes") { platform.onRoutesChanged = null }
        attempt("give back the audio route") { platform.clearSelection() }
        attempt("restore the audio mode") { platform.mode = before.mode }
        attempt("restore the microphone mute") { platform.microphoneMuted = before.microphoneMuted }
        attempt("restore the speakerphone switch") { platform.speakerphoneOn = before.speakerphoneOn }
        attempt("abandon audio focus") { platform.abandonFocus() }
    }

    /** One step on the phone's audio. A step Android fails is logged and gives `null`; the next one still runs. */
    private inline fun <T> attempt(what: String, step: () -> T): T? = try {
        step()
    } catch (error: RuntimeException) {
        Log.w(TAG, "The audio session could not $what", error)
        null
    }

    private class PhoneAudio(val mode: Int, val microphoneMuted: Boolean, val speakerphoneOn: Boolean)
}
