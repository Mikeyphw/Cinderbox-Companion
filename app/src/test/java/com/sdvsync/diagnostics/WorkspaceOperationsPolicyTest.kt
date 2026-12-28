package com.sdvsync.diagnostics

import org.junit.Assert.*
import org.junit.Test

class WorkspaceOperationsPolicyTest {
    @Test fun queueAndRecoveryUseExplicitDestinations() {
        val evidence = OperationCenterEvidence(setOf("save_restore", "mod_organization"), true,
            listOf("QUEUED", "PAUSED", "REVIEW_REQUIRED", "INSTALLED", "CANCELLED"), 2, 3)
        val legacy = OperationCenterPolicy.build("IDLE", "IDLE", false, false, false,
            true, evidence.journals, listOf("CONFLICT"))
        val cards = WorkspaceOperationsPolicy.build(legacy, evidence, mapOf(WorkspaceActivityKind.SAVE_RESTORE to 1))
            .associateBy { it.card.id }
        assertEquals(CenterStatus.ACTIVE, cards.getValue("mod_queue_active").card.status)
        assertEquals(CenterStatus.ACTION_REQUIRED, cards.getValue("mod_queue_attention").card.status)
        assertEquals(CenterStatus.COMPLETED, cards.getValue("mod_queue_history").card.status)
        assertEquals(OperationDestination.QUEUE, cards.getValue("mod_review").destination)
        assertEquals(OperationDestination.DEPENDENCIES, cards.getValue("dependency_queue").destination)
        assertEquals(OperationDestination.SAVE_BACKUPS, cards.getValue("save_restore").destination)
        assertEquals(OperationDestination.SYNC_LOG, cards.getValue("sync").destination)
        assertEquals(OperationArea.LOCAL, cards.getValue("mod_organization").area)
        assertEquals(CenterStatus.ACTIVE, cards.getValue("live_save_restore").card.status)
    }

    @Test fun unavailableEvidenceIsNotEmptySuccess() {
        val evidence = OperationCenterEvidence(emptySet(), false)
        val cards = WorkspaceOperationsPolicy.build(emptyList(), evidence, emptyMap())
        assertEquals(setOf("mod_queue_unavailable", "mod_review", "dependency_queue"), cards.map { it.card.id }.toSet())
        assertTrue(cards.all { it.card.status == CenterStatus.ACTION_REQUIRED })
    }

    @Test fun referenceCountAndIdempotentClose() {
        val first = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_BULK)
        val second = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_BULK)
        try {
            assertEquals(2, WorkspaceActivity.active.value.getValue(WorkspaceActivityKind.MOD_BULK))
            first.close()
            first.close()
            assertEquals(1, WorkspaceActivity.active.value.getValue(WorkspaceActivityKind.MOD_BULK))
        } finally {
            first.close()
            second.close()
        }
        assertFalse(WorkspaceActivity.active.value.containsKey(WorkspaceActivityKind.MOD_BULK))
    }
}
