package com.fishaudio.agent.internal.audio.session

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.RequiresApi
import com.fishaudio.agent.audio.AudioOutputRoute
import java.util.EnumSet
import java.util.concurrent.Executor

private const val TAG = "FishAgent"

/**
 * A call's audio session on a phone with Android 12 or later.
 *
 * It works on the audio thread, not on the caller's: Android's audio calls go
 * to another process and some of them wait there. Sending call audio to a
 * Bluetooth headset can take seconds, which the main thread must not spend.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class AndroidAudioSession(context: Context) : CallAudioSession {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    /** Set from [start] to [end]. */
    private var handler: Handler? = null

    /** Used on the audio thread only. */
    private var session: AudioSession? = null

    override fun start(route: AudioOutputRoute) {
        if (handler != null) return
        val handler = AudioThread.handler().also { this.handler = it }
        handler.post {
            session = AudioSession(CommunicationDevicePlatform(audioManager, handler)).also { it.start(route) }
        }
    }

    override fun route(route: AudioOutputRoute) {
        handler?.post { session?.route(route) }
    }

    override fun end() {
        val handler = handler ?: return
        this.handler = null
        handler.post { session?.end() }
    }
}

/**
 * The thread the audio sessions of all calls work on, one after the other.
 *
 * It keeps what is asked of the phone's audio in the order it was asked,
 * from one call to the next too: a call's end returns before the phone is
 * put back, and the call after it must find the phone as that leaves it.
 * With a thread for each call, the next call could read the phone's audio
 * while the one before still had it set up, and put that back at its own end.
 *
 * The thread starts with the first call and stays for the ones after it.
 */
private object AudioThread {
    private var thread: HandlerThread? = null

    @Synchronized
    fun handler(): Handler {
        val running = thread?.takeIf { it.isAlive } ?: HandlerThread("FishAgentAudioSession").also {
            // An audio session lets nothing fail on this thread. Should something else ever do,
            // it ends the thread and is reported in the log, and the next call starts another
            // thread. It never takes the app down.
            it.setUncaughtExceptionHandler { _, error -> Log.e(TAG, "The audio thread failed", error) }
            it.start()
            thread = it
        }
        return Handler(running.looper)
    }
}

/**
 * The phone's audio through Android's communication-device API, which
 * Android 12 brought: the app names the device call audio goes to, and
 * Android does what that device needs, a Bluetooth voice link included.
 *
 * It holds no logic of its own, only translation, since nothing here runs in
 * unit tests.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class CommunicationDevicePlatform(
    private val audioManager: AudioManager,
    /** The audio session's thread. Android calls back on it. */
    private val handler: Handler,
) : AudioPlatform {
    // The request LiveKit's audio handling made for a call, so that other apps
    // see what they saw before the SDK asked for focus itself.
    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAcceptsDelayedFocusGain(true)
        // Android wants a listener with a request that accepts a delayed gain. Changes of focus are not acted on.
        .setOnAudioFocusChangeListener({ }, handler)
        .build()

    private val devicesChanged = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            onRoutesChanged?.invoke()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            onRoutesChanged?.invoke()
        }
    }

    // Android can change which devices take call audio without one being connected or removed.
    private val communicationDeviceChanged = AudioManager.OnCommunicationDeviceChangedListener { onRoutesChanged?.invoke() }
    private val onThread = Executor { command -> handler.post(command) }

    override var mode: Int
        get() = audioManager.mode
        set(value) {
            audioManager.mode = value
        }

    override var microphoneMuted: Boolean
        get() = audioManager.isMicrophoneMute
        set(value) {
            audioManager.isMicrophoneMute = value
        }

    // Deprecated for choosing a route, which select() does. It still tells, and puts back,
    // a loudspeaker the app asked for with it before the call.
    @Suppress("DEPRECATION")
    override var speakerphoneOn: Boolean
        get() = audioManager.isSpeakerphoneOn
        set(value) {
            audioManager.isSpeakerphoneOn = value
        }

    override fun requestFocus(): AudioFocusAnswer = when (audioManager.requestAudioFocus(focusRequest)) {
        AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> AudioFocusAnswer.GRANTED
        AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> AudioFocusAnswer.DELAYED
        else -> AudioFocusAnswer.REFUSED
    }

    override fun abandonFocus() {
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    override fun availableRoutes(): Set<RouteType> =
        audioManager.availableCommunicationDevices.mapNotNullTo(EnumSet.noneOf(RouteType::class.java)) { routeTypeOf(it.type) }

    override fun select(route: RouteType): Boolean {
        val device = audioManager.availableCommunicationDevices.firstOrNull { routeTypeOf(it.type) == route } ?: return false
        return audioManager.setCommunicationDevice(device)
    }

    override fun clearSelection() = audioManager.clearCommunicationDevice()

    override var onRoutesChanged: (() -> Unit)? = null
        set(value) {
            val watched = field != null
            field = value
            if (value != null && !watched) {
                audioManager.registerAudioDeviceCallback(devicesChanged, handler)
                audioManager.addOnCommunicationDeviceChangedListener(onThread, communicationDeviceChanged)
            } else if (value == null && watched) {
                audioManager.unregisterAudioDeviceCallback(devicesChanged)
                audioManager.removeOnCommunicationDeviceChangedListener(communicationDeviceChanged)
            }
        }
}

/**
 * The route type of a device, by its `AudioDeviceInfo.TYPE_` value. `null`
 * for a device a call is not routed to by its type, a hearing aid or a dock
 * for example: Android may still play the call there by itself.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal fun routeTypeOf(deviceType: Int): RouteType? = when (deviceType) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteType.SPEAKER
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteType.EARPIECE
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    -> RouteType.WIRED_HEADSET
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    -> RouteType.BLUETOOTH
    else -> null
}
