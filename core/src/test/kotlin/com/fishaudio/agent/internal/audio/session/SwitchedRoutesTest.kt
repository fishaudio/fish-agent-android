package com.fishaudio.agent.internal.audio.session

import android.media.AudioDeviceInfo
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.session.RouteType.BLUETOOTH
import com.fishaudio.agent.internal.audio.session.RouteType.EARPIECE
import com.fishaudio.agent.internal.audio.session.RouteType.SPEAKER
import com.fishaudio.agent.internal.audio.session.RouteType.WIRED_HEADSET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Routing with the two switches of Android 7 to 11, and the audio session on top of it. */
class SwitchedRoutesTest {
    /** What was asked of the two switches, in order. */
    private val asked = ArrayList<String>()
    private val routes = SwitchedRoutes(
        speakerphone = { on -> asked.add("speakerphone $on") },
        bluetoothLink = { held -> asked.add(if (held) "start link" else "stop link") },
    )

    private fun takeAsked(): List<String> = asked.toList().also { asked.clear() }

    @Test
    fun `the loudspeaker is the speakerphone switch`() {
        routes.select(SPEAKER)
        assertEquals(listOf("speakerphone true"), takeAsked())
    }

    @Test
    fun `the earpiece and a wired headset are both switches off`() {
        routes.select(EARPIECE)
        assertEquals(listOf("speakerphone false"), takeAsked())
        routes.select(WIRED_HEADSET)
        assertEquals(listOf("speakerphone false"), takeAsked())
    }

    @Test
    fun `a Bluetooth headset is a voice link, started once`() {
        routes.select(BLUETOOTH)
        assertEquals(listOf("speakerphone false", "start link"), takeAsked())

        routes.select(BLUETOOTH)
        assertEquals("the link is not started twice", listOf("speakerphone false"), takeAsked())
    }

    @Test
    fun `the link is stopped when the call moves to another route`() {
        routes.select(BLUETOOTH)
        takeAsked()

        routes.select(SPEAKER)
        assertEquals(listOf("speakerphone true", "stop link"), takeAsked())

        routes.select(EARPIECE)
        assertEquals("and not stopped again", listOf("speakerphone false"), takeAsked())
    }

    @Test
    fun `the link is stopped at the end of the call, when there is one`() {
        routes.select(BLUETOOTH)
        takeAsked()
        routes.clear()
        assertEquals(listOf("stop link"), takeAsked())

        routes.select(SPEAKER)
        takeAsked()
        routes.clear()
        assertEquals("a call on the loudspeaker has no link to stop", emptyList<String>(), takeAsked())
    }

    @Test
    fun `a headset is tried again with a new link`() {
        routes.select(BLUETOOTH)
        routes.select(SPEAKER)
        takeAsked()

        routes.select(BLUETOOTH)
        assertEquals(listOf("speakerphone false", "start link"), takeAsked())
    }

    @Test
    fun `a link that was lost is stopped and started anew when the headset is asked for again`() {
        routes.select(BLUETOOTH, linkLost = true)
        assertEquals("the first time there is no link to stop", listOf("speakerphone false", "start link"), takeAsked())

        // A phone call took the link, and Android does not give it back.
        routes.select(BLUETOOTH, linkLost = true)
        assertEquals(listOf("speakerphone false", "stop link", "start link"), takeAsked())

        routes.clear()
        assertEquals("one link is held, whatever was started before", listOf("stop link"), takeAsked())
    }

    @Test
    fun `the devices of Android 7 to 11 map to route types, and music-only Bluetooth is none`() {
        assertEquals(SPEAKER, switchedRouteTypeOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(EARPIECE, switchedRouteTypeOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        for (wired in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)) {
            assertEquals("device type $wired", WIRED_HEADSET, switchedRouteTypeOf(wired))
        }
        assertEquals(BLUETOOTH, switchedRouteTypeOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertNull(switchedRouteTypeOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertNull(switchedRouteTypeOf(AudioDeviceInfo.TYPE_TELEPHONY))
        assertNull(switchedRouteTypeOf(AudioDeviceInfo.TYPE_HDMI))
    }

    @Test
    fun `a device that makes phone calls has an earpiece, listed or not`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val earpiece = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        assertEquals(setOf(SPEAKER, EARPIECE), switchedRouteTypes(listOf(speaker), makesPhoneCalls = true))
        assertEquals("a tablet", setOf(SPEAKER), switchedRouteTypes(listOf(speaker), makesPhoneCalls = false))
        assertEquals(
            "a handheld without phone calls, with an earpiece Android lists",
            setOf(SPEAKER, EARPIECE),
            switchedRouteTypes(listOf(speaker, earpiece), makesPhoneCalls = false),
        )
        assertEquals(
            setOf(SPEAKER, EARPIECE, WIRED_HEADSET, BLUETOOTH),
            switchedRouteTypes(
                listOf(speaker, earpiece, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                makesPhoneCalls = true,
            ),
        )
    }

    // ---- a whole call on these versions: the audio session over the two switches ----

    /** A phone with Android 7 to 11, faked down to its two switches. */
    private inner class SwitchedPhone(vararg routes: RouteType) : AudioPlatform {
        val has = routes.toMutableSet()
        var linkUp = false

        override var mode = 0
        override var microphoneMuted = false
        override var speakerphoneOn = false
            set(value) {
                asked.add("speakerphone $value")
                field = value
            }

        override fun requestFocus() = AudioFocusAnswer.GRANTED
        override fun abandonFocus() = Unit
        override var onFocusChanged: ((AudioFocusChange) -> Unit)? = null
        override fun availableRoutes(): Set<RouteType> = has.toSet()

        override fun select(route: RouteType): Boolean {
            this@SwitchedRoutesTest.routes.select(route, linkLost = !linkUp)
            return true
        }

        override fun isActive(route: RouteType) = route != BLUETOOTH || linkUp
        override fun clearSelection() = this@SwitchedRoutesTest.routes.clear()
        override var onRoutesChanged: (() -> Unit)? = null
    }

    @Test
    fun `a call on a headset starts one link and stops it when the call ends`() {
        val timer = FakeTimer()
        val phone = SwitchedPhone(SPEAKER, EARPIECE, BLUETOOTH)
        val session = AudioSession(phone, timer::later)

        session.start(AudioOutputRoute.AUTO)
        assertEquals(listOf("speakerphone false", "start link"), takeAsked())
        phone.linkUp = true
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(emptyList<String>(), takeAsked())

        session.end()
        assertEquals(listOf("stop link", "speakerphone false"), takeAsked())
    }

    @Test
    fun `a link that drops during the call is started anew, and the call stays on the headset when it comes up`() {
        val timer = FakeTimer()
        val phone = SwitchedPhone(SPEAKER, EARPIECE, BLUETOOTH)
        val session = AudioSession(phone, timer::later)
        session.start(AudioOutputRoute.AUTO)
        phone.linkUp = true
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        takeAsked()

        // Android tells that the link is down.
        phone.linkUp = false
        phone.onRoutesChanged?.invoke()
        assertEquals(listOf("speakerphone false", "stop link", "start link"), takeAsked())

        phone.linkUp = true
        phone.onRoutesChanged?.invoke()
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(emptyList<String>(), takeAsked())

        session.end()
        assertEquals(listOf("stop link", "speakerphone false"), takeAsked())
    }

    @Test
    fun `a link that does not come up is stopped, and the call plays on the loudspeaker`() {
        val timer = FakeTimer()
        val phone = SwitchedPhone(SPEAKER, EARPIECE, BLUETOOTH)
        val session = AudioSession(phone, timer::later)
        session.start(AudioOutputRoute.AUTO)
        takeAsked()

        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(listOf("speakerphone true", "stop link"), takeAsked())

        session.end()
        assertEquals("no link is left to stop", listOf("speakerphone false"), takeAsked())
    }

    @Test
    fun `the routes are told the same way on these versions`() {
        val timer = FakeTimer()
        val phone = SwitchedPhone(SPEAKER, EARPIECE, BLUETOOTH)
        val told = Told()
        val reports = told.routes
        val session = AudioSession(phone, timer::later, told)
        val bluetooth = AudioOutputRoute.BLUETOOTH
        val speaker = AudioOutputRoute.SPEAKER
        val earpiece = AudioOutputRoute.EARPIECE

        session.start(AudioOutputRoute.AUTO)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        phone.has.add(WIRED_HEADSET)
        phone.onRoutesChanged?.invoke()
        session.route(AudioOutputRoute.SPEAKER)

        assertEquals(
            listOf(
                AudioRoutes(bluetooth, linkedSetOf(bluetooth, speaker, earpiece)),
                // The link did not come up.
                AudioRoutes(speaker, linkedSetOf(bluetooth, speaker, earpiece)),
                AudioRoutes(AudioOutputRoute.WIRED_HEADSET, linkedSetOf(bluetooth, AudioOutputRoute.WIRED_HEADSET, speaker)),
                AudioRoutes(speaker, linkedSetOf(bluetooth, AudioOutputRoute.WIRED_HEADSET, speaker)),
            ),
            reports,
        )
    }

    @Test
    fun `a headset turned off during the call stops its link and moves the call`() {
        val timer = FakeTimer()
        val phone = SwitchedPhone(SPEAKER, EARPIECE, BLUETOOTH).apply { linkUp = true }
        val session = AudioSession(phone, timer::later)
        session.start(AudioOutputRoute.AUTO)
        takeAsked()

        phone.has.remove(BLUETOOTH)
        phone.onRoutesChanged?.invoke()

        assertEquals(listOf("speakerphone true", "stop link"), takeAsked())
    }
}
