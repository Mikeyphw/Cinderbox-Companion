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
    @Test fun incompatibleQueueCannotClaimReadinessButIsConnected() {
        broker.enable(true)
        val incompatible = BridgeDiagnostics.fromWire("1.1.0", "4.5.2.0", "queue_signature_mismatch", "ready")
        assertNull(broker.poll("first", true, listOf(CommandSuggestion("help", "")), null, null, incompatible))
        assertTrue(broker.state.value.connected)
        assertFalse(broker.state.value.ready)
        assertFalse(broker.submit("help"))
        assertEquals(BridgeQueueStatus.QUEUE_SIGNATURE_MISMATCH, broker.state.value.diagnostics?.queue)
    }

    @Test fun catalogFailureClearsSuggestionsButDoesNotBlockCommandDelivery() {
        broker.enable(true)
        val supported = BridgeDiagnostics.fromWire("1.1.0", "4.5.2.0", "ready", "ready")
        broker.poll("first", true, listOf(CommandSuggestion("help", "")), null, null, supported)
        assertEquals(1, broker.state.value.suggestions.size)
        val unavailable = supported.copy(catalog = BridgeCatalogStatus.UNAVAILABLE)
        broker.poll("first", true, null, null, null, unavailable)
        assertTrue(broker.state.value.ready)
        assertTrue(broker.state.value.suggestions.isEmpty())
        assertTrue(broker.submit("help"))
        val request = requireNotNull(broker.poll("first", true, null, null, null, unavailable))
        assertEquals("help", request.command)
        assertNull(broker.poll("first", true, null, null, null, unavailable))
    }

    @Test fun invalidDiagnosticFieldsAreNotDisplayedAndFailClosed() {
        broker.enable(true)
        val bad = BridgeDiagnostics.fromWire("token-123", "/private/path", "ready", "ready")
        assertNull(bad.version)
        assertNull(bad.smapiAssembly)
        broker.poll("first", true, null, null, null, bad)
        assertFalse(broker.state.value.ready)
        assertFalse(bad.label.contains("token"))
        val future = BridgeDiagnostics.fromWire("2.0.0", "4.5.2.0", "arbitrary", "newstatus")
        broker.poll("first", true, null, null, null, future)
        assertFalse(broker.state.value.ready)
        assertEquals(BridgeQueueStatus.UNKNOWN, future.queue)
    }

    @Test fun diagnosticStateDoesNotLeakAcrossDisconnectOrRevocation() {
        broker.enable(true)
        val ready = BridgeDiagnostics.fromWire("1.1.0", "4.5.2.0", "ready", "pending")
        broker.poll("first", true, null, null, null, ready)
        assertNotNull(broker.state.value.diagnostics)
        time += 6000
        broker.expire()
        assertNull(broker.state.value.diagnostics)
        assertFalse(broker.state.value.connected)
        broker.poll("second", true, null, null, null, ready)
        broker.enable(false)
        assertNull(broker.state.value.diagnostics)
        assertFalse(broker.state.value.ready)
    }

    @Test fun receiptCorrelatesWithAcceptedCommandAndNeverReplays() {
        val ready = BridgeDiagnostics.fromWire("1.2.0", "4.5.2.0", "ready", "ready", "ready", "ready", "ready")
        broker.enable(true)
        broker.poll("first", true, null, null, null, ready)
        assertTrue(broker.submit("help"))
        val request = requireNotNull(broker.poll("first", true, null, null, null, ready))
        broker.poll("first", true, null, request.id, "queued", ready, "other", "callback_failed")
        assertTrue(broker.state.value.feedback.contains("Accepted by SMAPI queue"))
        broker.poll("first", true, null, null, null, ready, request.id, "callback_returned")
        assertTrue(broker.state.value.feedback.contains("callback returned"))
        assertTrue(broker.submit("help"))
        val next = requireNotNull(broker.poll("first", true, null, null, null, ready))
        broker.poll("first", true, null, next.id, "queued", ready, request.id, "callback_failed")
        assertTrue(broker.state.value.feedback.contains("Accepted by SMAPI queue"))
        broker.poll("first", true, null, null, null, ready, next.id, "parse_rejected")
        assertTrue(broker.state.value.feedback.contains("parser rejected"))
        assertNull(broker.poll("first", true, null, null, null, ready))
    }
}
