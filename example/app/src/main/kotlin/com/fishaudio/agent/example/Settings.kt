package com.fishaudio.agent.example

import android.content.Context
import androidx.core.content.edit
import com.fishaudio.agent.SessionContext
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.SessionOverrides
import java.util.TimeZone
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.json.JSONObject

/** One thing the settings screen offers: where it is stored, what the screen calls it, and its value while untouched. */
sealed class Setting<T>(val key: String, val label: String, val default: T, val help: String?)

class TextSetting(
    key: String,
    label: String,
    default: String = "",
    help: String? = null,
    /** Shown in the empty field. */
    val hint: String = "",
    val lines: Int = 1,
    /** Shown as dots, the way a password is. */
    val secret: Boolean = false,
) : Setting<String>(key, label, default, help)

/** One of a few values. Each choice is what is stored and what the screen shows for it. */
class ChoiceSetting(
    key: String,
    label: String,
    val choices: List<Pair<String, String>>,
    default: String,
    help: String? = null,
) : Setting<String>(key, label, default, help)

class ToggleSetting(key: String, label: String, default: Boolean, help: String? = null) :
    Setting<Boolean>(key, label, default, help)

/**
 * Everything the settings screen offers, so that each option of the SDK can be
 * tried by hand. An app of your own decides most of these once, in code.
 */
object Settings {
    const val BACKEND = "backend"
    const val API_KEY = "api-key"
    const val PUBLIC_AGENT = "public-agent"

    /** A test build can carry a key and an agent of its own. See "Test builds" in the README. */
    val hasTestCredentials: Boolean = BuildConfig.TEST_API_KEY.isNotEmpty() && BuildConfig.TEST_AGENT_ID.isNotEmpty()

    private val followOnOff = listOf("default" to "Default", "on" to "On", "off" to "Off")
    private val nameValues = "name=value, one a line"

    val source = ChoiceSetting(
        "source",
        "How a call gets its session",
        listOf(
            BACKEND to "Token backend",
            API_KEY to "API key in the app (testing only)",
            PUBLIC_AGENT to "Public agent",
        ),
        default = if (hasTestCredentials) API_KEY else BACKEND,
        help = "An app of your own uses a token backend: no key ships in it, and the backend decides who may call. " +
            "Anyone who has an APK can read a key inside it.",
    )
    val tokenUrl = TextSetting("tokenUrl", "Token backend URL", default = BuildConfig.TOKEN_URL)
    val apiKey = TextSetting(
        "apiKey",
        "API key",
        hint = if (BuildConfig.TEST_API_KEY.isEmpty()) "a Fish API key" else "built into this APK",
        secret = true,
    )
    val agentId = TextSetting(
        "agentId",
        "Agent ID",
        hint = if (BuildConfig.TEST_AGENT_ID.isEmpty()) "the agent to call" else "built into this APK",
        help = "For the API key and for a public agent.",
    )
    val serverUrl = TextSetting(
        "serverUrl",
        "Fish API URL",
        hint = "https://api.fish.audio",
        help = "For the API key and for a public agent. Leave it empty outside of testing.",
    )
    val origin = TextSetting(
        "origin",
        "Origin",
        hint = "https://www.example.com",
        help = "For a public agent that restricts origins: one from the agent's list.",
    )

    val microphone = ToggleSetting(
        "microphone",
        "Start calls with the microphone",
        default = true,
        help = "Off joins without it. The first unmute then starts the capture.",
    )
    val deviceInfoTool = ToggleSetting(
        "deviceInfoTool",
        "Client tool get_device_info",
        default = true,
        help = "Give the agent a client tool of this name to see it called.",
    )
    val fallbackTool = ToggleSetting(
        "fallbackTool",
        "Fallback client tool",
        default = true,
        help = "Answers every other client tool the agent calls. Off, such a call fails as an unregistered tool.",
    )
    val toolTimeout = TextSetting("toolTimeout", "Client tool timeout, in seconds", default = "15")

    val language = TextSetting("language", "Language", hint = "ja")
    val timezone = TextSetting("timezone", "Time zone", hint = "the phone's, as a hint")
    val endUserId = TextSetting("endUserId", "End user ID")
    val dynamicVariables = TextSetting("dynamicVariables", "Dynamic variables", hint = nameValues, lines = 3)
    val metadata = TextSetting("metadata", "Metadata", hint = nameValues, lines = 2)
    val currentTime = ChoiceSetting(
        "currentTime",
        "The agent knows the current time",
        followOnOff,
        default = "default",
    )
    val toolEvents = ChoiceSetting("toolEvents", "Tool call events are sent to the app", followOnOff, default = "default")
    val systemPrompt = TextSetting("systemPrompt", "System prompt", lines = 3)
    val firstMessage = TextSetting("firstMessage", "First message", help = "Word for word. This or the prompt below, not both.")
    val firstMessagePrompt = TextSetting("firstMessagePrompt", "First message prompt")
    val voiceId = TextSetting("voiceId", "Voice ID")
    val asrModel = TextSetting("asrModel", "Speech recognition model", hint = "deepgram:nova-3", help = "With an API key only.")

    val audioOutput = ChoiceSetting(
        "audioOutput",
        "Audio output when a call starts",
        listOf(
            "auto" to "Auto",
            "speaker" to "Speaker",
            "earpiece" to "Earpiece",
            "wired_headset" to "Wired headset",
            "bluetooth" to "Bluetooth",
        ),
        default = "auto",
    )
    val echoCancellation = ChoiceSetting(
        "echoCancellation",
        "Echo cancellation",
        listOf("auto" to "Auto", "software" to "Software"),
        default = BuildConfig.ECHO_CANCELLATION,
        help = "Software is for phones on which the agent cuts itself off or answers its own words.",
    )
    val mutedSpeechDetection = ToggleSetting(
        "mutedSpeechDetection",
        "Muted-speech detection",
        default = BuildConfig.MUTED_SPEECH_DETECTION,
        help = "Says \"You are muted\" when you talk into a muted microphone. A muted call then sends silence " +
            "where it otherwise mutes the microphone.",
    )
    val holdOnAudioFocusLoss = ToggleSetting(
        "holdOnAudioFocusLoss",
        "Hold the call while another app has the audio",
        default = true,
        help = "A phone call, for one: the microphone is muted and the agent is silent until the audio is back. " +
            "Off, the call goes on beside the other app.",
    )
    val callNotification = ToggleSetting(
        "callNotification",
        "Call notification and service",
        default = true,
        help = "Off runs no foreground service: the agent hears nothing while the app is in the background.",
    )

    /** The screen, top to bottom: a heading, what the settings under it apply to, and the settings. */
    val sections: List<Triple<String, String, List<Setting<*>>>> = listOf(
        Triple(
            "Session",
            "Read when a call starts.",
            listOf(source, tokenUrl, apiKey, agentId, serverUrl, origin),
        ),
        Triple(
            "Call",
            "Read when a call starts. These are the SDK's own, whoever created the session.",
            listOf(microphone, deviceInfoTool, fallbackTool, toolTimeout),
        ),
        Triple(
            "What the session is created with",
            "For a public agent and for the API key. A token backend chooses these itself; the one in this " +
                "repository takes the language and the time zone from the app. The overrides must be allowed on " +
                "the agent, and a public agent accepts only the language and the voice.",
            listOf(
                language, timezone, endUserId, dynamicVariables, metadata, currentTime, toolEvents,
                systemPrompt, firstMessage, firstMessagePrompt, voiceId, asrModel,
            ),
        ),
        Triple(
            "Conversation",
            "A Conversation keeps the options it was made with. A change here makes a new one when the next call starts.",
            listOf(audioOutput, echoCancellation, mutedSpeechDetection, holdOnAudioFocusLoss, callNotification),
        ),
    )
}

/** The settings as stored on this phone. Anything never changed reads as its default. */
class StoredSettings(context: Context) {
    private val stored = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** An emptied field counts as untouched. */
    operator fun get(setting: Setting<String>): String =
        stored.getString(setting.key, null)?.takeIf { it.isNotBlank() } ?: setting.default

    operator fun get(setting: ToggleSetting): Boolean = stored.getBoolean(setting.key, setting.default)

    operator fun set(setting: Setting<String>, value: String) = stored.edit { putString(setting.key, value.trim()) }

    operator fun set(setting: ToggleSetting, value: Boolean) = stored.edit { putBoolean(setting.key, value) }

    fun reset() = stored.edit { clear() }

    /** Stores a setting by the name it is stored under, for a scripted check. Another name does nothing. */
    fun store(key: String, value: String) {
        when (val setting = Settings.sections.flatMap { it.third }.firstOrNull { it.key == key }) {
            is ToggleSetting -> this[setting] = value == "true"
            is TextSetting -> this[setting] = value
            is ChoiceSetting -> this[setting] = value
            null -> Unit
        }
    }

    /** Android asks for a permission in a dialog only so often. The app asks for notifications once. */
    fun firstAskForNotifications(): Boolean {
        if (stored.getBoolean("askedForNotifications", false)) return false
        stored.edit { putBoolean("askedForNotifications", true) }
        return true
    }

    /** Where the settings say a call gets its session. A typed key or agent wins over the build's. */
    fun sessionSource(): SessionSource = when (this[Settings.source]) {
        Settings.API_KEY -> SessionSource.ApiKey(
            key = this[Settings.apiKey].ifEmpty { BuildConfig.TEST_API_KEY },
            agentId = agentId(),
            serverUrl = this[Settings.serverUrl].ifEmpty { null },
        )
        Settings.PUBLIC_AGENT -> SessionSource.PublicAgent(
            agentId = agentId(),
            serverUrl = this[Settings.serverUrl].ifEmpty { null },
            origin = this[Settings.origin].ifEmpty { null },
        )
        else -> SessionSource.Backend(this[Settings.tokenUrl])
    }

    private fun agentId(): String = this[Settings.agentId].ifEmpty { BuildConfig.TEST_AGENT_ID }

    fun sessionParameters(): SessionParameters = SessionParameters(
        language = this[Settings.language].ifEmpty { null },
        timezone = this[Settings.timezone].ifEmpty { null },
        endUserId = this[Settings.endUserId].ifEmpty { null },
        dynamicVariables = namedValues(this[Settings.dynamicVariables]),
        metadata = namedValues(this[Settings.metadata]),
        currentTime = onOff(this[Settings.currentTime]),
        toolEvents = onOff(this[Settings.toolEvents]),
        systemPrompt = this[Settings.systemPrompt].ifEmpty { null },
        firstMessage = this[Settings.firstMessage].ifEmpty { null },
        firstMessagePrompt = this[Settings.firstMessagePrompt].ifEmpty { null },
        voiceId = this[Settings.voiceId].ifEmpty { null },
        asrModel = this[Settings.asrModel].ifEmpty { null },
    )

    /** `null` leaves the SDK's own timeout in place. */
    fun clientToolTimeout(): Duration? = this[Settings.toolTimeout].toDoubleOrNull()?.takeIf { it > 0 }?.seconds

    private fun onOff(choice: String): Boolean? = when (choice) {
        "on" -> true
        "off" -> false
        else -> null
    }

    private fun namedValues(text: String): Map<String, Any>? =
        text.lines()
            .filter { '=' in it && it.substringBefore('=').isNotBlank() }
            .associate { it.substringBefore('=').trim() to typed(it.substringAfter('=').trim()) }
            .ifEmpty { null }

    /** `true`, `12` and `1.5` are a boolean and numbers, which the API tells apart from text. */
    private fun typed(value: String): Any = when (value) {
        "true" -> true
        "false" -> false
        else -> value.toLongOrNull() ?: value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: value
    }
}

/**
 * What a session is created with, apart from the agent. `null` leaves a value
 * to the agent's own configuration.
 */
class SessionParameters(
    val language: String? = null,
    val timezone: String? = null,
    val endUserId: String? = null,
    val dynamicVariables: Map<String, Any>? = null,
    val metadata: Map<String, Any>? = null,
    val currentTime: Boolean? = null,
    val toolEvents: Boolean? = null,
    val systemPrompt: String? = null,
    val firstMessage: String? = null,
    val firstMessagePrompt: String? = null,
    val voiceId: String? = null,
    val asrModel: String? = null,
) {
    private val overridden: Boolean
        get() = listOf(systemPrompt, firstMessage, firstMessagePrompt, voiceId, asrModel).any { it != null }

    /** For a public agent: the SDK creates the session, and these are options of the call. */
    fun applyTo(options: SessionOptions.Builder) {
        val from = this
        options.language = from.language
        options.timezone = from.timezone
        options.endUserId = from.endUserId
        options.dynamicVariables = from.dynamicVariables
        options.metadata = from.metadata
        options.toolEvents = from.toolEvents
        from.currentTime?.let { known -> options.context = SessionContext { currentTime = known } }
        if (overridden) {
            options.overrides = SessionOverrides {
                systemPrompt = from.systemPrompt
                firstMessage = from.firstMessage
                firstMessagePrompt = from.firstMessagePrompt
                voiceId = from.voiceId
                asrModel = from.asrModel
            }
        }
    }

    /** For a session that is asked for with an API key: the body of `POST /v1/agent/sessions`. */
    fun toRequest(agentId: String): JSONObject = JSONObject().apply {
        put("agent_id", agentId)
        timezone?.let { put("timezone", it) }
        put("client_timezone", TimeZone.getDefault().id)
        currentTime?.let { put("context", JSONObject().put("current_time", it)) }
        val overrides = JSONObject()
        language?.let { overrides.put("language", it) }
        firstMessage?.let { overrides.put("first_message", it) }
        firstMessagePrompt?.let { overrides.put("first_message_prompt", it) }
        systemPrompt?.let { overrides.put("system_prompt", it) }
        voiceId?.let { overrides.put("voice_id", it) }
        asrModel?.let { overrides.put("asr", JSONObject().put("model", it)) }
        if (overrides.length() > 0) put("overrides", overrides)
        dynamicVariables?.let { put("dynamic_variables", JSONObject(it)) }
        endUserId?.let { put("end_user_id", it) }
        metadata?.let { put("metadata", JSONObject(it)) }
        toolEvents?.let { put("tool_events", it) }
    }

    /** What the token backend in this repository takes from the app. It chooses everything else. */
    fun toBackendRequest(): JSONObject = JSONObject().apply {
        language?.let { put("language", it) }
        timezone?.let { put("timezone", it) }
    }
}
