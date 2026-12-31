package com.fishaudio.agent

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.session.AndroidAudioSession
import com.fishaudio.agent.internal.audio.session.AudioRoutes
import com.fishaudio.agent.internal.audio.session.AudioSessionListener
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A call's audio session against the real Android: what a call asks of the
 * phone's audio, and that it is put back.
 */
@RunWith(AndroidJUnit4::class)
class AudioSessionTest {
    private val audioManager = targetContext.getSystemService(AudioManager::class.java)
    private lateinit var screen: ActivityScenario<ForegroundActivity>
    private var session: AndroidAudioSession? = null

    @Suppress("DEPRECATION")
    private var speakerphone: Boolean
        get() = audioManager.isSpeakerphoneOn
        set(value) {
            audioManager.isSpeakerphoneOn = value
        }
    private var speakerphoneBeforeTheTest = false
    private var microphoneMutedBeforeTheTest = false

    @Before
    fun setUp() {
        // An app on the screen: Android gives the audio mode to no other.
        screen = ActivityScenario.launch(ForegroundActivity::class.java)
        speakerphoneBeforeTheTest = speakerphone
        microphoneMutedBeforeTheTest = audioManager.isMicrophoneMute
    }

    @After
    fun tearDown() {
        try {
            session?.end()
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(otherPlayer)
            // An end returns before the phone is put back. The next test reads the phone's audio as it starts.
            awaitCondition("the phone to leave communication mode") { audioManager.mode != AudioManager.MODE_IN_COMMUNICATION }
            // The call puts its switches back right after the mode. Then the test puts back what it changed.
            Thread.sleep(500)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) speakerphone = speakerphoneBeforeTheTest
            audioManager.isMicrophoneMute = microphoneMutedBeforeTheTest
        } finally {
            screen.close()
        }
    }

    /** What Android says it can play on, for a failed check to show. */
    private fun outputs(): String =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(prefix = "output device types ") { it.type.toString() }

    /** What the audio session told, kept for the test's thread to read. */
    private class Heard : AudioSessionListener {
        val routes = CopyOnWriteArrayList<AudioRoutes>()
        val waiting = CopyOnWriteArrayList<Boolean>()

        override fun onRoutes(routes: AudioRoutes) {
            this.routes.add(routes)
        }

        override fun onWaitingForFocus(waiting: Boolean) {
            this.waiting.add(waiting)
        }
    }

    // ---- every version: audio focus ----

    /** Another player in this app, which Android treats as it would another app's. */
    private val otherPlayer = AudioManager.OnAudioFocusChangeListener { }

    @Suppress("DEPRECATION")
    private fun otherPlayerTakesTheAudio(hint: Int) {
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            audioManager.requestAudioFocus(otherPlayer, AudioManager.STREAM_MUSIC, hint),
        )
    }

    @Test
    fun aCallWaitsWhileAnotherPlayerHasTheAudioForAWhile() {
        val heard = Heard()
        val started = AndroidAudioSession(targetContext).also { session = it }
        started.start(AudioOutputRoute.SPEAKER, heard)
        awaitCondition("the call's routes") { heard.routes.isNotEmpty() }
        assertEquals("a call that got the focus does not wait", emptyList<Boolean>(), heard.waiting.toList())

        otherPlayerTakesTheAudio(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        awaitCondition("the call to wait for the audio") { heard.waiting.toList() == listOf(true) }

        @Suppress("DEPRECATION")
        audioManager.abandonAudioFocus(otherPlayer)
        awaitCondition("the call to have the audio again") { heard.waiting.toList() == listOf(true, false) }
    }

    @Test
    fun aCallDoesNotWaitForAudioThatIsTakenForGood() {
        val heard = Heard()
        val started = AndroidAudioSession(targetContext).also { session = it }
        started.start(AudioOutputRoute.SPEAKER, heard)
        awaitCondition("the call's routes") { heard.routes.isNotEmpty() }

        otherPlayerTakesTheAudio(AudioManager.AUDIOFOCUS_GAIN)
        // Android tells the call of its loss on the session's thread. Nothing follows that could be waited for.
        Thread.sleep(1_000)

        assertEquals(emptyList<Boolean>(), heard.waiting.toList())
        assertEquals("the call goes on", AudioManager.MODE_IN_COMMUNICATION, audioManager.mode)
    }

    @Test
    fun aCallThatEndsWhileAnotherPlayerHasTheAudioDoesNotMuteThePhonesMicrophoneAgain() {
        // Muted for the whole phone before the call, so that the call is what unmutes it.
        audioManager.isMicrophoneMute = true
        Thread.sleep(500)
        assumeTrue("this device lets an app mute the phone's microphone", audioManager.isMicrophoneMute)
        val heard = Heard()
        val started = AndroidAudioSession(targetContext).also { session = it }
        started.start(AudioOutputRoute.SPEAKER, heard)
        awaitCondition("the call to unmute the phone's microphone") { !audioManager.isMicrophoneMute }

        // From here on the microphone is the other player's, as it is a phone call's.
        otherPlayerTakesTheAudio(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        awaitCondition("the call to wait for the audio") { heard.waiting.toList() == listOf(true) }
        started.end()

        awaitCondition("the phone to leave communication mode") { audioManager.mode != AudioManager.MODE_IN_COMMUNICATION }
        // The mute is put back right after the mode, where it is put back at all.
        Thread.sleep(1_000)
        assertFalse("the microphone stays as the other player has it", audioManager.isMicrophoneMute)
    }

    @Test
    fun aCallThatEndsWithTheAudioMutesThePhonesMicrophoneAgainWhereItUnmutedIt() {
        audioManager.isMicrophoneMute = true
        Thread.sleep(500)
        assumeTrue("this device lets an app mute the phone's microphone", audioManager.isMicrophoneMute)
        val started = AndroidAudioSession(targetContext).also { session = it }
        started.start(AudioOutputRoute.SPEAKER, Heard())
        awaitCondition("the call to unmute the phone's microphone") { !audioManager.isMicrophoneMute }

        started.end()

        awaitCondition("the phone's microphone muted as before the call") { audioManager.isMicrophoneMute }
    }

    // ---- every version: the routes a call tells ----

    @Test
    fun aCallTellsWhereItPlaysAndMovesBetweenTheLoudspeakerAndTheEarpiece() {
        val heard = Heard()
        val told = heard.routes
        val started = AndroidAudioSession(targetContext).also { session = it }

        started.start(AudioOutputRoute.SPEAKER, heard)

        awaitCondition("the loudspeaker as the active route, with ${outputs()}") { told.lastOrNull()?.active == AudioOutputRoute.SPEAKER }
        val available = told.last().available.toList()
        if (AudioOutputRoute.EARPIECE in available) {
            assertEquals("the emulator has no headset", listOf(AudioOutputRoute.SPEAKER, AudioOutputRoute.EARPIECE), available)

            started.route(AudioOutputRoute.EARPIECE)
            awaitCondition("the earpiece as the active route, after $told") { told.lastOrNull()?.active == AudioOutputRoute.EARPIECE }

            started.route(AudioOutputRoute.AUTO)
            awaitCondition("the loudspeaker again for AUTO, after $told") { told.lastOrNull()?.active == AudioOutputRoute.SPEAKER }
            assertEquals("one report for each change", 3, told.size)
        } else {
            // A device without an earpiece, as the Android 16 emulator is to Android: asked for one, the call stays where it is.
            assertEquals(listOf(AudioOutputRoute.SPEAKER), available)

            started.route(AudioOutputRoute.EARPIECE)
            started.route(AudioOutputRoute.AUTO)
            awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }
            Thread.sleep(500)
            assertEquals("nothing more to tell", 1, told.size)
        }
    }

    // ---- Android 7 to 11: the speakerphone switch ----

    @Test
    @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.R)
    fun beforeAndroid12ACallOnTheLoudspeakerTurnsTheSpeakerphoneOnAndPutsItBack() {
        // Off before the call, so that the call is what turns it on.
        speakerphone = false
        awaitCondition("the speakerphone off before the call") { !speakerphone }
        val modeBefore = audioManager.mode
        val started = AndroidAudioSession(targetContext).also { session = it }

        started.start(AudioOutputRoute.SPEAKER, Heard())

        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }
        awaitCondition("the speakerphone on, with ${outputs()}") { speakerphone }

        started.end()

        awaitCondition("the audio mode from before the call") { audioManager.mode == modeBefore }
        awaitCondition("the speakerphone off again") { !speakerphone }
    }

    @Test
    @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.R)
    fun beforeAndroid12ACallOnTheEarpieceTurnsTheSpeakerphoneOffAndPutsItBack() {
        // On before the call, so that the call is what turns it off.
        speakerphone = true
        awaitCondition("the speakerphone on before the call") { speakerphone }
        val started = AndroidAudioSession(targetContext).also { session = it }

        started.start(AudioOutputRoute.EARPIECE, Heard())

        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }
        awaitCondition("the speakerphone off, with ${outputs()}") { !speakerphone }

        started.end()

        awaitCondition("the speakerphone on again") { speakerphone }
    }

    @Test
    @SdkSuppress(maxSdkVersion = Build.VERSION_CODES.R)
    fun beforeAndroid12ARouteChosenDuringTheCallMovesTheSwitch() {
        speakerphone = false
        val started = AndroidAudioSession(targetContext).also { session = it }
        started.start(AudioOutputRoute.EARPIECE, Heard())
        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }

        started.route(AudioOutputRoute.SPEAKER)
        awaitCondition("the speakerphone on") { speakerphone }

        started.route(AudioOutputRoute.EARPIECE)
        awaitCondition("the speakerphone off, with ${outputs()}") { !speakerphone }
    }

    // ---- Android 12 and later: the communication device ----

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    fun aCallOnTheLoudspeakerSetsThePhoneUpAndPutsItBack() {
        val modeBefore = audioManager.mode
        val started = AndroidAudioSession(targetContext).also { session = it }

        started.start(AudioOutputRoute.SPEAKER, Heard())

        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }
        awaitCondition("call audio on the loudspeaker") {
            audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }

        started.end()

        awaitCondition("the audio mode from before the call") { audioManager.mode == modeBefore }
        // Asked for by nobody anymore: Android chooses where call audio goes again.
        @Suppress("DEPRECATION")
        awaitCondition("the loudspeaker to be given back") { !audioManager.isSpeakerphoneOn }
    }

    // ---- every version ----

    @Test
    fun aCallThatFollowsAnotherAtOnceLeavesThePhoneAsItWasBeforeBoth() {
        val modeBefore = audioManager.mode
        val speakerphoneBefore = speakerphone
        val first = AndroidAudioSession(targetContext).also { session = it }
        first.start(AudioOutputRoute.SPEAKER, Heard())
        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }

        // The end returns before the phone is put back, and the next call starts at once.
        first.end()
        val second = AndroidAudioSession(targetContext).also { session = it }
        second.start(AudioOutputRoute.SPEAKER, Heard())
        second.end()

        // Not the communication mode and the loudspeaker of the first call, which the second would have read had it not waited.
        awaitCondition("the audio mode from before both calls") { audioManager.mode == modeBefore }
        awaitCondition("the speakerphone switch as before both calls, with ${outputs()}") { speakerphone == speakerphoneBefore }
    }
}
