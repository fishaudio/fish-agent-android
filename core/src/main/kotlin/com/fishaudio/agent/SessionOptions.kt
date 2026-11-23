package com.fishaudio.agent

import java.util.Objects

/** How a call gets its session. */
public sealed interface SessionAuth {
    /**
     * A session token your backend created with your API key. The recommended
     * way for apps: your backend decides who may call, and no key ships in the app.
     */
    public class Token(public val sessionToken: SessionToken) : SessionAuth

    /**
     * A public agent, by its ID. The SDK creates the session itself, without a
     * key. Anyone with the ID can start sessions, billed to the agent's owner.
     */
    public class AgentId(public val agentId: String) : SessionAuth
}

/**
 * Per-session switches for what the platform tells the agent on its own.
 *
 *     SessionContext { currentTime = false }
 */
public class SessionContext internal constructor(builder: Builder) {
    /**
     * Whether the agent knows the current date and time. `false` withholds
     * them, `true` gives them even when the agent has them off, `null` follows the agent.
     */
    public val currentTime: Boolean? = builder.currentTime

    /** A builder that starts from these values. */
    public fun toBuilder(): Builder = Builder().also { it.currentTime = currentTime }

    override fun equals(other: Any?): Boolean = other is SessionContext && currentTime == other.currentTime

    override fun hashCode(): Int = Objects.hash(currentTime)

    override fun toString(): String = "SessionContext(currentTime=$currentTime)"

    /** Collects the values of a [SessionContext]. Every property is described on [SessionContext]. */
    public class Builder {
        public var currentTime: Boolean? = null

        public fun build(): SessionContext = SessionContext(this)
    }
}

/** Builds a [SessionContext]: `SessionContext { currentTime = false }`. */
public fun SessionContext(configure: SessionContext.Builder.() -> Unit = {}): SessionContext =
    SessionContext.Builder().apply(configure).build()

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

/** What a client tool is told about the call it is answering. */
public class ClientToolContext internal constructor(public val callId: String, public val toolName: String)

/**
 * A tool the agent can call in the app.
 *
 * [params] are the arguments as plain Kotlin values: `Map<String, Any?>`,
 * `List<Any?>`, `String`, `Boolean`, `Long` or `Double`, and `null`.
 *
 * Return the result as the same kinds of values, or `null` for no result.
 * Throw to report a failure to the agent. A result that is too large to send
 * (about 60 KB as JSON) is replaced by an error.
 *
 * Handlers run on the main thread. Move slow work to another dispatcher. The
 * agent stops waiting after its own timeout; the handler is then cancelled.
 */
public fun interface ClientToolHandler {
    public suspend fun invoke(params: Map<String, Any?>, context: ClientToolContext): Any?
}

/**
 * Options for a call. With [SessionAuth.Token] only [clientTools],
 * [clientToolTimeoutMs] and [microphone] apply: your backend chose the rest
 * when it created the session.
 *
 *     SessionOptions {
 *         language = "ja"
 *         clientTools = mapOf("get_cart" to ClientToolHandler { _, _ -> cart.size })
 *     }
 *
 * The values cannot change once built. [toBuilder] starts a changed copy.
 */
public class SessionOptions internal constructor(builder: Builder) {
    /**
     * Experimental. The origin to present for a public agent that restricts
     * origins, for example `"https://www.example.com"`. An app sends no origin
     * by itself, so such an agent refuses it without this. Use an origin you
     * own from the agent's list. May change or be removed in a minor release.
     */
    public val origin: String? = builder.origin

    /** The Fish API base URL. Leave unset outside of testing. */
    public val serverUrl: String? = builder.serverUrl

    /** Short for [SessionOverrides.language]. An explicit override wins. */
    public val language: String? = builder.language

    /** IANA timezone for the agent's sense of local time. Unset: the device's timezone is sent as a hint. */
    public val timezone: String? = builder.timezone
    public val context: SessionContext? = builder.context
    public val overrides: SessionOverrides? = builder.overrides

    /** `{{name}}` values for the agent's prompt and first message: strings, numbers and booleans. */
    public val dynamicVariables: Map<String, Any>? = builder.dynamicVariables?.toMap()

    /** Your identifier for the person calling, kept on the session record. */
    public val endUserId: String? = builder.endUserId

    /** Your own tags, stored and returned as they are. The platform never reads them. */
    public val metadata: Map<String, Any?>? = builder.metadata?.toMap()

    /** Whether tool call events are sent to this app. `null` follows the default (on). */
    public val toolEvents: Boolean? = builder.toolEvents
    public val clientTools: Map<String, ClientToolHandler> = builder.clientTools.toMap()

    /** How long a client tool gets when the agent does not say. The agent's own timeout wins. */
    public val clientToolTimeoutMs: Long = builder.clientToolTimeoutMs

    /**
     * Capture the microphone when the call starts. `false` joins without it
     * (for text-first screens); unmuting later starts the capture.
     */
    public val microphone: Boolean = builder.microphone

    /** A builder that starts from these values. */
    public fun toBuilder(): Builder = Builder().also {
        it.origin = origin
        it.serverUrl = serverUrl
        it.language = language
        it.timezone = timezone
        it.context = context
        it.overrides = overrides
        it.dynamicVariables = dynamicVariables
        it.endUserId = endUserId
        it.metadata = metadata
        it.toolEvents = toolEvents
        it.clientTools = clientTools
        it.clientToolTimeoutMs = clientToolTimeoutMs
        it.microphone = microphone
    }

    override fun equals(other: Any?): Boolean =
        other is SessionOptions &&
            origin == other.origin &&
            serverUrl == other.serverUrl &&
            language == other.language &&
            timezone == other.timezone &&
            context == other.context &&
            overrides == other.overrides &&
            dynamicVariables == other.dynamicVariables &&
            endUserId == other.endUserId &&
            metadata == other.metadata &&
            toolEvents == other.toolEvents &&
            clientTools == other.clientTools &&
            clientToolTimeoutMs == other.clientToolTimeoutMs &&
            microphone == other.microphone

    override fun hashCode(): Int = Objects.hash(
        origin, serverUrl, language, timezone, context, overrides, dynamicVariables,
        endUserId, metadata, toolEvents, clientTools, clientToolTimeoutMs, microphone,
    )

    override fun toString(): String =
        "SessionOptions(origin=$origin, serverUrl=$serverUrl, language=$language, timezone=$timezone, " +
            "context=$context, overrides=$overrides, dynamicVariables=$dynamicVariables, endUserId=$endUserId, " +
            "metadata=$metadata, toolEvents=$toolEvents, clientTools=${clientTools.keys}, " +
            "clientToolTimeoutMs=$clientToolTimeoutMs, microphone=$microphone)"

    /** Collects the values of [SessionOptions]. Every property is described on [SessionOptions]. */
    public class Builder {
        public var origin: String? = null
        public var serverUrl: String? = null
        public var language: String? = null
        public var timezone: String? = null
        public var context: SessionContext? = null
        public var overrides: SessionOverrides? = null
        public var dynamicVariables: Map<String, Any>? = null
        public var endUserId: String? = null
        public var metadata: Map<String, Any?>? = null
        public var toolEvents: Boolean? = null
        public var clientTools: Map<String, ClientToolHandler> = emptyMap()
        public var clientToolTimeoutMs: Long = 15_000
        public var microphone: Boolean = true

        public fun build(): SessionOptions = SessionOptions(this)
    }
}

/** Builds [SessionOptions]: `SessionOptions { microphone = false }`. Without a block, the defaults. */
public fun SessionOptions(configure: SessionOptions.Builder.() -> Unit = {}): SessionOptions =
    SessionOptions.Builder().apply(configure).build()
