package com.fishaudio.agent.internal.transport

import android.content.Context
import com.fishaudio.agent.FishAgentErrorCode
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.internal.transport.livekit.LiveKitTransportPlugin
import kotlinx.coroutines.CoroutineScope

/**
 * The transports a call can use, by the name a session token gives in
 * `transport`. An app gets [builtIn]; tests build one from plugins of their own.
 */
internal class TransportRegistry(plugins: List<TransportPlugin>) {
    private val plugins: Map<String, TransportPlugin> = plugins.associateBy { it.name }

    init {
        require(this.plugins.size == plugins.size) {
            "Two transport plugins share a name: ${plugins.map { it.name }}"
        }
    }

    /**
     * The plugin that serves [name].
     *
     * @throws FishAgentException with [FishAgentErrorCode.UNSUPPORTED_TRANSPORT]
     * when there is none: the token names a transport newer than this SDK.
     */
    fun plugin(name: String): TransportPlugin = plugins[name] ?: throw FishAgentException(
        FishAgentErrorCode.UNSUPPORTED_TRANSPORT,
        "Session token uses transport \"$name\" which this SDK version does not " +
            "support; please upgrade the Fish Agent SDK",
    )

    companion object {
        /**
         * The transports that ship in the SDK. No other code outside a
         * plugin's package names the plugin; a test checks that.
         *
         * @param scope the main dispatcher's scope. Transports run on it.
         * @param now current time in epoch ms.
         */
        fun builtIn(context: Context, scope: CoroutineScope, now: () -> Long): TransportRegistry =
            TransportRegistry(listOf(LiveKitTransportPlugin(context, scope, now)))
    }
}
