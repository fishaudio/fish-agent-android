package com.fishaudio.agent

import java.util.Objects
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Options for a call. With [SessionAuth.Token] only [clientTools],
 * [fallbackClientTool], [clientToolTimeout] and [microphone] apply: your
 * backend chose the rest when it created the session.
 *
 *     SessionOptions {
 *         language = "ja"
 *         clientTools = mapOf("get_cart" to ClientToolHandler { _, _ -> cart.size })
 *     }
 *
 * The values cannot change once built. [toBuilder] starts a changed copy.
 */
@OptIn(ExperimentalFishAgentApi::class)
public class SessionOptions internal constructor(builder: Builder) {
    /**
     * Experimental. The origin to present for a public agent that restricts
     * origins, for example `"https://www.example.com"`. An app sends no origin
     * by itself, so such an agent refuses it without this. Use an origin you
     * own from the agent's list. May change or be removed in a minor release.
     */
    @ExperimentalFishAgentApi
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

    /**
     * Answers every call to a tool that is not in [clientTools], for an app
     * whose tools are only known at run time. The tool's name is in
     * [ClientToolContext.toolName]. It follows the rules of any other tool:
     * what it returns is the result, and throwing reports a failure.
     *
     * `null`, the default: such a call fails, and the agent is told that the
     * tool is not registered.
     */
    public val fallbackClientTool: ClientToolHandler? = builder.fallbackClientTool

    /** How long a client tool gets when the agent does not say. The agent's own timeout wins. */
    public val clientToolTimeout: Duration = builder.clientToolTimeout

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
        it.fallbackClientTool = fallbackClientTool
        it.clientToolTimeout = clientToolTimeout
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
            fallbackClientTool == other.fallbackClientTool &&
            clientToolTimeout == other.clientToolTimeout &&
            microphone == other.microphone

    override fun hashCode(): Int = Objects.hash(
        origin, serverUrl, language, timezone, context, overrides, dynamicVariables,
        endUserId, metadata, toolEvents, clientTools, fallbackClientTool, clientToolTimeout, microphone,
    )

    override fun toString(): String =
        "SessionOptions(origin=$origin, serverUrl=$serverUrl, language=$language, timezone=$timezone, " +
            "context=$context, overrides=$overrides, dynamicVariables=$dynamicVariables, endUserId=$endUserId, " +
            "metadata=$metadata, toolEvents=$toolEvents, clientTools=${clientTools.keys}, " +
            "fallbackClientTool=${if (fallbackClientTool == null) "none" else "set"}, " +
            "clientToolTimeout=$clientToolTimeout, microphone=$microphone)"

    /** Collects the values of [SessionOptions]. Every property is described on [SessionOptions]. */
    @FishAgentDsl
    public class Builder {
        @ExperimentalFishAgentApi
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
        public var fallbackClientTool: ClientToolHandler? = null
        public var clientToolTimeout: Duration = 15.seconds
        public var microphone: Boolean = true

        public fun build(): SessionOptions = SessionOptions(this)
    }
}

/** Builds [SessionOptions]: `SessionOptions { microphone = false }`. Without a block, the defaults. */
public fun SessionOptions(configure: SessionOptions.Builder.() -> Unit = {}): SessionOptions =
    SessionOptions.Builder().apply(configure).build()
