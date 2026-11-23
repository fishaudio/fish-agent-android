package com.fishaudio.agent

import android.Manifest
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The call service against the real system, which decides whether it may run in the foreground. */
@RunWith(AndroidJUnit4::class)
class CallServiceTest {
    @get:Rule
    val microphone: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private lateinit var screen: ActivityScenario<ForegroundActivity>

    @Before
    fun bringTheAppToTheForeground() {
        screen = ActivityScenario.launch(ForegroundActivity::class.java)
    }

    @After
    fun stopEverything() {
        stopCallService(targetContext)
        awaitNoCallService()
        screen.close()
    }

    @Test
    fun theServiceRunsInTheForegroundAndStops() {
        assertTrue(FishAgentPermissions.hasMicrophonePermission(targetContext))
        assertTrue(startCallService(targetContext))
        awaitCondition("the call service to enter the foreground") { runningCallService()?.foreground == true }

        stopCallService(targetContext)
        awaitNoCallService()
    }

    /** The first call's stop is still on its way when the second call starts. It must not take that call's service. */
    @Test
    fun aCallRightAfterAHangupKeepsItsService() {
        assertTrue(startCallService(targetContext))
        awaitCondition("the call service to enter the foreground") { runningCallService()?.foreground == true }

        // On the main thread, as a Conversation does it, so that nothing is handled in between.
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            stopCallService(targetContext)
            assertTrue(startCallService(targetContext))
        }
        Thread.sleep(3_000)
        assertTrue("The second call has no foreground service", runningCallService()?.foreground == true)
    }

    @Test
    fun theServiceRunsAgainForASecondCall() {
        repeat(2) { call ->
            assertTrue(startCallService(targetContext))
            awaitCondition("the call service to enter the foreground, call ${call + 1}") {
                runningCallService()?.foreground == true
            }
            stopCallService(targetContext)
            awaitNoCallService()
        }
    }
}
