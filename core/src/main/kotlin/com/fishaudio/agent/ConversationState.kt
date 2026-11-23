package com.fishaudio.agent

import java.io.Serializable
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

/** Who said something. */
public enum class MessageRole {
    USER,
    AGENT,
}

/**
 * Why the call ended. [CONNECTION_LOST] is worked out by the SDK (the
 * connection could not be restored, the agent never joined, or the call
 * dropped before the runtime could say why). Every other value is the
 * runtime's own reason, the same one the session record on your backend shows.
 *
 * [value] is the reason as the API and the other SDKs spell it, for example
 * `"user_hangup"`.
 *
 * Not an enum, so that a reason added in a minor release does not break an
 * app. Compare with the constants and keep an `else` branch. Serializable, so
 * it can go into a `Bundle` as an enum could.
 */
public class EndReason private constructor(public val value: String) : Serializable {
    override fun equals(other: Any?): Boolean = other is EndReason && other.value == value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    public companion object {
        @JvmField public val USER_HANGUP: EndReason = EndReason("user_hangup")
        @JvmField public val AGENT_HANGUP: EndReason = EndReason("agent_hangup")
        @JvmField public val CONVERSATION_TIMEOUT: EndReason = EndReason("conversation_timeout")
        @JvmField public val ESCALATED: EndReason = EndReason("escalated")

        /** The agent's custom LLM endpoint failed repeatedly and the runtime closed the session. */
        @JvmField public val LLM_ENDPOINT_FAILURE: EndReason = EndReason("llm_endpoint_failure")

        /** The runtime itself failed and closed the session. */
        @JvmField public val INTERNAL_ERROR: EndReason = EndReason("internal_error")
        @JvmField public val CONNECTION_LOST: EndReason = EndReason("connection_lost")

        /** The reasons a runtime can announce. `connection_lost` is never announced. */
        private val announceable = listOf(
            USER_HANGUP, AGENT_HANGUP, CONVERSATION_TIMEOUT, ESCALATED, LLM_ENDPOINT_FAILURE, INTERNAL_ERROR,
        )

        internal fun announced(value: String?): EndReason? = announceable.firstOrNull { it.value == value }

        // Fixed, since the default is computed from the constants and would change with every new one.
        private const val serialVersionUID: Long = 1L
    }
}

/** One entry of a chat log. Streaming entries are refined in place under the same [key]. */
public class ChatMessage internal constructor(
    /** Stable for one segment. Use it as the list key. */
    public val key: String,
    public val role: MessageRole,
    public val text: String,
    /** False while the segment is still streaming. */
    public val isFinal: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        other is ChatMessage && key == other.key && role == other.role && text == other.text && isFinal == other.isFinal

    override fun hashCode(): Int = Objects.hash(key, role, text, isFinal)

    override fun toString(): String = "ChatMessage(key=$key, role=$role, text=$text, isFinal=$isFinal)"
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
