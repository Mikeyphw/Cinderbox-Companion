package com.sdvsync.mods.api

import com.sdvsync.mods.ModDownloadAdmission
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NxmAdmissionDrainTest {
    private val time = 1794170000L
    private fun req(file: Int, expires: Long = time + 120) =
        NxmUriPolicy.Request("123", file.toString(), "synthetic-private-key", expires.toString())

    @Test fun batchSaturatesAndDrainsInExactFifoOrder() = runBlocking {
        val q = NxmAdmissionQueue()
        val order = mutableListOf<String>()
        val completed = mutableListOf<String>()
        for (file in 1..32) assertEquals(
            if (file == 1) NxmAdmissionQueue.Offer.START_WORKER else NxmAdmissionQueue.Offer.QUEUED,
            q.offer(req(file)))
        assertEquals(NxmAdmissionQueue.Offer.DUPLICATE, q.offer(req(1)))
        assertEquals(NxmAdmissionQueue.Offer.FULL, q.offer(req(33)))
        NxmAdmissionDrain(q, { NxmAdmissionDrain.Resolved("https://example.invalid/private", "Fixture") },
            { it.fileId }, { parsed, _, job ->
                assertEquals(parsed.fileId, job)
                order += parsed.fileId
                ModDownloadAdmission(job)
            }, { parsed, receipt ->
                assertEquals(parsed.fileId, receipt?.jobId)
                completed += parsed.fileId
            }, now = { time }).drain()
        assertEquals((1..32).map { it.toString() }, order)
        assertEquals(order, completed)
        assertTrue(q.state.value.waiting.isEmpty())
        assertNull(q.state.value.resolving)
        assertEquals(NxmAdmissionQueue.Offer.START_WORKER, q.offer(req(33)))
    }

    @Test fun expiryBeforeResolutionAfterLookupAndAfterPersistenceNeverDispatches() = runBlocking {
        val q = NxmAdmissionQueue()
        var now = time
        val resolved = mutableListOf<String>()
        val prepared = mutableListOf<String>()
        val completed = mutableListOf<Pair<String, String?>>()
        val dispatched = mutableListOf<String>()
        listOf(req(1, time), req(2, time + 1), req(3, time + 2), req(4, time + 120))
            .forEach { q.offer(it) }
        NxmAdmissionDrain(q, { parsed ->
            resolved += parsed.fileId
            if (parsed.fileId == "2") now = time + 1
            NxmAdmissionDrain.Resolved("https://example.invalid", "Fixture")
        }, { parsed ->
            prepared += parsed.fileId
            if (parsed.fileId == "3") now = time + 2
            parsed.fileId
        }, { parsed, _, job ->
            dispatched += parsed.fileId
            ModDownloadAdmission(job)
        }, { parsed, receipt -> completed += parsed.fileId to receipt?.reason },
            now = { now }).drain()
        assertEquals(listOf("2", "3", "4"), resolved)
        assertEquals(listOf("3", "4"), prepared)
        assertEquals(listOf("4"), dispatched)
        assertEquals(listOf("1" to null, "2" to null, "3" to "AUTH_EXPIRED", "4" to "ACCEPTED"), completed)
    }

    @Test fun missingApiKeyNetworkFailureAndTrackingRefusalDoNotStarveLaterFiles() = runBlocking {
        val q = NxmAdmissionQueue()
        (1..5).forEach { q.offer(req(it)) }
        val started = mutableListOf<String>()
        val outcomes = mutableListOf<Pair<String, String?>>()
        NxmAdmissionDrain(q, { parsed ->
            when (parsed.fileId) {
                "1" -> error("missing key: synthetic-private-key")
                "2" -> throw java.io.IOException("network https://example.invalid/private")
            }
            NxmAdmissionDrain.Resolved("https://example.invalid/private", "Fixture")
        }, { if (it.fileId == "3") null else it.fileId }, { parsed, _, job ->
            started += parsed.fileId
            if (parsed.fileId == "4") ModDownloadAdmission(reason = "STORAGE_UNAVAILABLE")
            else ModDownloadAdmission(job)
        }, { parsed, receipt -> outcomes += parsed.fileId to receipt?.reason },
            now = { time }).drain()
        assertEquals(listOf("4", "5"), started)
        assertEquals(listOf("1" to null, "2" to null, "3" to null,
            "4" to "STORAGE_UNAVAILABLE", "5" to "ACCEPTED"), outcomes)
        assertFalse(q.state.value.toString().contains("synthetic-private-key"))
        assertFalse(q.state.value.toString().contains("example.invalid"))
        assertFalse(req(1).toString().contains("synthetic-private-key"))
    }

    @Test fun uncertainNativeDispatchAndRecoveryWriteFailureReleaseQueue() = runBlocking {
        val q = NxmAdmissionQueue()
        (1..3).forEach { q.offer(req(it)) }
        val events = mutableListOf<NxmAdmissionDrain.Event>()
        val complete = mutableListOf<Pair<String, String?>>()
        NxmAdmissionDrain(q, { NxmAdmissionDrain.Resolved("https://example.invalid", "Fixture") },
            { it.fileId }, { parsed, _, job ->
                if (parsed.fileId == "1") error("uncertain native dispatch")
                ModDownloadAdmission(job)
            }, { parsed, receipt ->
                complete += parsed.fileId to receipt?.jobId
                if (parsed.fileId == "2") error("recovery persistence failed")
            }, { events += it }, { time }).drain()
        assertEquals(listOf("1" to null, "2" to "2", "3" to "3"), complete)
        assertEquals(3, events.count { it == NxmAdmissionDrain.Event.NXM_INFLIGHT_RELEASED })
        assertTrue(events.contains(NxmAdmissionDrain.Event.NXM_RECOVERY_COMPLETION_FAILED))
        assertTrue(q.state.value.recent.single { it.identity.fileId == "2" }.message.contains("verification"))
        assertEquals(NxmAdmissionQueue.Offer.START_WORKER, q.offer(req(4)))
    }
}
