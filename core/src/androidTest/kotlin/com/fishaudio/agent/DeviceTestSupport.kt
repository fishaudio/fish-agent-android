package com.fishaudio.agent

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry

/** The call service as apps see it in their merged manifest. */
internal const val CALL_SERVICE_CLASS = "com.fishaudio.agent.FishCallService"

internal fun startCallService(context: Context): Boolean =
    FishCallService.start(context, CallNotification { title = "Device test" })

internal fun stopCallService(context: Context) = FishCallService.stop(context)

/** An empty screen. The microphone service may only start while the app is in the foreground. */
class ForegroundActivity : Activity()

internal val targetContext: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

/** The call service of this process as Android reports it, or null when it is not running. */
@Suppress("DEPRECATION") // Still answers for the caller's own services, which is all this needs.
internal fun runningCallService(): ActivityManager.RunningServiceInfo? =
    targetContext.getSystemService(ActivityManager::class.java)
        .getRunningServices(Int.MAX_VALUE)
        .firstOrNull { it.service.className == CALL_SERVICE_CLASS }

internal fun awaitCondition(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (!condition()) {
        if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Timed out after $timeoutMs ms waiting for $what")
        Thread.sleep(100)
    }
}

/** The service is gone and stays gone. A stop can land before the start it follows. */
internal fun awaitNoCallService() {
    awaitCondition("the call service to stop") { runningCallService() == null }
    Thread.sleep(1_500)
    check(runningCallService() == null) { "The call service came back after it had stopped" }
}
