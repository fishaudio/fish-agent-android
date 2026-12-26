package com.fishaudio.agent.internal.audio.session

import android.media.AudioManager
import android.util.Log
import com.fishaudio.agent.audio.AudioOutputRoute
import java.util.EnumSet

private const val TAG = "FishAgent"

/**
 * How long a route may take to carry call audio after Android took the
 * request for it. A Bluetooth voice link that is not up by then is not
 * coming.
 */
internal const val ROUTE_TIMEOUT_MILLIS = 5_000L

/**
 * A call's routes as its audio session has them: the route it sent call
 * audio to, and the routes that can be chosen, in the order `AUTO` prefers
 * them.
 */
internal data class AudioRoutes(val active: AudioOutputRoute?, val available: Set<AudioOutputRoute>)

/**
 * The routes a call can be sent to when [available] is what the phone has.
 * With a wired headset plugged in, a call does not play on the earpiece, as
 * on a phone's own call screen.
 */
internal fun choosableRoutes(available: Set<RouteType>): Set<RouteType> =
    if (RouteType.WIRED_HEADSET in available) available - RouteType.EARPIECE else available

/**
 * The route call audio goes to when the app asked for [requested] and
 * [available] is what the phone has. Each requested route is an order of
 * preference, so that a call always plays somewhere: the loudspeaker on a
 * tablet asked for its earpiece, for one. `null` when the phone has no route
 * at all.
 */
internal fun routeFor(requested: AudioOutputRoute, available: Set<RouteType>): RouteType? {
    val choosable = choosableRoutes(available)
    val order = when (requested) {
        AudioOutputRoute.SPEAKER -> SPEAKER_FIRST
        AudioOutputRoute.EARPIECE -> EARPIECE_FIRST
        AudioOutputRoute.WIRED_HEADSET -> WIRED_FIRST
        // AUTO and BLUETOOTH, and any route this version does not know.
        else -> HEADSET_FIRST
    }
    return order.firstOrNull { it in choosable }
}

private val HEADSET_FIRST = listOf(RouteType.BLUETOOTH, RouteType.WIRED_HEADSET, RouteType.SPEAKER, RouteType.EARPIECE)
private val WIRED_FIRST = listOf(RouteType.WIRED_HEADSET, RouteType.BLUETOOTH, RouteType.SPEAKER, RouteType.EARPIECE)
private val SPEAKER_FIRST = listOf(RouteType.SPEAKER, RouteType.BLUETOOTH, RouteType.WIRED_HEADSET, RouteType.EARPIECE)
private val EARPIECE_FIRST = listOf(RouteType.EARPIECE, RouteType.BLUETOOTH, RouteType.WIRED_HEADSET, RouteType.SPEAKER)

private fun RouteType.asOutput(): AudioOutputRoute = when (this) {
    RouteType.SPEAKER -> AudioOutputRoute.SPEAKER
    RouteType.EARPIECE -> AudioOutputRoute.EARPIECE
    RouteType.WIRED_HEADSET -> AudioOutputRoute.WIRED_HEADSET
    RouteType.BLUETOOTH -> AudioOutputRoute.BLUETOOTH
}

/**
 * The audio session of one call: it puts the phone in communication mode,
 * asks for audio focus and sends call audio to the requested route, and when
 * the call ends it puts the phone back as it was.
 *
 * Nothing Android refuses here fails the call: a call without audio focus or
 * on another route than asked is still a call. Each failure is logged, and
 * the steps after it still run, so that an ending call restores all it can.
 *
 * Used on one thread only, the one [platform] calls back on and [later] runs
 * its tasks on. One session serves one call: [start], any number of [route],
 * [end].
 */
internal class AudioSession(
    private val platform: AudioPlatform,
    private val later: Later,
    /** Called on the session's thread. */
    private val listener: AudioSessionListener = Unheard,
) {
    /** The phone's audio before the call. Set from [start] to [end]. */
    private var before: PhoneAudio? = null

    private var requested: AudioOutputRoute = AudioOutputRoute.AUTO

    /** Where this session last sent call audio. */
    private var selected: RouteType? = null

    /**
     * Routes Android did not take the request for, or that took it and then
     * never carried call audio. They are left out of the choice until the
     * phone loses them, a headset that is turned off for one, or the app
     * asks for another route.
     */
    private val failed = EnumSet.noneOf(RouteType::class.java)

    /** Takes back the check of whether [selected] carries call audio. */
    private var cancelCheck: (() -> Unit)? = null

    /** What [onRoutes] was last told. */
    private var reported: AudioRoutes? = null

    /** Android's answer to the call's request for audio focus. `null` before [start] and after [end]. */
    var focus: AudioFocusAnswer? = null
        private set

    /** Whether the call waits for audio focus that Android will give it, as [listener] was last told. */
    private var waitingForFocus = false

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
        attempt("watch the audio focus") { platform.onFocusChanged = ::onFocusChanged }
        focus = attempt("ask for audio focus") { platform.requestFocus() } ?: AudioFocusAnswer.REFUSED
        if (focus != AudioFocusAnswer.GRANTED) Log.w(TAG, "The call has no audio focus yet: Android answered $focus")
        // Android grants a delayed request once whoever has the focus lets go. A refused one it never grants.
        waitForFocus(focus == AudioFocusAnswer.DELAYED)
        attempt("enter communication mode") { platform.mode = AudioManager.MODE_IN_COMMUNICATION }
        attempt("watch the audio routes") { platform.onRoutesChanged = ::applyRoute }
        applyRoute()
    }

    /** Changes the requested route. Before [start] and after [end] it does nothing. */
    fun route(route: AudioOutputRoute) {
        if (before == null) return
        // Another request is a new try for a route that failed.
        if (route != requested) failed.clear()
        requested = route
        applyRoute()
    }

    /**
     * The call waits for focus only while Android has promised it: during a
     * loss for a while, and after a delayed answer. A loss for good is not
     * waited out, since no gain follows it.
     */
    private fun onFocusChanged(change: AudioFocusChange) {
        if (before == null) return
        waitForFocus(change == AudioFocusChange.LOST_FOR_NOW)
    }

    private fun waitForFocus(waiting: Boolean) {
        if (waiting == waitingForFocus) return
        waitingForFocus = waiting
        listener.onWaitingForFocus(waiting)
    }

    /**
     * Sends call audio where the requested route says, given the routes the
     * phone has now. Also called when those change, so a headset that is
     * connected or removed moves the call's audio when the requested route says so.
     */
    private fun applyRoute() {
        if (before == null) return
        val available = attempt("read the audio routes") { platform.availableRoutes() } ?: return
        val choosable = choosableRoutes(available)
        failed.retainAll(available)
        val route = routeFor(requested, choosable - failed)
        if (route != selected) {
            stopChecking()
            selected = route
            if (route != null && !send(route)) return passOver(route)
        }
        val routes = AudioRoutes(selected?.asOutput(), HEADSET_FIRST.filter { it in choosable }.mapTo(LinkedHashSet()) { it.asOutput() })
        if (routes != reported) {
            reported = routes
            listener.onRoutes(routes)
        }
    }

    /** Asks Android to play the call on [route]. `false` when Android did not take the request. */
    private fun send(route: RouteType): Boolean {
        if (attempt("route call audio to $route") { platform.select(route) } != true) {
            Log.w(TAG, "Android did not route call audio to $route. The call moves to the next route.")
            return false
        }
        if (attempt("see whether $route carries call audio") { platform.isActive(route) } == false) {
            cancelCheck = later(ROUTE_TIMEOUT_MILLIS) { giveUpOn(route) }
        }
        return true
    }

    /** [route] had its time. If it still carries no call audio, the call moves to the next route in the order. */
    private fun giveUpOn(route: RouteType) {
        cancelCheck = null
        if (before == null || selected != route) return
        if (attempt("see whether $route carries call audio") { platform.isActive(route) } != false) return
        Log.w(TAG, "$route did not carry call audio after $ROUTE_TIMEOUT_MILLIS ms. The call moves to the next route.")
        passOver(route)
    }

    /** Leaves [route] out of the choice from here on, and sends the call to the next one in the order. */
    private fun passOver(route: RouteType) {
        failed.add(route)
        applyRoute()
    }

    private fun stopChecking() {
        cancelCheck?.invoke()
        cancelCheck = null
    }

    fun end() {
        val before = before ?: return
        this.before = null
        stopChecking()
        selected = null
        failed.clear()
        reported = null
        focus = null
        waitingForFocus = false
        attempt("stop watching the audio focus") { platform.onFocusChanged = null }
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

    private object Unheard : AudioSessionListener {
        override fun onRoutes(routes: AudioRoutes) = Unit
        override fun onWaitingForFocus(waiting: Boolean) = Unit
    }
}
