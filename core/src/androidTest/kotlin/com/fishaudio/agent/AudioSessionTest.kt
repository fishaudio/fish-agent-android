package com.fishaudio.agent

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.fishaudio.agent.audio.AudioOutputRoute
import com.fishaudio.agent.internal.audio.session.AndroidAudioSession
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The SDK's own audio session against the real Android, where it has one:
 * what a call asks of the phone's audio, and that it is put back.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class AudioSessionTest {
    private val audioManager = targetContext.getSystemService(AudioManager::class.java)
    private lateinit var screen: ActivityScenario<ForegroundActivity>
    private var session: AndroidAudioSession? = null

    @Before
    fun setUp() {
        // An app on the screen: Android gives the audio mode to no other.
        screen = ActivityScenario.launch(ForegroundActivity::class.java)
    }

    @After
    fun tearDown() {
        try {
            session?.end()
            // An end returns before the phone is put back. The next test reads the phone's audio as it starts.
            awaitCondition("the phone to leave communication mode") { audioManager.mode != AudioManager.MODE_IN_COMMUNICATION }
        } finally {
            screen.close()
        }
    }

    @Test
    fun aCallOnTheLoudspeakerSetsThePhoneUpAndPutsItBack() {
        val modeBefore = audioManager.mode
        val started = AndroidAudioSession(targetContext).also { session = it }

        started.start(AudioOutputRoute.SPEAKER)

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

    @Test
    fun aCallThatFollowsAnotherAtOnceLeavesThePhoneAsItWasBeforeBoth() {
        val modeBefore = audioManager.mode
        val first = AndroidAudioSession(targetContext).also { session = it }
        first.start(AudioOutputRoute.SPEAKER)
        awaitCondition("communication mode") { audioManager.mode == AudioManager.MODE_IN_COMMUNICATION }

        // The end returns before the phone is put back, and the next call starts at once.
        first.end()
        val second = AndroidAudioSession(targetContext).also { session = it }
        second.start(AudioOutputRoute.SPEAKER)
        awaitCondition("the second call's audio on the loudspeaker") {
            audioManager.mode == AudioManager.MODE_IN_COMMUNICATION &&
                audioManager.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        second.end()

        // Not the communication mode of the first call, which the second would have read had it not waited.
        awaitCondition("the audio mode from before both calls") { audioManager.mode == modeBefore }
        @Suppress("DEPRECATION")
        awaitCondition("the loudspeaker to be given back") { !audioManager.isSpeakerphoneOn }
    }
}
