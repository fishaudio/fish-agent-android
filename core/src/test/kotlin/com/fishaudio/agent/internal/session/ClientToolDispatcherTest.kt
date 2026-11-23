package com.fishaudio.agent.internal.session

import org.junit.Assert.assertEquals
import org.junit.Test

class ClientToolDispatcherTest {
    @Test
    fun `the timeout margin is the smaller of one second and ten percent`() {
        assertEquals(29_000L, ClientToolDispatcher.timeoutFor(30_000.0, 15_000))
        assertEquals(4_500L, ClientToolDispatcher.timeoutFor(5_000.0, 15_000))
        assertEquals(15_000L, ClientToolDispatcher.timeoutFor(null, 15_000))
        assertEquals(15_000L, ClientToolDispatcher.timeoutFor(Double.POSITIVE_INFINITY, 15_000))
        assertEquals(15_000L, ClientToolDispatcher.timeoutFor(-1.0, 15_000))
    }
}
