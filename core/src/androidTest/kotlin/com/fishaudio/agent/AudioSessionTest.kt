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
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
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

    @Before
    fun setUp() {
        // An app on the screen: Android gives the audio mode to no other.
        screen = ActivityScenario.launch(ForegroundActivity::class.java)
        speakerphoneBeforeTheTest = speakerphone
    }

    @After
    fun tearDown() {
        try {
            session?.end()
            // An end returns before the phone is put back. The next test reads the phone's audio as it starts.
            awaitCondition("the phone to leave communication mode") { audioManager.mode != AudioManager.MODE_IN_COMMUNICATION }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) speakerphone = speakerphoneBeforeTheTest
        } finally {
            screen.close()
        }
    }

    /** What Android says it can play on, for a failed check to show. */
    private fun outputs(): String =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(prefix = "output device types ") { it.type.toString() }

    // ---- every version: the routes a call tells ----

    @Test
    fun aCallTellsWhereItPlaysAndMovesBetweenTheLoudspeakerAndTheEarpiece() {
        val told = CopyOnWriteArrayList<AudioRoutes>()
        val started = AndroidAudioSession(targetContext).also { session = it }

        started.start(AudioOutputRoute.SPEAKER, told::add)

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

        started.start(AudioOutputRoute.SPEAKER) {}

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

        started.start(AudioOutputRoute.EARPIECE) {}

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
        started.start(AudioOutputRoute.EARPIECE) {}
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

        started.start(AudioOutputRoute.SPEAKER) {}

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
        first.start(AudioOutputRoute.SPEAKER) {}
        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }

        // The end returns before the phone is put back, and the next call starts at once.
        first.end()
        val second = AndroidAudioSession(targetContext).also { session = it }
        second.start(AudioOutputRoute.SPEAKER) {}
        second.end()

        // Not the communication mode and the loudspeaker of the first call, which the second would have read had it not waited.
        awaitCondition("the audio mode from before both calls") { audioManager.mode == modeBefore }
        awaitCondition("the speakerphone switch as before both calls, with ${outputs()}") { speakerphone == speakerphoneBefore }
    }
}
