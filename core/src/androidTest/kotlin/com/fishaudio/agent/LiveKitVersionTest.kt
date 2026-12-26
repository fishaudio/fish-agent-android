package com.fishaudio.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tests can be built with another LiveKit than the one the SDK is
 * compiled against (`-PlivekitRuntimeVersion=…`), to run the SDK the way an
 * app with a newer LiveKit would.
 */
@RunWith(AndroidJUnit4::class)
class LiveKitVersionTest {
    /**
     * If the build's setting stopped reaching the test APK, the other tests
     * would pass with the LiveKit the SDK was compiled against and say
     * nothing about the one that was asked for.
     */
    @Test
    fun theLiveKitInTheTestApkIsTheOneTheBuildAskedFor() {
        // Gradle passes it. A run started by hand, with `am instrument`, has no word on it.
        val asked = InstrumentationRegistry.getArguments().getString("fishAgent.livekit")
        assumeNotNull(asked)
        // Read when the test runs: the compiler would copy the version it compiled against.
        val inTheApk = Class.forName("io.livekit.android.BuildConfig").getField("VERSION_NAME").get(null)
        assertEquals(asked, inTheApk)
    }
}
