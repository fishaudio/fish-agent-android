package com.fishaudio.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fishaudio.agent.internal.platform.networkTimeOrClock
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The time a session token's deadline is judged by can be read on every Android version the SDK runs on. */
@RunWith(AndroidJUnit4::class)
class NetworkTimeTest {
    @Test
    fun theTimeIsReadWithOrWithoutTheNetwork() {
        // The network's time and the device's clock agree on a test device, give or take.
        val apart = abs(networkTimeOrClock() - System.currentTimeMillis())
        assertTrue("$apart ms from the device's clock", apart < 24 * 60 * 60 * 1000L)
    }
}
