package com.fishaudio.agent

import java.util.Objects

/** Where a conversation is in its life. `IDLE` is before the first call and after a failed start. */
public enum class ConversationStatus {
    IDLE,
    CONNECTING,
    CONNECTED,

    /** The network dropped and the connection is being restored. Nothing flows until it is back. */
    RECONNECTING,
    ENDED,
}

/** What the agent is doing. */
public enum class AgentMode {
    LISTENING,
    THINKING,
    SPEAKING,
}

/**
 * Why the call ended. [CONNECTION_LOST] is worked out by the SDK (the
 * connection could not be restored, the agent never joined, or the call
 * dropped before the runtime could say why). Every other value is the
 * runtime's own reason, the same one the session record on your backend shows.
 *
 * New reasons can be added in a minor release, so keep an `else` branch when
 * switching over them.
 */
public enum class EndReason(public val wireValue: String) {
    USER_HANGUP("user_hangup"),
    AGENT_HANGUP("agent_hangup"),
    CONVERSATION_TIMEOUT("conversation_timeout"),
    ESCALATED("escalated"),

    /** The agent's custom LLM endpoint failed repeatedly and the runtime closed the session. */
    LLM_ENDPOINT_FAILURE("llm_endpoint_failure"),

    /** The runtime itself failed and closed the session. */
    INTERNAL_ERROR("internal_error"),
    CONNECTION_LOST("connection_lost"),
    ;

    internal companion object {
        /** The reasons a runtime can announce; `connection_lost` is never announced. */
        fun announced(value: String?): EndReason? =
            entries.firstOrNull { it != CONNECTION_LOST && it.wireValue == value }
    }
}

/** Who said something. */
public enum class MessageRole {
    USER,
    AGENT,
}

/**
 * Where a tool call runs. The known values are constants on the companion; a
 * runtime newer than this SDK may send others, which are passed through.
 */
public class ToolCallSource(public val value: String) {
    override fun equals(other: Any?): Boolean = other is ToolCallSource && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        /** A tool the app registered with this SDK. */
        public val CLIENT: ToolCallSource = ToolCallSource("client")
        public val WEBHOOK: ToolCallSource = ToolCallSource("webhook")
        public val MCP: ToolCallSource = ToolCallSource("mcp")
        public val BUILTIN: ToolCallSource = ToolCallSource("builtin")

        /** A call the agent handed to a background task. */
        public val BACKGROUND: ToolCallSource = ToolCallSource("background")

        /** A call the runtime could not resolve; it is reported as a failure. */
        public val UNKNOWN: ToolCallSource = ToolCallSource("unknown")
    }
}

/** One transcript segment. [text] is the whole segment so far and is refined in place. */
public class TranscriptSegment internal constructor(
    public val segmentId: String,
    public val role: MessageRole,
    public val text: String,
    public val isFinal: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        other is TranscriptSegment && segmentId == other.segmentId && role == other.role && text == other.text && isFinal == other.isFinal

    override fun hashCode(): Int = Objects.hash(segmentId, role, text, isFinal)

    override fun toString(): String = "TranscriptSegment(segmentId=$segmentId, role=$role, text=$text, isFinal=$isFinal)"
}

/**
 * Something that happened in a conversation. State (status, mode, mute) is better read from the flows.
 *
 * New events can be added in a minor release, so keep an `else` branch when
 * switching over them. Events are made by the SDK only.
 */
public sealed interface ConversationEvent {
    /** The call is connected. The agent may still be joining. */
    public class Connect internal constructor(public val sessionId: String) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is Connect && sessionId == other.sessionId

        override fun hashCode(): Int = Objects.hash(sessionId)

        override fun toString(): String = "Connect(sessionId=$sessionId)"
    }

    /** The call ended. */
    public class Disconnect internal constructor(public val reason: EndReason) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is Disconnect && reason == other.reason

        override fun hashCode(): Int = Objects.hash(reason)

        override fun toString(): String = "Disconnect(reason=$reason)"
    }

    public class StatusChange internal constructor(public val status: ConversationStatus) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is StatusChange && status == other.status

        override fun hashCode(): Int = Objects.hash(status)

        override fun toString(): String = "StatusChange(status=$status)"
    }

    public class ModeChange internal constructor(public val mode: AgentMode) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is ModeChange && mode == other.mode

        override fun hashCode(): Int = Objects.hash(mode)

        override fun toString(): String = "ModeChange(mode=$mode)"
    }

    /** The user's speech as recognized so far. Updates for one [segmentId] replace each other. */
    public class UserTranscript internal constructor(
        public val segmentId: String,
        public val text: String,
        public val isFinal: Boolean,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is UserTranscript && segmentId == other.segmentId && text == other.text && isFinal == other.isFinal

        override fun hashCode(): Int = Objects.hash(segmentId, text, isFinal)

        override fun toString(): String = "UserTranscript(segmentId=$segmentId, text=$text, isFinal=$isFinal)"
    }

    /** A piece of the agent's reply. [text] is the segment so far, [delta] what this update added. */
    public class AgentResponseDelta internal constructor(
        public val segmentId: String,
        public val delta: String,
        public val text: String,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is AgentResponseDelta && segmentId == other.segmentId && delta == other.delta && text == other.text

        override fun hashCode(): Int = Objects.hash(segmentId, delta, text)

        override fun toString(): String = "AgentResponseDelta(segmentId=$segmentId, delta=$delta, text=$text)"
    }

    /** The agent finished a reply. If it was interrupted, [text] is what was spoken. */
    public class AgentResponse internal constructor(
        public val segmentId: String,
        public val text: String,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is AgentResponse && segmentId == other.segmentId && text == other.text

        override fun hashCode(): Int = Objects.hash(segmentId, text)

        override fun toString(): String = "AgentResponse(segmentId=$segmentId, text=$text)"
    }

    /** A finished message from either side, in conversation order. Enough for a chat log. */
    public class Message internal constructor(
        public val role: MessageRole,
        public val text: String,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is Message && role == other.role && text == other.text

        override fun hashCode(): Int = Objects.hash(role, text)

        override fun toString(): String = "Message(role=$role, text=$text)"
    }

    /**
     * The agent started a tool call. [callId] pairs it with one
     * [ToolCallCompleted] or [ToolCallFailed]. [input] is the arguments as a
     * JSON string; parse it only when [inputTruncated] is false.
     */
    public class ToolCallStarted internal constructor(
        public val callId: String,
        public val toolName: String,
        public val source: ToolCallSource,
        public val input: String,
        public val inputTruncated: Boolean,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is ToolCallStarted && callId == other.callId && toolName == other.toolName && source == other.source && input == other.input && inputTruncated == other.inputTruncated

        override fun hashCode(): Int = Objects.hash(callId, toolName, source, input, inputTruncated)

        override fun toString(): String = "ToolCallStarted(callId=$callId, toolName=$toolName, source=$source, input=$input, inputTruncated=$inputTruncated)"
    }

    /** [output] is the result as a JSON string; parse it only when [outputTruncated] is false. */
    public class ToolCallCompleted internal constructor(
        public val callId: String,
        public val toolName: String,
        public val source: ToolCallSource,
        public val output: String,
        public val outputTruncated: Boolean,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is ToolCallCompleted && callId == other.callId && toolName == other.toolName && source == other.source && output == other.output && outputTruncated == other.outputTruncated

        override fun hashCode(): Int = Objects.hash(callId, toolName, source, output, outputTruncated)

        override fun toString(): String = "ToolCallCompleted(callId=$callId, toolName=$toolName, source=$source, output=$output, outputTruncated=$outputTruncated)"
    }

    /** [httpStatus] is set when the tool's endpoint answered with a failing status. */
    public class ToolCallFailed internal constructor(
        public val callId: String,
        public val toolName: String,
        public val source: ToolCallSource,
        public val error: String,
        public val httpStatus: Int?,
    ) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is ToolCallFailed && callId == other.callId && toolName == other.toolName && source == other.source && error == other.error && httpStatus == other.httpStatus

        override fun hashCode(): Int = Objects.hash(callId, toolName, source, error, httpStatus)

        override fun toString(): String = "ToolCallFailed(callId=$callId, toolName=$toolName, source=$source, error=$error, httpStatus=$httpStatus)"
    }

    /** Something failed. It does not by itself mean the call ended; [Disconnect] says that. */
    public class Error internal constructor(public val error: FishAgentError) : ConversationEvent {
        override fun equals(other: Any?): Boolean =
            other is Error && error == other.error

        override fun hashCode(): Int = Objects.hash(error)

        override fun toString(): String = "Error(error=$error)"
    }
}
