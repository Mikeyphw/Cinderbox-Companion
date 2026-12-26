package com.sdvsync.mods.api

import com.sdvsync.mods.ModDownloadRecord
import com.sdvsync.mods.api.NxmRecoveryPolicy.Phase
import com.sdvsync.mods.api.NxmRecoveryPolicy.Row
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class NxmRecoveryPolicyTest {
    private fun row(file: String = "456", phase: Phase = Phase.WAITING) =
        Row(UUID.randomUUID().toString(), "123", file, phase)

    private fun native(row: Row, source: String = "nexus", file: String = row.fileId,
                       mod: String = row.modId, id: String = row.id) =
        ModDownloadRecord(id, "Synthetic", source, mod, file, "INTERRUPTED", 0, 0, 1, 1, "")

    @Test fun killedBeforeDispatchRequiresFreshAuthorization() {
        val waiting = row()
        val result = NxmRecoveryPolicy.reconcile(listOf(waiting), emptyList()).single()
        assertEquals(waiting.copy(phase = Phase.REAUTH_REQUIRED), result)
        assertNotNull(NxmRecoveryPolicy.begin(listOf(result), row()))
    }

    @Test fun killedDuringDispatchOnlyExactReceiptCanResolveUncertainty() {
        val dispatching = row(phase = Phase.DISPATCHING)
        for (wrong in listOf(emptyList(), listOf(native(dispatching, file = "999")),
            listOf(native(dispatching, source = "other")), listOf(native(dispatching, mod = "987")),
            listOf(native(dispatching, id = UUID.randomUUID().toString())))) {
            val result = NxmRecoveryPolicy.reconcile(listOf(dispatching), wrong).single()
            assertEquals(Phase.VERIFY_REQUIRED, result.phase)
            assertNull(NxmRecoveryPolicy.begin(listOf(result), row()))
        }
        assertEquals(Phase.RECORDED,
            NxmRecoveryPolicy.reconcile(listOf(dispatching), listOf(native(dispatching))).single().phase)
    }

    @Test fun refusedDispatchAndMissingReceiptAreDifferent() {
        val dispatching = row(phase = Phase.DISPATCHING)
        assertEquals(Phase.REFUSED, NxmRecoveryPolicy.complete(dispatching, emptyList(), true).phase)
        assertEquals(Phase.VERIFY_REQUIRED, NxmRecoveryPolicy.complete(dispatching, emptyList(), false).phase)
        assertEquals(Phase.VERIFY_REQUIRED, NxmRecoveryPolicy.complete(dispatching,
            listOf(native(dispatching, file = "999")), true).phase)
        assertEquals(Phase.RECORDED, NxmRecoveryPolicy.complete(dispatching,
            listOf(native(dispatching)), false).phase)
    }

    @Test fun fullLedgerPreservesUnresolvedRows() {
        val full = (1..64).map { row(it.toString(), Phase.REAUTH_REQUIRED) }
        assertNull(NxmRecoveryPolicy.begin(full, row("999")))
        val withHistory = full.dropLast(1) + full.last().copy(phase = Phase.RECORDED)
        val updated = NxmRecoveryPolicy.begin(withHistory, row("999"))!!
        assertEquals(64, updated.size)
        assertTrue(updated.containsAll(full.dropLast(1)))
    }

    @Test fun corruptIdentityAndDuplicateRowsFailClosed() {
        val a = row()
        assertFalse(NxmRecoveryPolicy.validRows(listOf(a, row())))
        assertFalse(NxmRecoveryPolicy.validRows(listOf(a.copy(fileId = "0"))))
        assertFalse(NxmRecoveryPolicy.validRows(listOf(a.copy(id = "not-a-uuid"))))
        assertNull(NxmRecoveryPolicy.begin(listOf(a), row()))
        val queue = NxmAdmissionQueue()
        assertEquals(NxmAdmissionQueue.Offer.TRACKING_REFUSED,
            queue.offer(NxmUriPolicy.Request("123", "456", "secret", "1999999999")) { false })
        assertTrue(queue.state.value.waiting.isEmpty())
        assertNull(queue.state.value.resolving)
    }
}
