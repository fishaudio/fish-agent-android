package com.fishaudio.agent

import java.io.Serializable

/**
 * What went wrong. The values are the same as the Web and React Native SDKs'.
 * [value] is the code as those SDKs and the documentation spell it, for
 * example `"mic_permission_denied"`.
 *
 * Not an enum, so that a code added in a minor release does not break an app.
 * Compare with the constants and keep an `else` branch. Serializable, as a
 * field of an exception has to be.
 */
public class FishAgentErrorCode private constructor(public val value: String) : Serializable {
    override fun equals(other: Any?): Boolean = other is FishAgentErrorCode && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        /** The session request failed: no response, or a status this SDK has no narrower code for. */
        @JvmField public val SESSION_REQUEST_FAILED: FishAgentErrorCode = FishAgentErrorCode("session_request_failed")

        /** The agent does not accept sessions without an API key. */
        @JvmField public val AGENT_NOT_PUBLIC: FishAgentErrorCode = FishAgentErrorCode("agent_not_public")

        /** The agent restricts origins and the request's origin is not on its list. */
        @JvmField public val ORIGIN_FORBIDDEN: FishAgentErrorCode = FishAgentErrorCode("origin_forbidden")

        /** The agent owner's account has no Agent credit left (HTTP 402). */
        @JvmField public val INSUFFICIENT_CREDIT: FishAgentErrorCode = FishAgentErrorCode("insufficient_credit")

        /** The session uses a transport this SDK version does not support. Upgrade the SDK. */
        @JvmField public val UNSUPPORTED_TRANSPORT: FishAgentErrorCode = FishAgentErrorCode("unsupported_transport")

        /** The microphone permission is not granted. */
        @JvmField public val MIC_PERMISSION_DENIED: FishAgentErrorCode = FishAgentErrorCode("mic_permission_denied")

        /** A route asked for during a call is not one the call can play on right now. See [Conversation.setAudioOutput]. */
        @JvmField public val DEVICE_CHANGE_FAILED: FishAgentErrorCode = FishAgentErrorCode("device_change_failed")

        /** The realtime connection could not be set up, or a message could not be sent. */
        @JvmField public val CONNECTION_FAILED: FishAgentErrorCode = FishAgentErrorCode("connection_failed")

        /** The session token's join deadline has passed. Request a new one. */
        @JvmField public val SESSION_EXPIRED: FishAgentErrorCode = FishAgentErrorCode("session_expired")

        /** A client tool failed, is not registered, or its result could not be sent. */
        @JvmField public val TOOL_FAILED: FishAgentErrorCode = FishAgentErrorCode("tool_failed")

        /** A client tool did not return in time. */
        @JvmField public val TOOL_TIMEOUT: FishAgentErrorCode = FishAgentErrorCode("tool_timeout")

        /** An upstream model or speech provider failed during the session. */
        @JvmField public val PROVIDER_ERROR: FishAgentErrorCode = FishAgentErrorCode("provider_error")

        /** The agent runtime hit an internal error. */
        @JvmField public val INTERNAL_ERROR: FishAgentErrorCode = FishAgentErrorCode("internal_error")

        // Fixed, since the default is computed from the constants and would change with every new one.
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * Pipeline stage a [FishAgentErrorCode.PROVIDER_ERROR] or [FishAgentErrorCode.INTERNAL_ERROR] came from.
 *
 * Not an enum, for the same reason as [FishAgentErrorCode]. Keep an `else` branch.
 */
public class FishAgentErrorStage private constructor(public val value: String) : Serializable {
    override fun equals(other: Any?): Boolean = other is FishAgentErrorStage && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        @JvmField public val LLM: FishAgentErrorStage = FishAgentErrorStage("llm")
        @JvmField public val STT: FishAgentErrorStage = FishAgentErrorStage("stt")
        @JvmField public val TTS: FishAgentErrorStage = FishAgentErrorStage("tts")
        @JvmField public val RUNTIME: FishAgentErrorStage = FishAgentErrorStage("runtime")

        private val known = listOf(LLM, STT, TTS, RUNTIME)

        /** The stage the runtime named, or null for one this SDK does not know. */
        internal fun fromWire(value: String?): FishAgentErrorStage? = known.firstOrNull { it.value == value }

        // Fixed, since the default is computed from the constants and would change with every new one.
        private const val serialVersionUID: Long = 1L
    }
}

/** Every failure the SDK reports, thrown from calls or delivered as [ConversationEvent.Error]. */
public class FishAgentException internal constructor(
    public val code: FishAgentErrorCode,
    message: String,
    /** HTTP status of the failing session request, when the error came from there. */
    public val statusCode: Int? = null,
    /** Which stage failed, when the runtime said. Only on provider and internal errors. */
    public val stage: FishAgentErrorStage? = null,
    /**
     * Only on provider and internal errors. `true`: the runtime is still going
     * to answer this turn by itself, so a light hint is enough. `false`: the
     * turn is lost. `null`: the runtime did not say. Never means the session ended.
     */
    public val recovered: Boolean? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    override val message: String get() = super.message ?: code.value
}
