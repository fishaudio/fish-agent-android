package com.fishaudio.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SessionTokenTest {
    @Test
    fun `reads a backend response as it is`() {
        val token = SessionToken.fromJson(
            """{"transport":"livekit","session_id":"sess-9","expires_at":"2099-01-01T00:00:00Z",
               "max_duration_seconds":1800,"livekit_url":"wss://x","token":"jwt","region":"ap"}""",
        )
        assertEquals("livekit", token.transport)
        assertEquals("sess-9", token.sessionId)
        assertEquals(1800, token.maxDurationSeconds)
        assertEquals("wss://x", token.livekitUrl)
        assertEquals("jwt", token.token)
    }

    @Test
    fun `refuses text that is not a session token`() {
        for (text in listOf("", "[]", "\"token\"", """{"session_id":"s"}""", """{"transport":"livekit"}""")) {
            assertThrows(text, IllegalArgumentException::class.java) { SessionToken.fromJson(text) }
        }
    }

    @Test
    fun `does not print the join token`() {
        val token = SessionToken.fromJson("""{"transport":"livekit","session_id":"s","token":"secret-jwt"}""")
        assertEquals(false, token.toString().contains("secret-jwt"))
    }
}
