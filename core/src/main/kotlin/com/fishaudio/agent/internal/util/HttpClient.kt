package com.fishaudio.agent.internal.util

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async

internal class HttpResponse(val status: Int, val body: String)

/** The one HTTP call the SDK makes: creating a session for a public agent. A seam for tests. */
internal fun interface HttpClient {
    /**
     * @throws IOException when no response arrives.
     * @throws kotlinx.coroutines.CancellationException when the caller is cancelled, whatever the request was doing.
     */
    suspend fun post(url: String, headers: Map<String, String>, body: String): HttpResponse
}

/** `HttpURLConnection`, so the SDK adds no HTTP library to the app. */
internal class UrlConnectionHttpClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
) : HttpClient {
    @OptIn(DelicateCoroutinesApi::class)
    override suspend fun post(url: String, headers: Map<String, String>, body: String): HttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        // On purpose not a child of the caller, and its failure travels as a
        // value. A cancelled caller (a hangup) has to leave at once, with its
        // cancellation. A child would hold it until the blocked read returns,
        // which on Android 7 is not when the connection is closed, and the
        // IOException of the closed connection would then come out in place
        // of the cancellation.
        val request = GlobalScope.async(Dispatchers.IO) { runCatching { send(connection, headers, body) } }
        try {
            return request.await().getOrThrow()
        } catch (cancelled: CancellationException) {
            // A request that has not started yet is never sent.
            request.cancel()
            // Ends the blocked read where the system lets it. Elsewhere the
            // request runs into its timeout, with nobody waiting for it.
            connection.disconnect()
            throw cancelled
        }
    }

    private fun send(connection: HttpURLConnection, headers: Map<String, String>, body: String): HttpResponse =
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.doOutput = true
            for ((name, value) in headers) connection.setRequestProperty(name, value)
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            HttpResponse(status, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
}
