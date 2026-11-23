package com.fishaudio.agent

import java.util.Objects

/**
 * Per-session replacements for the agent's configuration. Each field must be
 * allowed on the agent. A public agent accepts only [language] and [voiceId].
 *
 *     SessionOverrides { language = "ja" }
 */
public class SessionOverrides internal constructor(builder: Builder) {
    /** The opening line, word for word. Use this or [firstMessagePrompt], not both. */
    public val firstMessage: String? = builder.firstMessage

    /** Instructions the agent writes its opening line from. */
    public val firstMessagePrompt: String? = builder.firstMessagePrompt
    public val systemPrompt: String? = builder.systemPrompt

    /** The voice. Voices lean toward their own language, so pair it with [language]. */
    public val voiceId: String? = builder.voiceId

    /** ISO 639-1 code, for example `"ja"`. */
    public val language: String? = builder.language

    /** Speech recognition model, for example `"deepgram:nova-3"`. API-key sessions only. */
    public val asrModel: String? = builder.asrModel

    /** A builder that starts from these values. */
    public fun toBuilder(): Builder = Builder().also {
        it.firstMessage = firstMessage
        it.firstMessagePrompt = firstMessagePrompt
        it.systemPrompt = systemPrompt
        it.voiceId = voiceId
        it.language = language
        it.asrModel = asrModel
    }

    override fun equals(other: Any?): Boolean =
        other is SessionOverrides &&
            firstMessage == other.firstMessage &&
            firstMessagePrompt == other.firstMessagePrompt &&
            systemPrompt == other.systemPrompt &&
            voiceId == other.voiceId &&
            language == other.language &&
            asrModel == other.asrModel

    override fun hashCode(): Int =
        Objects.hash(firstMessage, firstMessagePrompt, systemPrompt, voiceId, language, asrModel)

    override fun toString(): String =
        "SessionOverrides(firstMessage=$firstMessage, firstMessagePrompt=$firstMessagePrompt, " +
            "systemPrompt=$systemPrompt, voiceId=$voiceId, language=$language, asrModel=$asrModel)"

    /** Collects the values of [SessionOverrides]. Every property is described on [SessionOverrides]. */
    @FishAgentDsl
    public class Builder {
        public var firstMessage: String? = null
        public var firstMessagePrompt: String? = null
        public var systemPrompt: String? = null
        public var voiceId: String? = null
        public var language: String? = null
        public var asrModel: String? = null

        public fun build(): SessionOverrides = SessionOverrides(this)
    }
}

/** Builds [SessionOverrides]: `SessionOverrides { language = "ja" }`. */
public fun SessionOverrides(configure: SessionOverrides.Builder.() -> Unit = {}): SessionOverrides =
    SessionOverrides.Builder().apply(configure).build()
