package com.fishaudio.agent.internal.platform

import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.time.DateTimeException

/**
 * The time as Android last had it from the network, where it keeps that
 * (Android 13 and later), and the phone's clock otherwise, in epoch ms. The
 * phone's clock can be set to anything; a session token's deadline is judged
 * by this instead.
 */
internal fun networkTimeOrClock(): Long =
    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) NetworkTime.millisOrNull() else null)
        ?: System.currentTimeMillis()

/** Apart, so that older Android versions never load what they do not have. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object NetworkTime {
    fun millisOrNull(): Long? = try {
        SystemClock.currentNetworkTimeClock().millis()
    } catch (_: DateTimeException) {
        // The phone has not had the time from the network yet.
        null
    }
}
