package com.fishaudio.agent.internal.audio.session

import android.media.AudioDeviceInfo
import java.util.EnumSet

/**
 * How call audio is sent to a route on Android 7 to 11, where an app cannot
 * name the device a call plays on. It has two switches instead: the
 * speakerphone switch, and a voice link to a Bluetooth headset that the app
 * starts and stops. With both off, Android plays a call on a wired headset
 * when one is plugged in and on the earpiece otherwise, so those two routes
 * are the same to it.
 *
 * The link is started once for each time the call moves to the headset, and
 * stopped when the call moves elsewhere or ends: Android counts the starts
 * of an app and holds the link for as long as one is not taken back. A link
 * that Android has dropped it does not bring back by itself, after a phone
 * call for one, so the call's is stopped and started anew when the call
 * asks for the headset again.
 */
internal class SwitchedRoutes(
    private val speakerphone: (on: Boolean) -> Unit,
    private val bluetoothLink: (held: Boolean) -> Unit,
) {
    private var linkHeld = false

    /** Sends the call to [route]. [linkLost] says that the voice link is down, which matters for a link this still holds. */
    fun select(route: RouteType, linkLost: Boolean = false) {
        speakerphone(route == RouteType.SPEAKER)
        if (route == RouteType.BLUETOOTH && linkHeld && linkLost) holdLink(false)
        holdLink(route == RouteType.BLUETOOTH)
    }

    /** Lets go of the link. The speakerphone switch is the audio session's to put back. */
    fun clear() = holdLink(false)

    private fun holdLink(held: Boolean) {
        if (held == linkHeld) return
        linkHeld = held
        bluetoothLink(held)
    }
}

/**
 * The routes a device with Android 7 to 11 has, from the
 * `AudioDeviceInfo.TYPE_` values of its output devices.
 *
 * A device that makes phone calls has an earpiece whether or not Android
 * lists one, which not every such device does. Taking an earpiece for there
 * when it is not costs nothing: with both switches off Android plays the
 * call where it can. Missing one that is there would put a call asked onto
 * the earpiece on the loudspeaker.
 */
internal fun switchedRouteTypes(outputDeviceTypes: List<Int>, makesPhoneCalls: Boolean): Set<RouteType> {
    val routes = outputDeviceTypes.mapNotNullTo(EnumSet.noneOf(RouteType::class.java), ::switchedRouteTypeOf)
    if (makesPhoneCalls) routes.add(RouteType.EARPIECE)
    return routes
}

/**
 * The route type of an output device on Android 7 to 11, by its
 * `AudioDeviceInfo.TYPE_` value. Of the Bluetooth devices only one that
 * holds a voice link is a route: a call does not play on music-only
 * Bluetooth on these versions.
 */
internal fun switchedRouteTypeOf(deviceType: Int): RouteType? = when (deviceType) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteType.SPEAKER
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteType.EARPIECE
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    -> RouteType.WIRED_HEADSET
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> RouteType.BLUETOOTH
    else -> null
}
