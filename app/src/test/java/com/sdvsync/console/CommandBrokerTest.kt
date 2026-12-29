package com.sdvsync.console

import org.junit.Assert.*
import org.junit.Test

class CommandBrokerTest {
    private var time = 100L
    private val broker = CommandBroker { time }
    private fun poll(session: String = "first", ready: Boolean = true, id: String? = null, ack: String? = null) =
        broker.poll(session, ready, null, id, ack)

    @Test fun explicitEnableAndExactlyOnceDelivery() {
        assertNull(poll()); assertFalse(broker.submit("help"))
        broker.enable(true); assertNull(poll()); assertTrue(broker.submit("help")); assertFalse(broker.submit("debug"))
        val request = requireNotNull(poll()); assertEquals("help", request.command); assertNull(poll())
        assertNull(poll(id = "wrong", ack = "queued")); assertTrue(broker.state.value.busy)
        assertNull(poll(id = request.id, ack = "queued")); assertFalse(broker.state.value.busy)
        assertTrue(broker.state.value.feedback.contains("Accepted by SMAPI queue"))
    }
    @Test fun sessionChangeNeverReplaysAndTimeoutIsUncertain() {
        broker.enable(true); poll(); broker.submit("help"); assertNotNull(poll())
        assertNull(poll("second")); assertTrue(broker.state.value.feedback.contains("unknown"))
        broker.submit("help"); assertNotNull(poll("second")); time += 6000; broker.expire()
        assertFalse(broker.state.value.connected); assertTrue(broker.state.value.feedback.contains("unknown")); assertNull(poll("second"))
    }
    @Test fun pauseDisableAndInvalidCommands() {
        broker.enable(true); poll(ready = false); assertFalse(broker.submit("help")); poll()
        assertFalse(broker.submit("hello\nworld")); assertFalse(broker.submit("a".repeat(1025))); assertFalse(broker.submit(" "))
        assertTrue(broker.submit("help")); broker.enable(false); assertNull(poll()); assertFalse(broker.state.value.busy)
    }
}
