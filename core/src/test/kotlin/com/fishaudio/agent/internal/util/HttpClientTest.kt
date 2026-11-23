package com.fishaudio.agent.internal.util

import java.net.ServerSocket
import java.net.Socket
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real client over a real socket. Everything else tests with a fake one. */
class HttpClientTest {
    /**
     * A hangup while the session request is on its way cancels the caller.
     * Closing the connection makes the blocked read throw an IOException,
     * which must not come out in place of the cancellation: the start would
     * then fail with "could not reach the session endpoint".
     */
    @Test
    fun `a cancelled request ends as a cancellation, and at once`() = runBlocking {
        ServerSocket(0).use { server ->
            // Accepts the connection, reads nothing and never answers.
            val accepted = CompletableDeferred<Socket>()
            Thread { runCatching { accepted.complete(server.accept()) } }.apply { isDaemon = true }.start()

            val client = UrlConnectionHttpClient(readTimeoutMs = 60_000)
            val outcome = CompletableDeferred<Throwable?>()
            val call = launch(Dispatchers.Default) {
                try {
                    client.post("http://127.0.0.1:${server.localPort}/v1/agent/sessions", emptyMap(), "{}")
                    outcome.complete(null)
                } catch (error: Throwable) {
                    outcome.complete(error)
                }
            }
            val connection = withTimeout(10_000) { accepted.await() }

            val elapsed = measureTimeMillis { call.cancelAndJoin() }

            val error = outcome.await()
            assertTrue("Expected a CancellationException, got $error", error is CancellationException)
            assertTrue("Cancelling took $elapsed ms", elapsed < 10_000)
            connection.close()
        }
    }
}
