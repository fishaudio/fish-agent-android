package com.fishaudio.agent.internal.audio.session

import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.session.RouteType.BLUETOOTH
import com.fishaudio.agent.internal.audio.session.RouteType.EARPIECE
import com.fishaudio.agent.internal.audio.session.RouteType.SPEAKER
import com.fishaudio.agent.internal.audio.session.RouteType.WIRED_HEADSET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A phone's audio, faked: what it is set to, and every change asked of it in order. */
internal class FakeAudioPlatform(vararg routes: RouteType = arrayOf(SPEAKER, EARPIECE)) : AudioPlatform {
    val log = ArrayList<String>()

    /** What the phone has. Change it with [connect] and [remove] during a call. */
    private val routes = routes.toMutableSet()

    /** Where call audio was last sent, until it is given back. */
    var selected: RouteType? = null
        private set
    var hasFocus = false
        private set
    var focusAnswer = AudioFocusAnswer.GRANTED

    /** Routes Android does not take a request for. */
    val refused = HashSet<RouteType>()

    /** Routes that take the request and carry no call audio yet: a Bluetooth headset whose voice link is not up. */
    val notUp = HashSet<RouteType>()

    /** Routes that carry call audio again once they are asked for again. */
    val upWhenAsked = HashSet<RouteType>()

    /** Steps that throw, by the name they are logged under. */
    val failing = HashSet<String>()

    /** What a failing step throws. */
    var failure: (String) -> Throwable = { step -> IllegalStateException("$step failed") }

    /** The phone answers with routes that cannot be read: a failure the session has no step for. */
    var routesUnreadable = false

    private fun step(name: String) {
        log.add(name)
        if (name.substringBefore(' ') in failing) throw failure(name)
    }

    override var mode: Int = AudioManager.MODE_NORMAL
        set(value) {
            step("mode $value")
            field = value
        }

    override var microphoneMuted: Boolean = false
        set(value) {
            step("microphoneMuted $value")
            field = value
        }

    override var speakerphoneOn: Boolean = false
        set(value) {
            step("speakerphoneOn $value")
            field = value
        }

    override fun requestFocus(): AudioFocusAnswer {
        step("requestFocus")
        hasFocus = focusAnswer == AudioFocusAnswer.GRANTED
        return focusAnswer
    }

    override fun abandonFocus() {
        step("abandonFocus")
        hasFocus = false
    }

    override var onFocusChanged: ((AudioFocusChange) -> Unit)? = null

    /** Android tells the call about its focus. */
    fun focus(change: AudioFocusChange) {
        hasFocus = change == AudioFocusChange.GAINED
        onFocusChanged?.invoke(change)
    }

    override fun availableRoutes(): Set<RouteType> = if (routesUnreadable) Unreadable else routes.toSet()

    private object Unreadable : AbstractSet<RouteType>() {
        override val size: Int get() = throw IllegalStateException("The routes cannot be read")

        override fun iterator(): Iterator<RouteType> = throw IllegalStateException("The routes cannot be read")
    }

    override fun select(route: RouteType): Boolean {
        step("select $route")
        if (route in refused) return false
        selected = route
        if (route in upWhenAsked) notUp.remove(route)
        return true
    }

    override fun isActive(route: RouteType): Boolean = route !in notUp

    /** Android takes call audio off [route] and tells the session that something changed: a voice link dropped, a device is gone. */
    fun drop(route: RouteType) {
        notUp.add(route)
        onRoutesChanged?.invoke()
    }

    override fun clearSelection() {
        step("clearSelection")
        selected = null
    }

    override var onRoutesChanged: (() -> Unit)? = null

    fun connect(route: RouteType) {
        routes.add(route)
        onRoutesChanged?.invoke()
    }

    fun remove(route: RouteType) {
        routes.remove(route)
        onRoutesChanged?.invoke()
    }

    /** What was asked of the phone since the last call of this. */
    fun takeLog(): List<String> = log.toList().also { log.clear() }
}

/** Everything an audio session told its call, in order: `routes …` and `waiting true` or `waiting false`. */
internal class Told : AudioSessionListener {
    val routes = ArrayList<AudioRoutes>()
    val waiting = ArrayList<Boolean>()

    override fun onRoutes(routes: AudioRoutes) {
        this.routes.add(routes)
    }

    override fun onWaitingForFocus(waiting: Boolean) {
        this.waiting.add(waiting)
    }
}

/** The audio session's clock, faked: a task runs when the test lets its time pass. */
internal class FakeTimer {
    private class Task(val due: Long, val run: () -> Unit)

    private var now = 0L
    private val tasks = ArrayList<Task>()

    /** Tasks that wait for their time. */
    val waiting: Int get() = tasks.size

    /** The audio session's [Later]. */
    fun later(delayMillis: Long, task: () -> Unit): () -> Unit {
        val waits = Task(now + delayMillis, task)
        tasks.add(waits)
        return { tasks.remove(waits) }
    }

    fun pass(millis: Long) {
        now += millis
        while (true) {
            val due = tasks.filter { it.due <= now }.minByOrNull { it.due } ?: return
            tasks.remove(due)
            due.run()
        }
    }
}

class AudioSessionTest {
    private val timer = FakeTimer()
    private val auto = AudioOutputRoute.AUTO
    private val speaker = AudioOutputRoute.SPEAKER
    private val earpiece = AudioOutputRoute.EARPIECE

    // ---- which route ----

    @Test
    fun `AUTO is a headset when one is connected, otherwise the loudspeaker`() {
        assertEquals(SPEAKER, routeFor(auto, setOf(SPEAKER, EARPIECE)))
        assertEquals(WIRED_HEADSET, routeFor(auto, setOf(SPEAKER, EARPIECE, WIRED_HEADSET)))
        assertEquals(BLUETOOTH, routeFor(auto, setOf(SPEAKER, EARPIECE, BLUETOOTH)))
        assertEquals("Bluetooth before a cable", BLUETOOTH, routeFor(auto, setOf(SPEAKER, EARPIECE, WIRED_HEADSET, BLUETOOTH)))
        assertEquals("a phone with no loudspeaker", EARPIECE, routeFor(auto, setOf(EARPIECE)))
    }

    @Test
    fun `SPEAKER is the loudspeaker even with a headset connected`() {
        assertEquals(SPEAKER, routeFor(speaker, setOf(SPEAKER, EARPIECE)))
        assertEquals(SPEAKER, routeFor(speaker, setOf(SPEAKER, EARPIECE, WIRED_HEADSET, BLUETOOTH)))
        assertEquals("without a loudspeaker the call still plays", BLUETOOTH, routeFor(speaker, setOf(EARPIECE, BLUETOOTH)))
    }

    @Test
    fun `EARPIECE is the earpiece, and what a phone has when it has none`() {
        assertEquals(EARPIECE, routeFor(earpiece, setOf(SPEAKER, EARPIECE)))
        assertEquals(EARPIECE, routeFor(earpiece, setOf(SPEAKER, EARPIECE, BLUETOOTH)))
        assertEquals("a tablet", SPEAKER, routeFor(earpiece, setOf(SPEAKER)))
        assertEquals("a tablet with a headset", BLUETOOTH, routeFor(earpiece, setOf(SPEAKER, BLUETOOTH)))
    }

    @Test
    fun `the earpiece is no choice while a wired headset is plugged in`() {
        assertEquals(WIRED_HEADSET, routeFor(earpiece, setOf(SPEAKER, EARPIECE, WIRED_HEADSET)))
        assertEquals(WIRED_HEADSET, routeFor(speaker, setOf(EARPIECE, WIRED_HEADSET)))
    }

    @Test
    fun `a route this version does not know is routed like AUTO, and no route is no choice`() {
        val unknown = AudioOutputRoute::class.java.getDeclaredConstructor(String::class.java)
            .apply { isAccessible = true }
            .newInstance("somewhere-new")
        assertEquals(BLUETOOTH, routeFor(unknown, setOf(SPEAKER, EARPIECE, BLUETOOTH)))
        assertNull(routeFor(auto, emptySet()))
    }

    @Test
    fun `Android's devices map to the four route types`() {
        assertEquals(SPEAKER, routeTypeOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(EARPIECE, routeTypeOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        for (wired in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET)) {
            assertEquals("device type $wired", WIRED_HEADSET, routeTypeOf(wired))
        }
        val bluetooth = listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
        )
        for (type in bluetooth) assertEquals("device type $type", BLUETOOTH, routeTypeOf(type))
        assertEquals("a hearing aid", BLUETOOTH, routeTypeOf(AudioDeviceInfo.TYPE_HEARING_AID))
        // Not a route of a call's own: the telephony network, a TV over HDMI.
        assertNull(routeTypeOf(AudioDeviceInfo.TYPE_TELEPHONY))
        assertNull(routeTypeOf(AudioDeviceInfo.TYPE_HDMI))
    }

    // ---- a call ----

    @Test
    fun `a start sets the phone up for a call, in the order Android needs`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)

        session.start(speaker)

        assertEquals(
            listOf("requestFocus", "mode ${AudioManager.MODE_IN_COMMUNICATION}", "select SPEAKER"),
            phone.takeLog(),
        )
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, phone.mode)
        assertEquals(SPEAKER, phone.selected)
        assertTrue(phone.hasFocus)
        assertEquals(AudioFocusAnswer.GRANTED, session.focus)
    }

    @Test
    fun `each requested route is sent where the phone has it`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        val session = AudioSession(phone, timer::later)

        session.start(auto)
        assertEquals(BLUETOOTH, phone.selected)
        session.route(speaker)
        assertEquals(SPEAKER, phone.selected)
        session.route(earpiece)
        assertEquals(EARPIECE, phone.selected)
        session.route(auto)
        assertEquals(BLUETOOTH, phone.selected)
    }

    @Test
    fun `a route that is already where call audio goes is not asked for again`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(auto)
        phone.takeLog()

        // No headset: AUTO is the loudspeaker already.
        session.route(speaker)
        session.route(auto)

        assertEquals(emptyList<String>(), phone.takeLog())
    }

    @Test
    fun `a headset connected or removed during a call moves AUTO`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(auto)
        assertEquals(SPEAKER, phone.selected)

        phone.connect(WIRED_HEADSET)
        assertEquals(WIRED_HEADSET, phone.selected)
        phone.connect(BLUETOOTH)
        assertEquals(BLUETOOTH, phone.selected)
        phone.remove(BLUETOOTH)
        assertEquals(WIRED_HEADSET, phone.selected)
        phone.remove(WIRED_HEADSET)
        assertEquals(SPEAKER, phone.selected)
    }

    @Test
    fun `AUTO chosen during a call follows headsets from then on`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(speaker)
        session.route(auto)

        phone.connect(BLUETOOTH)

        assertEquals(BLUETOOTH, phone.selected)
    }

    @Test
    fun `a headset does not move a call on the loudspeaker`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(speaker)
        phone.takeLog()

        phone.connect(BLUETOOTH)
        phone.remove(BLUETOOTH)

        assertEquals(emptyList<String>(), phone.takeLog())
        assertEquals(SPEAKER, phone.selected)
    }

    @Test
    fun `a call on the earpiece moves to a wired headset and back`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(earpiece)
        assertEquals(EARPIECE, phone.selected)

        phone.connect(WIRED_HEADSET)
        assertEquals(WIRED_HEADSET, phone.selected)
        phone.remove(WIRED_HEADSET)
        assertEquals(EARPIECE, phone.selected)
    }

    // ---- audio focus ----

    @Test
    fun `a call Android refuses the focus runs without it`() {
        val phone = FakeAudioPlatform()
        phone.focusAnswer = AudioFocusAnswer.REFUSED
        val session = AudioSession(phone, timer::later)

        session.start(auto)

        assertEquals("the answer is kept", AudioFocusAnswer.REFUSED, session.focus)
        assertEquals("the phone is set up all the same", AudioManager.MODE_IN_COMMUNICATION, phone.mode)
        assertEquals(SPEAKER, phone.selected)
    }

    // ---- what the session tells of its routes ----

    private val wiredHeadset = AudioOutputRoute.WIRED_HEADSET
    private val bluetooth = AudioOutputRoute.BLUETOOTH

    private fun routes(active: AudioOutputRoute?, vararg available: AudioOutputRoute) = AudioRoutes(active, linkedSetOf(*available))

    @Test
    fun `a start tells the active route and the routes that can be chosen`() {
        val told = Told()
        val reports = told.routes
        AudioSession(FakeAudioPlatform(SPEAKER, EARPIECE), timer::later, told).start(auto)

        assertEquals(listOf(routes(speaker, speaker, earpiece)), reports)
        assertEquals("in the order AUTO prefers them", listOf(speaker, earpiece), reports.single().available.toList())
    }

    @Test
    fun `a headset connected or removed is one report with both changes`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        val told = Told()
        val reports = told.routes
        AudioSession(phone, timer::later, told).start(auto)
        reports.clear()

        phone.connect(BLUETOOTH)
        assertEquals(listOf(routes(bluetooth, bluetooth, speaker, earpiece)), reports)

        reports.clear()
        phone.remove(BLUETOOTH)
        assertEquals(listOf(routes(speaker, speaker, earpiece)), reports)
    }

    @Test
    fun `a headset that does not move the call still changes what can be chosen`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        val told = Told()
        val reports = told.routes
        AudioSession(phone, timer::later, told).start(speaker)
        reports.clear()

        phone.connect(BLUETOOTH)

        assertEquals(listOf(routes(speaker, bluetooth, speaker, earpiece)), reports)
    }

    @Test
    fun `the earpiece cannot be chosen while a wired headset is plugged in`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        val told = Told()
        val reports = told.routes
        AudioSession(phone, timer::later, told).start(earpiece)
        reports.clear()

        phone.connect(WIRED_HEADSET)
        assertEquals(listOf(routes(wiredHeadset, wiredHeadset, speaker)), reports)

        reports.clear()
        phone.remove(WIRED_HEADSET)
        assertEquals(listOf(routes(earpiece, speaker, earpiece)), reports)
    }

    @Test
    fun `a tablet has no earpiece to choose`() {
        val told = Told()
        val reports = told.routes
        AudioSession(FakeAudioPlatform(SPEAKER), timer::later, told).start(earpiece)

        assertEquals(listOf(routes(speaker, speaker)), reports)
    }

    @Test
    fun `nothing is told when nothing changed`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        val told = Told()
        val reports = told.routes
        val session = AudioSession(phone, timer::later, told)
        session.start(auto)
        reports.clear()

        // AUTO is the loudspeaker already, and Android reports its devices again.
        session.route(speaker)
        phone.onRoutesChanged?.invoke()

        assertEquals(emptyList<AudioRoutes>(), reports)
    }

    @Test
    fun `a headset that is passed over can still be chosen, and the next route is the active one`() {
        val phone = phoneWithSlowHeadset()
        val told = Told()
        val reports = told.routes
        AudioSession(phone, timer::later, told).start(auto)
        assertEquals(listOf(routes(bluetooth, bluetooth, speaker, earpiece)), reports)

        reports.clear()
        timer.pass(ROUTE_TIMEOUT_MILLIS)

        assertEquals(listOf(routes(speaker, bluetooth, speaker, earpiece)), reports)
    }

    @Test
    fun `a headset asked for by its type is that headset first, then the other`() {
        val all = setOf(SPEAKER, EARPIECE, WIRED_HEADSET, BLUETOOTH)
        assertEquals(WIRED_HEADSET, routeFor(wiredHeadset, all))
        assertEquals(BLUETOOTH, routeFor(bluetooth, all))
        assertEquals("the other headset before the loudspeaker", BLUETOOTH, routeFor(wiredHeadset, setOf(SPEAKER, EARPIECE, BLUETOOTH)))
        assertEquals(WIRED_HEADSET, routeFor(bluetooth, setOf(SPEAKER, EARPIECE, WIRED_HEADSET)))
        assertEquals("a call that started before the headset was there", SPEAKER, routeFor(bluetooth, setOf(SPEAKER, EARPIECE)))
    }

    @Test
    fun `nothing is told after the end`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        val told = Told()
        val reports = told.routes
        val session = AudioSession(phone, timer::later, told)
        session.start(auto)
        reports.clear()

        session.end()
        phone.connect(BLUETOOTH)

        assertEquals(emptyList<AudioRoutes>(), reports)
    }

    // ---- a route that does not come up ----

    private fun phoneWithSlowHeadset(vararg more: RouteType) =
        FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH, *more).apply { notUp.add(BLUETOOTH) }

    @Test
    fun `a route that carries call audio at once is not looked at again`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        AudioSession(phone, timer::later).start(auto)

        assertEquals(BLUETOOTH, phone.selected)
        assertEquals(0, timer.waiting)
    }

    @Test
    fun `a headset whose voice link does not come up in time gives way to the next route`() {
        val phone = phoneWithSlowHeadset()
        AudioSession(phone, timer::later).start(auto)
        assertEquals(BLUETOOTH, phone.selected)
        phone.takeLog()

        timer.pass(ROUTE_TIMEOUT_MILLIS - 1)
        assertEquals("the link still has time", emptyList<String>(), phone.takeLog())

        timer.pass(1)
        assertEquals(listOf("select $SPEAKER"), phone.takeLog())
        assertEquals("the call goes on", AudioManager.MODE_IN_COMMUNICATION, phone.mode)
        assertEquals(0, timer.waiting)
    }

    @Test
    fun `the next route is the next in the requested order`() {
        val wired = phoneWithSlowHeadset(WIRED_HEADSET)
        AudioSession(wired, timer::later).start(auto)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(WIRED_HEADSET, wired.selected)

        // A tablet asked for the earpiece it does not have: the headset first, then the loudspeaker.
        val tablet = FakeAudioPlatform(SPEAKER, BLUETOOTH).apply { notUp.add(BLUETOOTH) }
        AudioSession(tablet, timer::later).start(earpiece)
        assertEquals(BLUETOOTH, tablet.selected)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(SPEAKER, tablet.selected)
    }

    @Test
    fun `a voice link that comes up in time keeps the call on the headset`() {
        val phone = phoneWithSlowHeadset()
        AudioSession(phone, timer::later).start(auto)
        phone.takeLog()

        timer.pass(1_200)
        phone.notUp.remove(BLUETOOTH)
        timer.pass(ROUTE_TIMEOUT_MILLIS)

        assertEquals(BLUETOOTH, phone.selected)
        assertEquals(emptyList<String>(), phone.takeLog())
    }

    @Test
    fun `a headset that failed is not tried again until it is connected anew`() {
        val phone = phoneWithSlowHeadset()
        AudioSession(phone, timer::later).start(auto)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        phone.takeLog()

        phone.connect(WIRED_HEADSET)
        assertEquals("the failed headset is passed over", listOf("select $WIRED_HEADSET"), phone.takeLog())
        phone.remove(WIRED_HEADSET)
        assertEquals(listOf("select $SPEAKER"), phone.takeLog())

        phone.remove(BLUETOOTH)
        phone.notUp.remove(BLUETOOTH)
        phone.connect(BLUETOOTH)
        assertEquals(listOf("select $BLUETOOTH"), phone.takeLog())
        assertEquals(0, timer.waiting)
    }

    @Test
    fun `asking for another route gives a failed headset a new try, asking for AUTO again does not`() {
        val phone = phoneWithSlowHeadset()
        val session = AudioSession(phone, timer::later)
        session.start(auto)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        phone.takeLog()

        session.route(auto)
        assertEquals("the same request again, which names no route", emptyList<String>(), phone.takeLog())

        session.route(speaker)
        session.route(auto)
        assertEquals(listOf("select $BLUETOOTH"), phone.takeLog())
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals("and it has the same time to come up", listOf("select $SPEAKER"), phone.takeLog())
    }

    @Test
    fun `asking again for the route that failed gives it a new try`() {
        val phone = phoneWithSlowHeadset()
        val told = Told()
        val session = AudioSession(phone, timer::later, told)
        session.start(AudioOutputRoute.BLUETOOTH)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals("the headset's link did not come up", SPEAKER, phone.selected)
        assertTrue("the headset is still a route an app offers", AudioOutputRoute.BLUETOOTH in told.routes.last().available)
        phone.takeLog()

        // The headset is ready now, and the user picks it again.
        phone.notUp.remove(BLUETOOTH)
        session.route(AudioOutputRoute.BLUETOOTH)

        assertEquals(listOf("select $BLUETOOTH"), phone.takeLog())
        assertEquals(AudioOutputRoute.BLUETOOTH, told.routes.last().active)
        assertEquals(0, timer.waiting)

        // One that is still not ready has the same time to come up, and gives way again.
        val slow = phoneWithSlowHeadset()
        val again = AudioSession(slow, timer::later)
        again.start(AudioOutputRoute.BLUETOOTH)
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        slow.takeLog()
        again.route(AudioOutputRoute.BLUETOOTH)
        assertEquals(listOf("select $BLUETOOTH"), slow.takeLog())
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(listOf("select $SPEAKER"), slow.takeLog())
    }

    @Test
    fun `a call that moves on or ends does not wait for the headset anymore`() {
        val moved = phoneWithSlowHeadset()
        val session = AudioSession(moved, timer::later)
        session.start(auto)
        session.route(speaker)
        assertEquals(0, timer.waiting)
        moved.takeLog()
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(emptyList<String>(), moved.takeLog())

        val ended = phoneWithSlowHeadset()
        AudioSession(ended, timer::later).apply {
            start(auto)
            end()
        }
        assertEquals(0, timer.waiting)
        ended.takeLog()
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(emptyList<String>(), ended.takeLog())
    }

    @Test
    fun `a headset removed while its voice link comes up moves the call at once`() {
        val phone = phoneWithSlowHeadset()
        AudioSession(phone, timer::later).start(auto)
        phone.takeLog()

        phone.remove(BLUETOOTH)

        assertEquals(listOf("select $SPEAKER"), phone.takeLog())
        assertEquals(0, timer.waiting)
    }

    // ---- a route that stops carrying call audio ----

    @Test
    fun `a route Android takes call audio off is asked for again`() {
        // A wired headset by USB is unplugged while one on a cable stays: Android lets go of the one it was asked for.
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, WIRED_HEADSET)
        phone.upWhenAsked.add(WIRED_HEADSET)
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)
        phone.takeLog()

        phone.drop(WIRED_HEADSET)

        assertEquals(listOf("select $WIRED_HEADSET"), phone.takeLog())
        assertEquals("it carries call audio at once, so nothing is waited for", 0, timer.waiting)
        assertEquals(wiredHeadset, told.routes.last().active)
    }

    @Test
    fun `a headset whose voice link drops has its time to come back, and then gives way`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)
        phone.takeLog()

        phone.drop(BLUETOOTH)
        assertEquals(listOf("select $BLUETOOTH"), phone.takeLog())
        // Android tells of the link more than once as it goes down. The headset is asked for once.
        phone.onRoutesChanged?.invoke()
        assertEquals(emptyList<String>(), phone.takeLog())

        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals(listOf("select $SPEAKER"), phone.takeLog())
        assertEquals(routes(speaker, bluetooth, speaker, earpiece), told.routes.last())
    }

    @Test
    fun `a voice link that comes back in time keeps the call on the headset`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        AudioSession(phone, timer::later).start(auto)
        phone.drop(BLUETOOTH)
        phone.takeLog()

        timer.pass(2_000)
        phone.notUp.remove(BLUETOOTH)
        phone.onRoutesChanged?.invoke()
        timer.pass(ROUTE_TIMEOUT_MILLIS)

        assertEquals(emptyList<String>(), phone.takeLog())
        assertEquals(BLUETOOTH, phone.selected)
    }

    @Test
    fun `a route is not asked for again while the call does not have the audio focus`() {
        // During a wait the headset's link is the phone call's. After a refusal or a loss for good another app has the audio too.
        val waiting = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        AudioSession(waiting, timer::later).start(auto)
        waiting.focus(AudioFocusChange.LOST_FOR_NOW)
        waiting.takeLog()
        waiting.drop(BLUETOOTH)
        assertEquals("while the call waits", emptyList<String>(), waiting.takeLog())

        val lost = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        AudioSession(lost, timer::later).start(auto)
        lost.focus(AudioFocusChange.LOST)
        lost.takeLog()
        lost.drop(BLUETOOTH)
        assertEquals("after a loss for good", emptyList<String>(), lost.takeLog())

        val refused = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        refused.focusAnswer = AudioFocusAnswer.REFUSED
        AudioSession(refused, timer::later).start(auto)
        refused.takeLog()
        refused.drop(BLUETOOTH)
        assertEquals("after a refusal", emptyList<String>(), refused.takeLog())
        assertEquals(0, timer.waiting)
    }

    @Test
    fun `a headset whose link was lost during a wait is asked for again when the call has the audio`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        phone.upWhenAsked.add(BLUETOOTH)
        AudioSession(phone, timer::later).start(auto)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.drop(BLUETOOTH)
        phone.takeLog()

        phone.focus(AudioFocusChange.GAINED)

        assertEquals("select $BLUETOOTH", phone.takeLog().last())
        assertEquals(0, timer.waiting)
    }

    // ---- waiting for audio focus ----

    @Test
    fun `a call that has the focus does not wait, and says nothing about it`() {
        val told = Told()
        AudioSession(FakeAudioPlatform(), timer::later, told).start(auto)

        assertEquals(emptyList<Boolean>(), told.waiting)
    }

    @Test
    fun `a call waits while another app has the focus for a while, and no longer when it is back`() {
        val phone = FakeAudioPlatform()
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)

        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        assertEquals(listOf(true), told.waiting)

        phone.focus(AudioFocusChange.GAINED)
        assertEquals(listOf(true, false), told.waiting)
    }

    @Test
    fun `a call does not wait for focus that is lost for good`() {
        val phone = FakeAudioPlatform()
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)

        phone.focus(AudioFocusChange.LOST)

        assertEquals(emptyList<Boolean>(), told.waiting)
        assertEquals("and does not ask for it again", 1, phone.takeLog().count { it == "requestFocus" })
    }

    @Test
    fun `focus lost for good while the call waits ends the wait`() {
        val phone = FakeAudioPlatform()
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)

        phone.focus(AudioFocusChange.LOST)

        assertEquals(listOf(true, false), told.waiting)
    }

    @Test
    fun `a call whose request Android answers with later starts waiting, until the focus is granted`() {
        val phone = FakeAudioPlatform()
        phone.focusAnswer = AudioFocusAnswer.DELAYED
        val told = Told()
        val session = AudioSession(phone, timer::later, told)
        session.start(auto)
        assertEquals(listOf(true), told.waiting)
        assertEquals("the answer is kept", AudioFocusAnswer.DELAYED, session.focus)

        phone.focus(AudioFocusChange.GAINED)

        assertEquals(listOf(true, false), told.waiting)
    }

    @Test
    fun `a call whose request Android refuses runs without focus and does not wait`() {
        val phone = FakeAudioPlatform()
        phone.focusAnswer = AudioFocusAnswer.REFUSED
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)

        assertEquals(emptyList<Boolean>(), told.waiting)
        assertEquals(SPEAKER, phone.selected)
    }

    @Test
    fun `the same thing told twice is told on once`() {
        val phone = FakeAudioPlatform()
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)

        phone.focus(AudioFocusChange.GAINED)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.focus(AudioFocusChange.GAINED)
        phone.focus(AudioFocusChange.GAINED)

        assertEquals(listOf(true, false), told.waiting)
    }

    @Test
    fun `a call that ended is told nothing about its focus anymore`() {
        val phone = FakeAudioPlatform()
        val told = Told()
        val session = AudioSession(phone, timer::later, told)
        session.start(auto)
        val listening = phone.onFocusChanged

        session.end()

        assertNull(phone.onFocusChanged)
        listening?.invoke(AudioFocusChange.LOST_FOR_NOW)
        assertEquals(emptyList<Boolean>(), told.waiting)
    }

    // ---- the phone's audio while the call waits for it ----

    @Test
    fun `a call that waits from its start asks nothing of the phone's audio until it has the focus`() {
        val phone = FakeAudioPlatform()
        // Another app has the audio: a phone call, in which the user muted the microphone.
        phone.mode = AudioManager.MODE_IN_CALL
        phone.microphoneMuted = true
        phone.focusAnswer = AudioFocusAnswer.DELAYED
        phone.takeLog()
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)

        assertEquals(listOf("requestFocus"), phone.takeLog())
        assertEquals("the routes the phone has are told, and none is the call's yet", listOf(routes(null, speaker, earpiece)), told.routes)

        // The phone call is over.
        phone.focus(AudioFocusChange.GAINED)

        assertEquals(
            listOf("microphoneMuted false", "mode ${AudioManager.MODE_IN_COMMUNICATION}", "select SPEAKER"),
            phone.takeLog(),
        )
        assertEquals(routes(speaker, speaker, earpiece), told.routes.last())
    }

    @Test
    fun `a call that ends while it waits from its start has changed nothing`() {
        val phone = FakeAudioPlatform()
        phone.mode = AudioManager.MODE_IN_CALL
        phone.microphoneMuted = true
        phone.speakerphoneOn = true
        phone.focusAnswer = AudioFocusAnswer.DELAYED
        phone.takeLog()
        val session = AudioSession(phone, timer::later)

        session.start(auto)
        session.end()

        assertEquals(listOf("requestFocus", "abandonFocus"), phone.takeLog())
    }

    @Test
    fun `a call that loses the focus for good while it waits from its start is set up without it`() {
        val phone = FakeAudioPlatform()
        phone.microphoneMuted = true
        phone.focusAnswer = AudioFocusAnswer.DELAYED
        phone.takeLog()
        AudioSession(phone, timer::later).start(auto)

        phone.focus(AudioFocusChange.LOST)

        assertEquals(listOf("requestFocus", "mode ${AudioManager.MODE_IN_COMMUNICATION}", "select SPEAKER"), phone.takeLog())
        assertTrue("without the focus the mute is not the call's", phone.microphoneMuted)
    }

    @Test
    fun `a call that waits tells of headsets, and moves to one when it has the audio again`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.takeLog()

        phone.connect(BLUETOOTH)

        assertEquals("nothing is asked of the phone", emptyList<String>(), phone.takeLog())
        assertEquals(routes(speaker, bluetooth, speaker, earpiece), told.routes.last())

        phone.focus(AudioFocusChange.GAINED)

        assertEquals(BLUETOOTH, phone.selected)
        assertEquals(bluetooth, told.routes.last().active)
    }

    @Test
    fun `a route asked for during the wait is sent when the call has the audio again`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(speaker)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.takeLog()

        session.route(earpiece)
        assertEquals(emptyList<String>(), phone.takeLog())

        phone.focus(AudioFocusChange.GAINED)
        assertEquals(listOf("mode ${AudioManager.MODE_IN_COMMUNICATION}", "select EARPIECE"), phone.takeLog())
    }

    @Test
    fun `the phone is set up again after the wait, on the route the call was on`() {
        val phone = FakeAudioPlatform()
        AudioSession(phone, timer::later).start(speaker)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        // Whoever had the audio left the phone's microphone muted.
        phone.microphoneMuted = true
        phone.takeLog()

        phone.focus(AudioFocusChange.GAINED)

        assertEquals(
            listOf("microphoneMuted false", "mode ${AudioManager.MODE_IN_COMMUNICATION}", "select SPEAKER"),
            phone.takeLog(),
        )
    }

    @Test
    fun `focus that comes back to a call that did not wait changes nothing`() {
        val phone = FakeAudioPlatform()
        AudioSession(phone, timer::later).start(speaker)
        phone.takeLog()

        // After a loss that only asks other audio to play lower, which a call is not told.
        phone.focus(AudioFocusChange.GAINED)

        assertEquals(emptyList<String>(), phone.takeLog())
    }

    @Test
    fun `a headset that goes away during the wait is not the call's route anymore`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        val told = Told()
        AudioSession(phone, timer::later, told).start(auto)
        assertEquals(bluetooth, told.routes.last().active)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)

        phone.remove(BLUETOOTH)
        assertEquals(routes(null, speaker, earpiece), told.routes.last())

        phone.focus(AudioFocusChange.GAINED)
        assertEquals(routes(speaker, speaker, earpiece), told.routes.last())
    }

    @Test
    fun `the check of a headset's voice link waits with the call`() {
        val phone = phoneWithSlowHeadset()
        AudioSession(phone, timer::later).start(auto)
        assertEquals(1, timer.waiting)

        // A phone call takes the audio, and the headset's link with it.
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        assertEquals(0, timer.waiting)
        phone.takeLog()
        timer.pass(ROUTE_TIMEOUT_MILLIS)
        assertEquals("the headset is not given up on", emptyList<String>(), phone.takeLog())

        phone.focus(AudioFocusChange.GAINED)
        assertEquals("select $BLUETOOTH", phone.takeLog().last())
        assertEquals("and has its time to come up from then", 1, timer.waiting)
    }

    @Test
    fun `a call that ends while another app has the audio leaves the phone's switches as that app has them`() {
        val phone = FakeAudioPlatform()
        phone.microphoneMuted = true
        phone.takeLog()
        val session = AudioSession(phone, timer::later)
        session.start(speaker)
        assertFalse("the call unmuted the microphone", phone.microphoneMuted)
        // The user takes a phone call and puts it on the loudspeaker. The microphone is the phone call's now.
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.speakerphoneOn = true
        phone.takeLog()

        session.end()

        assertEquals(
            "only what is the app's own is taken back",
            listOf("clearSelection", "mode ${AudioManager.MODE_NORMAL}", "abandonFocus"),
            phone.takeLog(),
        )
        assertFalse("the phone call is not muted", phone.microphoneMuted)
        assertTrue("and stays on the loudspeaker", phone.speakerphoneOn)
    }

    @Test
    fun `a call that ends after the wait puts the phone's switches back`() {
        val phone = FakeAudioPlatform()
        phone.microphoneMuted = true
        phone.takeLog()
        val session = AudioSession(phone, timer::later)
        session.start(speaker)
        phone.focus(AudioFocusChange.LOST_FOR_NOW)
        phone.focus(AudioFocusChange.GAINED)
        phone.takeLog()

        session.end()

        assertEquals(
            listOf("clearSelection", "mode ${AudioManager.MODE_NORMAL}", "microphoneMuted true", "speakerphoneOn false", "abandonFocus"),
            phone.takeLog(),
        )
    }

    @Test
    fun `a call without the audio focus leaves the phone's microphone mute as it is`() {
        for (answer in listOf(AudioFocusAnswer.REFUSED, AudioFocusAnswer.DELAYED)) {
            val phone = FakeAudioPlatform()
            // Another app has the audio, a phone call for one, and its user muted it there.
            phone.microphoneMuted = true
            phone.focusAnswer = answer
            phone.takeLog()
            val session = AudioSession(phone, timer::later)

            session.start(auto)
            session.end()

            assertEquals("$answer: the mute is never written", emptyList<String>(), phone.takeLog().filter { it.startsWith("microphoneMuted") })
            assertTrue(phone.microphoneMuted)
        }
    }

    // ---- the end of a call ----

    @Test
    fun `the end puts the phone back as it was`() {
        val phone = FakeAudioPlatform()
        // A phone that is not in its plain state, so that putting back differs from resetting.
        phone.mode = AudioManager.MODE_IN_COMMUNICATION
        phone.microphoneMuted = true
        phone.speakerphoneOn = true
        phone.takeLog()
        val session = AudioSession(phone, timer::later)
        session.start(auto)
        assertFalse("a call needs the microphone", phone.microphoneMuted)
        phone.takeLog()

        session.end()

        assertEquals(
            listOf("clearSelection", "mode ${AudioManager.MODE_IN_COMMUNICATION}", "microphoneMuted true", "speakerphoneOn true", "abandonFocus"),
            phone.takeLog(),
        )
        assertNull(phone.selected)
        assertFalse(phone.hasFocus)
        assertNull(session.focus)
        assertNull("nobody is told about headsets anymore", phone.onRoutesChanged)
    }

    @Test
    fun `a microphone the call did not unmute is not written at its end`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(auto)
        // Muted during the call by whoever has the audio by then: a phone call the user took.
        phone.microphoneMuted = true
        phone.takeLog()

        session.end()

        assertEquals(emptyList<String>(), phone.takeLog().filter { it.startsWith("microphoneMuted") })
        assertTrue("the mute stays as that app set it", phone.microphoneMuted)
    }

    @Test
    fun `a call that started during a phone call ends in the plain mode`() {
        // From its ringing on. A phone call's mode is not an app's to ask for, so the call only takes back its own.
        for (mode in listOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_CALL_SCREENING)) {
            // Refused, where Android cannot promise the focus for later, and granted once the phone call was over.
            for (answer in listOf(AudioFocusAnswer.REFUSED, AudioFocusAnswer.DELAYED)) {
                val phone = FakeAudioPlatform()
                phone.mode = mode
                phone.focusAnswer = answer
                val session = AudioSession(phone, timer::later)
                session.start(auto)
                if (answer == AudioFocusAnswer.DELAYED) phone.focus(AudioFocusChange.GAINED)
                phone.takeLog()

                session.end()

                assertTrue("started in mode $mode, $answer", "mode ${AudioManager.MODE_NORMAL}" in phone.takeLog())
                assertEquals(AudioManager.MODE_NORMAL, phone.mode)
            }
        }
    }

    @Test
    fun `nothing is asked of the phone before the start or after the end`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)

        session.route(speaker)
        session.end()
        assertEquals("before the start", emptyList<String>(), phone.takeLog())

        session.start(auto)
        session.start(speaker)
        assertEquals("a second start changes nothing", SPEAKER, phone.selected)
        assertEquals(1, phone.takeLog().count { it == "requestFocus" })

        session.end()
        phone.takeLog()
        session.end()
        session.route(earpiece)
        phone.connect(BLUETOOTH)
        assertEquals("after the end", emptyList<String>(), phone.takeLog())
    }

    // ---- what Android refuses ----

    @Test
    fun `a route Android does not take gives way to the next one, and the call goes on`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE, BLUETOOTH)
        phone.refused.add(BLUETOOTH)
        val session = AudioSession(phone, timer::later)

        session.start(auto)

        assertEquals(SPEAKER, phone.selected)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, phone.mode)
        // Not asked for over and over: only once it is connected anew, or when the app asks for another route.
        phone.takeLog()
        phone.connect(WIRED_HEADSET)
        assertEquals(listOf("select $WIRED_HEADSET"), phone.takeLog())
        phone.remove(WIRED_HEADSET)
        assertEquals(listOf("select $SPEAKER"), phone.takeLog())
    }

    @Test
    fun `with every route refused the call still runs`() {
        val phone = FakeAudioPlatform(SPEAKER, EARPIECE)
        phone.refused.addAll(listOf(SPEAKER, EARPIECE))
        val told = Told()
        val reports = told.routes
        val session = AudioSession(phone, timer::later, told)

        session.start(auto)

        assertEquals(listOf("select $SPEAKER", "select $EARPIECE"), phone.takeLog().filter { it.startsWith("select") })
        assertNull(phone.selected)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, phone.mode)
        assertEquals(listOf(AudioRoutes(null, linkedSetOf(AudioOutputRoute.SPEAKER, AudioOutputRoute.EARPIECE))), reports)
    }

    @Test
    fun `a step that fails does not stop the ones after it`() {
        val steps = listOf("requestFocus", "microphoneMuted", "mode", "select", "clearSelection", "speakerphoneOn", "abandonFocus")
        // An exception, and an Error: a phone maker's Android that lacks a method fails with one.
        val failures = listOf<(String) -> Throwable>({ IllegalStateException("$it failed") }, { NoSuchMethodError("$it is missing") })
        for (failing in steps) {
            for (failure in failures) {
                // One route, so that a route that fails has no next one to try.
                val phone = FakeAudioPlatform(SPEAKER)
                // Muted before the call, so that a call has every step to make.
                phone.microphoneMuted = true
                phone.takeLog()
                phone.failing.add(failing)
                phone.failure = failure
                val session = AudioSession(phone, timer::later)

                session.start(speaker)
                session.end()

                // The microphone is unmuted with the focus, and muted again where the call unmuted it.
                val unmute = if (failing == "requestFocus") emptyList() else listOf("microphoneMuted")
                val muteAgain = if (failing == "requestFocus" || failing == "microphoneMuted") emptyList() else listOf("microphoneMuted")
                assertEquals(
                    "with $failing failing with ${failure(failing)}, every other step of a call is still made",
                    listOf("requestFocus") + unmute + listOf("mode", "select", "clearSelection", "mode") + muteAgain +
                        listOf("speakerphoneOn", "abandonFocus"),
                    phone.takeLog().map { it.substringBefore(' ') },
                )
            }
        }
    }

    @Test
    fun `a failure nobody foresaw puts the phone back and goes no further`() {
        val phone = FakeAudioPlatform()
        val session = AudioSession(phone, timer::later)
        session.start(speaker)
        phone.takeLog()
        phone.routesUnreadable = true

        // Android tells of a headset on the session's thread. What fails there must not end the thread.
        phone.connect(BLUETOOTH)

        assertEquals(
            listOf("clearSelection", "mode ${AudioManager.MODE_NORMAL}", "speakerphoneOn false", "abandonFocus"),
            phone.takeLog(),
        )
        assertNull("nobody is told about headsets anymore", phone.onRoutesChanged)
        session.route(earpiece)
        session.end()
        assertEquals("the session is over", emptyList<String>(), phone.takeLog())
    }

    @Test
    fun `a failure nobody foresaw at the start or at a route change goes no further either`() {
        val phone = FakeAudioPlatform()
        phone.routesUnreadable = true
        val session = AudioSession(phone, timer::later)

        session.start(speaker)

        assertEquals("the phone is put back", AudioManager.MODE_NORMAL, phone.mode)
        assertFalse(phone.hasFocus)

        val other = FakeAudioPlatform()
        val routed = AudioSession(other, timer::later)
        routed.start(speaker)
        other.routesUnreadable = true
        routed.route(earpiece)
        assertEquals("the phone is put back", AudioManager.MODE_NORMAL, other.mode)
        assertFalse(other.hasFocus)
    }

    @Test
    fun `a focus request that fails counts as refused`() {
        val phone = FakeAudioPlatform()
        phone.failing.add("requestFocus")
        val session = AudioSession(phone, timer::later)

        session.start(auto)

        assertEquals(AudioFocusAnswer.REFUSED, session.focus)
        assertEquals(SPEAKER, phone.selected)
    }
}
