package com.fishaudio.agent

import com.fishaudio.agent.audio.AudioOutputRoute
import java.util.Objects

/**
 * Something that happened in a conversation. State (status, mode, mute) is better read from the flows.
 *
 * New events can be added in a minor release. The class is not sealed, so a
 * `when` over events always has an `else` branch, and an app built against
 * this version keeps working with the next. Events are made by the SDK only.
 */
public abstract class ConversationEvent internal constructor() {
    /** The call is connected. The agent may still be joining. */
    public class Connect internal constructor(public val sessionId: String) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is Connect && sessionId == other.sessionId

        override fun hashCode(): Int = Objects.hash(sessionId)

        override fun toString(): String = "Connect(sessionId=$sessionId)"
    }

    /** The call ended. */
    public class Disconnect internal constructor(public val reason: EndReason) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is Disconnect && reason == other.reason

        override fun hashCode(): Int = Objects.hash(reason)

        override fun toString(): String = "Disconnect(reason=$reason)"
    }

    public class StatusChange internal constructor(public val status: ConversationStatus) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is StatusChange && status == other.status

        override fun hashCode(): Int = Objects.hash(status)

        override fun toString(): String = "StatusChange(status=$status)"
    }

    public class ModeChange internal constructor(public val mode: AgentMode) : ConversationEvent() {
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
    ) : ConversationEvent() {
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
    ) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is AgentResponseDelta && segmentId == other.segmentId && delta == other.delta && text == other.text

        override fun hashCode(): Int = Objects.hash(segmentId, delta, text)

        override fun toString(): String = "AgentResponseDelta(segmentId=$segmentId, delta=$delta, text=$text)"
    }

    /** The agent finished a reply. If it was interrupted, [text] is what was spoken. */
    public class AgentResponse internal constructor(
        public val segmentId: String,
        public val text: String,
    ) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is AgentResponse && segmentId == other.segmentId && text == other.text

        override fun hashCode(): Int = Objects.hash(segmentId, text)

        override fun toString(): String = "AgentResponse(segmentId=$segmentId, text=$text)"
    }

    /** A finished message from either side, in conversation order. Enough for a chat log. */
    public class Message internal constructor(
        public val role: MessageRole,
        public val text: String,
    ) : ConversationEvent() {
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
    ) : ConversationEvent() {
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
    ) : ConversationEvent() {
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
    ) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is ToolCallFailed && callId == other.callId && toolName == other.toolName && source == other.source && error == other.error && httpStatus == other.httpStatus

        override fun hashCode(): Int = Objects.hash(callId, toolName, source, error, httpStatus)

        override fun toString(): String = "ToolCallFailed(callId=$callId, toolName=$toolName, source=$source, error=$error, httpStatus=$httpStatus)"
    }

    /**
     * The user spoke while the microphone was muted. Emitted only with
     * [ConversationOptions.mutedSpeechDetection] on, and at most once every
     * 3 seconds. [level] is how loud the speech was, on the scale of
     * [Conversation.inputLevel].
     */
    public class MutedSpeech internal constructor(public val level: Float) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is MutedSpeech && level == other.level

        override fun hashCode(): Int = Objects.hash(level)

        override fun toString(): String = "MutedSpeech(level=$level)"
    }

    /**
     * Where the agent's voice plays, or where it could, changed:
     * [activeAudioOutput] and [availableAudioOutputs] are
     * [Conversation.activeAudioOutput] and [Conversation.availableAudioOutputs]
     * after the change. A headset that is connected or removed during a call
     * is one such event. When a call ends, [activeAudioOutput] is `null`.
     */
    public class AudioOutputChange internal constructor(
        public val activeAudioOutput: AudioOutputRoute?,
        public val availableAudioOutputs: Set<AudioOutputRoute>,
    ) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is AudioOutputChange &&
                activeAudioOutput == other.activeAudioOutput &&
                availableAudioOutputs == other.availableAudioOutputs

        override fun hashCode(): Int = Objects.hash(activeAudioOutput, availableAudioOutputs)

        override fun toString(): String =
            "AudioOutputChange(activeAudioOutput=$activeAudioOutput, availableAudioOutputs=$availableAudioOutputs)"
    }

    /**
     * The call was put on hold, or it resumed: [onHold] is
     * [Conversation.onHold] after the change. A call that ends while it is
     * held emits one with `false` before its [Disconnect].
     */
    public class HoldChange internal constructor(public val onHold: Boolean) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is HoldChange && onHold == other.onHold

        override fun hashCode(): Int = Objects.hash(onHold)

        override fun toString(): String = "HoldChange(onHold=$onHold)"
    }

    /** Something failed. It does not by itself mean the call ended; [Disconnect] says that. */
    public class Error internal constructor(public val error: FishAgentException) : ConversationEvent() {
        override fun equals(other: Any?): Boolean =
            other is Error && error == other.error

        override fun hashCode(): Int = Objects.hash(error)

        override fun toString(): String = "Error(error=$error)"
    }
}
