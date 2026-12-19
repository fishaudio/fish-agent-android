package com.fishaudio.agent.internal.transport

import com.fishaudio.agent.FishAgentErrorCode
import com.fishaudio.agent.FishAgentException
import com.fishaudio.agent.internal.FakeTransportPlugin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportRegistryTest {
    @Test
    fun `finds a plugin by the transport name it serves`() {
        val first = FakeTransportPlugin("first")
        val second = FakeTransportPlugin("second")
        val registry = TransportRegistry(listOf(first, second))
        assertSame(first, registry.plugin("first"))
        assertSame(second, registry.plugin("second"))
    }

    @Test
    fun `a name no plugin serves is an unsupported transport`() {
        val registry = TransportRegistry(listOf(FakeTransportPlugin("first")))
        val error = runCatching { registry.plugin("carrier-pigeon") }.exceptionOrNull() as FishAgentException
        assertEquals(FishAgentErrorCode.UNSUPPORTED_TRANSPORT, error.code)
        assertTrue(error.message, "\"carrier-pigeon\"" in error.message!!)
        assertTrue("the message tells the user to upgrade: ${error.message}", "upgrade" in error.message!!)
    }

    @Test
    fun `names are exact`() {
        val registry = TransportRegistry(listOf(FakeTransportPlugin("first")))
        for (name in listOf("First", "first ", "")) {
            val error = runCatching { registry.plugin(name) }.exceptionOrNull()
            assertTrue("\"$name\" must not match", error is FishAgentException)
        }
    }

    @Test
    fun `two plugins cannot serve the same name`() {
        val error = runCatching { TransportRegistry(listOf(FakeTransportPlugin("same"), FakeTransportPlugin("same"))) }
            .exceptionOrNull()
        assertTrue("$error", error is IllegalArgumentException)
    }
}
