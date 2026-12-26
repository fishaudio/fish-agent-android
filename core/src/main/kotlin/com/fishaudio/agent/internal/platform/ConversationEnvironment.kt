package com.fishaudio.agent.internal.platform

import android.content.Context
import android.os.Build
import android.util.Log
import com.fishaudio.agent.CallNotification
import com.fishaudio.agent.FishAgentPermissions
import com.fishaudio.agent.FishAgentSdk
import com.fishaudio.agent.FishCallService
import com.fishaudio.agent.internal.audio.session.AndroidAudioSession
import com.fishaudio.agent.internal.audio.session.CallAudioSession
import com.fishaudio.agent.internal.session.SessionTokenResolver
import com.fishaudio.agent.internal.transport.TransportRegistry
import com.fishaudio.agent.internal.util.UrlConnectionHttpClient
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private const val TAG = "FishAgent"

/**
 * Everything `Conversation` needs from the device. Tests replace it; the app
 * gets [AndroidEnvironment].
 */
internal interface ConversationEnvironment {
    /**
     * The conversation's own scope: single-threaded (the main dispatcher),
     * with a supervisor job. In the app, a failure in work launched on it is
     * logged and goes no further; tests let it fail the test.
     */
    val scope: CoroutineScope
    val tokens: SessionTokenResolver

    /** Where a call's transport comes from, by the name its session token gives. */
    val transportRegistry: TransportRegistry
    fun hasMicrophonePermission(): Boolean

    /**
     * A fresh audio session for one call, where the SDK has its own: Android
     * 12 and later. `null` on older versions, where the transport's technology
     * still sets up the phone's audio for a call.
     */
    fun audioSession(): CallAudioSession?

    /** Returns false when the service could not be started; the call goes on without it. */
    fun startCallService(notification: CallNotification): Boolean
    fun stopCallService()
}

internal class AndroidEnvironment(context: Context) : ConversationEnvironment {
    private val context = context.applicationContext

    // Nothing the SDK does on its own may take the app down: a background
    // failure that slipped through is a bug in the SDK, reported in the log.
    override val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, error -> Log.e(TAG, "Background work of a call failed", error) },
    )

    override val transportRegistry = TransportRegistry.builtIn(this.context, scope, System::currentTimeMillis)

    override val tokens = SessionTokenResolver(
        http = UrlConnectionHttpClient(),
        now = ::networkTimeOrClock,
        clientTimezone = { TimeZone.getDefault().id },
        sdkHeader = "agent-android/${FishAgentSdk.VERSION}",
        transports = transportRegistry,
    )

    override fun hasMicrophonePermission(): Boolean = FishAgentPermissions.hasMicrophonePermission(context)

    override fun audioSession(): CallAudioSession? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) AndroidAudioSession(context) else null

    override fun startCallService(notification: CallNotification): Boolean = FishCallService.start(context, notification)

    override fun stopCallService() = FishCallService.stop(context)
}

/**
 * One call per process. The call service and the audio session are
 * process-wide: two calls at once would stop each other's service and reset
 * each other's audio.
 */
internal object CallSlot {
    private val owner = AtomicReference<Any?>(null)

    /** True when [candidate] holds the slot afterwards (it was free, or already theirs). */
    fun claim(candidate: Any): Boolean = owner.compareAndSet(null, candidate) || owner.get() === candidate

    fun release(candidate: Any) {
        owner.compareAndSet(candidate, null)
    }

    /** For tests: the slot is process-wide and would otherwise leak from one test into the next. */
    internal fun clearForTests() = owner.set(null)
}
