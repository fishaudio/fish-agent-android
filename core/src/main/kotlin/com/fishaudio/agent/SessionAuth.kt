package com.fishaudio.agent

import com.fishaudio.agent.internal.util.JsonValues
import com.fishaudio.agent.internal.util.string
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * How a call gets its session. Not sealed, so another way can be added in a
 * minor release.
 */
public abstract class SessionAuth internal constructor() {
    /**
     * A session token your backend created with your API key. The recommended
     * way for apps: your backend decides who may call, and no key ships in the app.
     */
    public class Token(public val sessionToken: SessionToken) : SessionAuth()

    /**
     * A public agent, by its ID. The SDK creates the session itself, without a
     * key. Anyone with the ID can start sessions, billed to the agent's owner.
     */
    public class AgentId(public val agentId: String) : SessionAuth()
}

/**
 * What your backend gets back from `POST /v1/agent/sessions`. Pass the
 * response body to [fromJson] as it is. Do not pick fields out of it.
 *
 * Only [sessionId] is readable. How the call connects (the transport, its
 * address and its credentials) and the session's limits stay inside the SDK,
 * so another transport can come without this class changing. Your backend
 * has the whole response if the app needs more of it.
 */
public class SessionToken internal constructor(
    /**
     * Kept as text. A transport this SDK version does not know fails the start
     * with [FishAgentErrorCode.UNSUPPORTED_TRANSPORT], which tells the user to
     * upgrade, instead of failing to parse.
     */
    internal val transport: String,
    public val sessionId: String,
    /** The deadline to join, in ISO 8601. Not the length of the call. */
    internal val expiresAt: String? = null,
    internal val maxDurationSeconds: Int? = null,
    internal val livekitUrl: String? = null,
    internal val token: String? = null,
) {
    override fun toString(): String = "SessionToken(transport=$transport, sessionId=$sessionId)"

    public companion object {
        /**
         * Reads the JSON your backend returned. Fields this SDK does not know are ignored.
         *
         * @throws IllegalArgumentException when the text is not a JSON object
         * or has no `transport` or `session_id`.
         */
        @JvmStatic
        public fun fromJson(json: String): SessionToken {
            val body = JsonValues.parseObject(json)
                ?: throw IllegalArgumentException("A session token must be a JSON object")
            return SessionToken(
                transport = body.string("transport")
                    ?: throw IllegalArgumentException("The session token has no `transport`"),
                sessionId = body.string("session_id")
                    ?: throw IllegalArgumentException("The session token has no `session_id`"),
                expiresAt = body.string("expires_at"),
                maxDurationSeconds = (body["max_duration_seconds"] as? JsonPrimitive)
                    ?.takeUnless { it.isString }?.intOrNull,
                livekitUrl = body.string("livekit_url"),
                token = body.string("token"),
            )
        }
    }
}
