package com.fishaudio.agent.example

import com.fishaudio.agent.SessionToken
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How one call gets its session. */
sealed class SessionSource {
    /**
     * What an app of your own does. A backend of yours creates the session
     * with your API key and returns the response unchanged, so the app never
     * holds the key.
     */
    class Backend(val url: String) : SessionSource()

    /** A public agent needs no backend: the SDK creates the session itself from the agent's ID. */
    class PublicAgent(val agentId: String, val serverUrl: String?, val origin: String?) : SessionSource()

    /**
     * For testing only. The app holds an API key and creates the session
     * itself, the way a backend would, so a test build makes calls with
     * nothing else running. Anyone who has the APK can read the key.
     */
    class ApiKey(val key: String, val agentId: String, val serverUrl: String?) : SessionSource()
}

/** Your backend creates the session with your API key and returns the response unchanged. */
suspend fun fetchSessionToken(source: SessionSource.Backend, parameters: SessionParameters): SessionToken =
    SessionToken.fromJson(
        postJson(source.url, parameters.toBackendRequest().toString(), who = "The token backend"),
    )

/** What a backend does with the key: `POST /v1/agent/sessions`. Here only for test builds. */
suspend fun createSession(source: SessionSource.ApiKey, parameters: SessionParameters): SessionToken {
    require(source.key.isNotEmpty()) { "There is no API key. Type one in the settings, or build the app with one." }
    require(source.agentId.isNotEmpty()) { "There is no agent ID. Type one in the settings, or build the app with one." }
    val server = (source.serverUrl ?: "https://api.fish.audio").removeSuffix("/")
    return SessionToken.fromJson(
        postJson(
            "$server/v1/agent/sessions",
            parameters.toRequest(source.agentId).toString(),
            who = "The Fish API",
            headers = mapOf("Authorization" to "Bearer ${source.key}"),
        ),
    )
}

/** The answer's body. Throws when the answer is not a success, with what [who] answered. */
private suspend fun postJson(
    url: String,
    body: String,
    who: String,
    headers: Map<String, String> = emptyMap(),
): String = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("Content-Type", "application/json")
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toByteArray()) }
        val status = connection.responseCode
        val answer = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        check(status in 200..299) { "$who answered HTTP $status: $answer" }
        answer
    } finally {
        connection.disconnect()
    }
}
