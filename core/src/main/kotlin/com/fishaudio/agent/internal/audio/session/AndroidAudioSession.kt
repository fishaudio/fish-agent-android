package com.fishaudio.agent.internal.audio.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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
 * A call's audio session on a phone.
 *
 * It works on the audio thread, not on the caller's: Android's audio calls go
 * to another process and some of them wait there. Sending call audio to a
 * Bluetooth headset can take seconds, which the main thread must not spend.
 */
internal class AndroidAudioSession(private val context: Context) : CallAudioSession {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    /** Set from [start] to [end]. */
    private var handler: Handler? = null

    /** Used on the audio thread only. */
    private var session: AudioSession? = null

    override fun start(route: AudioOutputRoute, listener: AudioSessionListener) {
        if (handler != null) return
        val handler = AudioThread.handler().also { this.handler = it }
        handler.post {
            val platform = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                CommunicationDevicePlatform(audioManager, handler)
            } else {
                SwitchesPlatform(context, audioManager, handler)
            }
            session = AudioSession(platform, handler::later, listener).also { it.start(route) }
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

/** Runs [task] on the handler's thread once [delayMillis] have passed, unless what this returns is called first. */
private fun Handler.later(delayMillis: Long, task: () -> Unit): () -> Unit {
    val run = Runnable(task)
    postDelayed(run, delayMillis)
    return { removeCallbacks(run) }
}

/**
 * What a call does to the phone's audio the same way on every Android
 * version: the mode, the two switches it puts back, audio focus, and the
 * watch on devices that come and go. How call audio is sent to a route is
 * what the versions differ in.
 *
 * Neither this nor what extends it holds logic of its own, only
 * translation, since nothing here runs in unit tests.
 */
internal abstract class AudioManagerPlatform(
    protected val audioManager: AudioManager,
    /** The audio session's thread. Android calls back on it. */
    protected val handler: Handler,
) : AudioPlatform {
    // Android 7 calls this on the main thread, whatever thread asked for the focus.
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        val told = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> AudioFocusChange.GAINED
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusChange.LOST_FOR_NOW
            AudioManager.AUDIOFOCUS_LOSS -> AudioFocusChange.LOST
            // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: a call does not play lower.
            else -> null
        }
        if (told != null) handler.post { onFocusChanged?.invoke(told) }
    }

    override var onFocusChanged: ((AudioFocusChange) -> Unit)? = null

    /** Android 8 brought the request as an object. `null` before. */
    private val focusRequest: AudioFocusRequest? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) voiceCallFocusRequest(focusListener, handler) else null

    private val devicesChanged = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            onRoutesChanged?.invoke()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            onRoutesChanged?.invoke()
        }
    }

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

    // Deprecated from Android 12 on for choosing a route. It still tells, and puts back,
    // a loudspeaker the app asked for with it before the call.
    @Suppress("DEPRECATION")
    override var speakerphoneOn: Boolean
        get() = audioManager.isSpeakerphoneOn
        set(value) {
            audioManager.isSpeakerphoneOn = value
        }

    // The request LiveKit's audio handling made for a call, so that other apps
    // see what they saw before the SDK asked for focus itself.
    @Suppress("DEPRECATION")
    override fun requestFocus(): AudioFocusAnswer {
        val answer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioManager.requestAudioFocus(checkNotNull(focusRequest))
        } else {
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN)
        }
        return when (answer) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> AudioFocusAnswer.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> AudioFocusAnswer.DELAYED
            else -> AudioFocusAnswer.REFUSED
        }
    }

    @Suppress("DEPRECATION")
    override fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioManager.abandonAudioFocusRequest(checkNotNull(focusRequest))
        } else {
            audioManager.abandonAudioFocus(focusListener)
        }
    }

    override var onRoutesChanged: (() -> Unit)? = null
        set(value) {
            val watched = field != null
            field = value
            if (value != null && !watched) {
                audioManager.registerAudioDeviceCallback(devicesChanged, handler)
                watch(true)
            } else if (value == null && watched) {
                audioManager.unregisterAudioDeviceCallback(devicesChanged)
                watch(false)
            }
        }

    /** Starts and stops what a version watches besides devices that come and go. */
    protected abstract fun watch(on: Boolean)
}

@RequiresApi(Build.VERSION_CODES.O)
private fun voiceCallFocusRequest(listener: AudioManager.OnAudioFocusChangeListener, handler: Handler): AudioFocusRequest =
    AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setAcceptsDelayedFocusGain(true)
        // Android wants a listener with a request that accepts a delayed gain.
        .setOnAudioFocusChangeListener(listener, handler)
        .build()

/**
 * Routing through Android's communication-device API, which Android 12
 * brought: the app names the device call audio goes to, and Android does
 * what that device needs, a Bluetooth voice link included.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class CommunicationDevicePlatform(audioManager: AudioManager, handler: Handler) : AudioManagerPlatform(audioManager, handler) {
    // Android can change which devices take call audio without one being connected or removed.
    private val communicationDeviceChanged = AudioManager.OnCommunicationDeviceChangedListener { onRoutesChanged?.invoke() }
    private val onThread = Executor { command -> handler.post(command) }

    override fun availableRoutes(): Set<RouteType> =
        audioManager.availableCommunicationDevices.mapNotNullTo(EnumSet.noneOf(RouteType::class.java)) { routeTypeOf(it.type) }

    /** The device Android was last asked to play the call on, by its id. `null` when none is asked for. */
    private var named: Int? = null

    override fun select(route: RouteType): Boolean {
        val device = audioManager.availableCommunicationDevices.firstOrNull { routeTypeOf(it.type) == route } ?: return false
        val taken = audioManager.setCommunicationDevice(device)
        if (taken) named = device.id
        return taken
    }

    // Android brings the device up, and plays the call elsewhere by itself while it cannot. It lets go
    // of the request when that device is gone, also when another of its type is still there.
    override fun isActive(route: RouteType): Boolean {
        val named = named ?: return true
        return audioManager.availableCommunicationDevices.any { it.id == named }
    }

    override fun clearSelection() {
        named = null
        audioManager.clearCommunicationDevice()
    }

    override fun watch(on: Boolean) {
        if (on) {
            audioManager.addOnCommunicationDeviceChangedListener(onThread, communicationDeviceChanged)
        } else {
            audioManager.removeOnCommunicationDeviceChangedListener(communicationDeviceChanged)
        }
    }
}

/**
 * Routing on Android 7 to 11, with the two switches these versions have
 * ([SwitchedRoutes]).
 */
internal class SwitchesPlatform(
    private val context: Context,
    audioManager: AudioManager,
    handler: Handler,
) : AudioManagerPlatform(audioManager, handler) {
    @Suppress("DEPRECATION")
    private val routes = SwitchedRoutes(
        speakerphone = { on -> audioManager.isSpeakerphoneOn = on },
        bluetoothLink = { held -> if (held) audioManager.startBluetoothSco() else audioManager.stopBluetoothSco() },
    )

    private val makesPhoneCalls = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

    /** Whether Android says the voice link to the headset is up. */
    private var linkUp = false

    private val linkChanged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            linkUp = intent.isLinkUp()
            onRoutesChanged?.invoke()
        }
    }

    override fun availableRoutes(): Set<RouteType> =
        switchedRouteTypes(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }, makesPhoneCalls)

    override fun select(route: RouteType): Boolean {
        routes.select(route, linkLost = !linkUp)
        return true
    }

    override fun isActive(route: RouteType): Boolean = route != RouteType.BLUETOOTH || linkUp

    override fun clearSelection() = routes.clear()

    override fun watch(on: Boolean) {
        if (on) {
            // Android keeps the last state of the link and hands it over at once.
            val last = context.registerReceiver(linkChanged, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED), null, handler)
            linkUp = last?.isLinkUp() == true
        } else {
            context.unregisterReceiver(linkChanged)
        }
    }

    private fun Intent.isLinkUp(): Boolean =
        getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR) == AudioManager.SCO_AUDIO_STATE_CONNECTED
}

/**
 * The route type of a device, by its `AudioDeviceInfo.TYPE_` value. `null`
 * for a device a call is not routed to by its type, a dock for example:
 * Android may still play the call there by itself.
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
    AudioDeviceInfo.TYPE_HEARING_AID,
    -> RouteType.BLUETOOTH
    else -> null
}
