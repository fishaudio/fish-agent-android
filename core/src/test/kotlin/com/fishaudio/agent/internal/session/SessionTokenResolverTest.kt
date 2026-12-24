package com.fishaudio.agent.internal.session

import com.fishaudio.agent.SessionAuth
import com.fishaudio.agent.SessionOptions
import com.fishaudio.agent.internal.FakeHttp
import com.fishaudio.agent.internal.NOW_MS
import com.fishaudio.agent.internal.resolver
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the shared fixtures do not cover: the session token cases there are tokens passed in by the app. */
class SessionTokenResolverTest {
    @Test
    fun `a public agent's new token is not judged by the phone's clock`() = runTest {
        // The phone's clock runs an hour ahead: by it, the deadline the server has just set is long past.
        val deadline = Instant.ofEpochMilli(NOW_MS - 55 * 60_000L)
        val http = FakeHttp(
            body = """{"transport":"livekit","session_id":"sess-http","livekit_url":"wss://x","token":"t","expires_at":"$deadline"}""",
        )
        val token = resolver(http).resolve(SessionAuth.AgentId("agent-1"), SessionOptions())
        assertEquals("sess-http", token.sessionId)
    }
}
