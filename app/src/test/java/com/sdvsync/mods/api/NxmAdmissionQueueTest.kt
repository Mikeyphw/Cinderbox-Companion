package com.sdvsync.mods.api

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class NxmAdmissionQueueTest {
    private fun req(file: String, key: String = "synthetic-key") =
        NxmUriPolicy.Request("123", file, key, "1999999999")

    @Test fun fifoCapacityAndExactDuplicate() {
        val q = NxmAdmissionQueue(2)
        val a = req("1")
        val b = req("2")
        assertEquals(NxmAdmissionQueue.Offer.START_WORKER, q.offer(a))
        assertSame(a, q.next())
        assertEquals(NxmAdmissionQueue.Offer.DUPLICATE, q.offer(req("1", "new-key")))
        assertEquals(NxmAdmissionQueue.Offer.QUEUED, q.offer(b))
        assertEquals(NxmAdmissionQueue.Offer.FULL, q.offer(req("3")))
        q.finish(a, "failed")
        assertSame(b, q.next())
        q.finish(b, "accepted")
        assertNull(q.next())
        assertEquals(NxmAdmissionQueue.Offer.START_WORKER, q.offer(req("3")))
    }

    @Test fun failuresReleaseIdentityAndSnapshotHasNoAuthorization() {
        val q = NxmAdmissionQueue()
        val a = req("1", "never-publish-this")
        q.offer(a)
        assertFalse(q.state.value.toString().contains("never-publish-this"))
        assertSame(a, q.next())
        q.finish(a, "expired")
        assertEquals(NxmAdmissionQueue.Offer.QUEUED, q.offer(req("1", "fresh")))
        assertEquals("expired", q.state.value.recent.single().message)
        assertFalse(q.state.value.toString().contains("fresh"))
        val retry = q.next()!!
        q.finish(retry, "accepted")
        assertNull(q.next())
    }

    @Test fun concurrentOffersElectExactlyOneWorker() {
        val q = NxmAdmissionQueue(32)
        val executor = Executors.newFixedThreadPool(8)
        val go = CountDownLatch(1)
        try {
            val results = (1..32).map { id ->
                executor.submit<NxmAdmissionQueue.Offer> {
                    go.await()
                    q.offer(req(id.toString()))
                }
            }
            go.countDown()
            val offered = results.map { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(1, offered.count { it == NxmAdmissionQueue.Offer.START_WORKER })
            assertEquals(31, offered.count { it == NxmAdmissionQueue.Offer.QUEUED })
            val seen = mutableSetOf<String>()
            while (true) {
                val next = q.next() ?: break
                assertTrue(seen.add(next.fileId))
                q.finish(next, "accepted")
            }
            assertEquals(32, seen.size)
        } finally {
            executor.shutdownNow()
        }
    }
}
