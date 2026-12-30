package com.sdvsync.sync

import org.junit.Assert.*
import org.junit.Test

class SyncConflictPolicyTest {
    @Test fun equalProgressDifferentBytesAndNewerDestinationNeedChoice() {
        val p = SyncConflictPolicy
        assertNotNull(p.reason(SyncPreviewDirection.PULL, SyncDirection.SKIP, true, true))
        assertNotNull(p.reason(SyncPreviewDirection.PULL, SyncDirection.PUSH, true, true))
        assertNotNull(p.reason(SyncPreviewDirection.PUSH, SyncDirection.PULL, true, true))
        assertNotNull(p.reason(SyncPreviewDirection.PUSH, SyncDirection.PUSH, true, false))
        assertNull(p.reason(SyncPreviewDirection.PULL, SyncDirection.PULL, true, true))
        assertNull(p.reason(SyncPreviewDirection.PUSH, SyncDirection.CONFLICT, false, false))
    }

    @Test fun witnessBindsBytesCloudAccountProviderAndPresence() {
        val cloud = listOf(CloudFileStamp("farm", 1, "a".repeat(40), 1, "root/farm/farm"))
        fun witness(local: String = "x", scope: String = "provider", present: Boolean = true,
                    account: Long = 1L, remote: List<CloudFileStamp> = cloud) =
            SyncConflictWitness.capture("farm", scope, present, account, mapOf("farm" to local.toByteArray()), remote)
        assertEquals(witness(), witness())
        assertNotEquals(witness(), witness(local = "y"))
        assertNotEquals(witness(), witness(scope = "other"))
        assertNotEquals(witness(), witness(present = false))
        assertNotEquals(witness(), witness(account = 2L))
        assertNotEquals(witness(), witness(remote = listOf(cloud.single().copy(timestamp = 2))))
    }
}
