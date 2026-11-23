package com.fishaudio.agent

import java.util.Objects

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
    @FishAgentDsl
    public class Builder {
        public var currentTime: Boolean? = null

        public fun build(): SessionContext = SessionContext(this)
    }
}

/** Builds a [SessionContext]: `SessionContext { currentTime = false }`. */
public fun SessionContext(configure: SessionContext.Builder.() -> Unit = {}): SessionContext =
    SessionContext.Builder().apply(configure).build()
