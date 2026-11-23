package com.fishaudio.agent

import java.io.Serializable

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

/** What a client tool is told about the call it is answering. */
public class ClientToolContext internal constructor(public val callId: String, public val toolName: String)

/**
 * Where a tool call runs. The known values are constants on the companion; a
 * runtime newer than this SDK may send others, which are passed through.
 */
public class ToolCallSource(public val value: String) : Serializable {
    override fun equals(other: Any?): Boolean = other is ToolCallSource && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        /** A tool the app registered with this SDK. */
        @JvmField public val CLIENT: ToolCallSource = ToolCallSource("client")
        @JvmField public val WEBHOOK: ToolCallSource = ToolCallSource("webhook")
        @JvmField public val MCP: ToolCallSource = ToolCallSource("mcp")
        @JvmField public val BUILTIN: ToolCallSource = ToolCallSource("builtin")

        /** A call the agent handed to a background task. */
        @JvmField public val BACKGROUND: ToolCallSource = ToolCallSource("background")

        /** A call the runtime could not resolve; it is reported as a failure. */
        @JvmField public val UNKNOWN: ToolCallSource = ToolCallSource("unknown")

        // Fixed, since the default is computed from the constants and would change with every new one.
        private const val serialVersionUID: Long = 1L
    }
}
