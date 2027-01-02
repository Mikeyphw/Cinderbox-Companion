package com.sdvsync.mods

import com.sdvsync.mods.TransferNotificationPolicy.Action
import com.sdvsync.mods.TransferNotificationPolicy.Phase
import com.sdvsync.mods.TransferNotificationPolicy.Target
import org.junit.Assert.*
import org.junit.Test

class TransferNotificationPolicyTest {
    @Test fun onlyActiveAttemptCanPauseOrCancel() {
        val active = Target("job-a", "attempt-one", Phase.TRANSFER)
        assertTrue(TransferNotificationPolicy.permits(active, "job-a", "attempt-one", Action.PAUSE))
        assertTrue(TransferNotificationPolicy.permits(active, "job-a", "attempt-one", Action.CANCEL))
        assertFalse(TransferNotificationPolicy.permits(active, "job-b", "attempt-one", Action.CANCEL))
        assertFalse(TransferNotificationPolicy.permits(active, "job-a", "old-attempt", Action.CANCEL))
        assertFalse(TransferNotificationPolicy.permits(active, "job-a", "attempt-one", Action.RESUME))
    }
    @Test fun pauseRotatesCapabilityAndResumeRotatesAgain() {
        val paused = Target("job-a", "paused-token", Phase.PAUSED)
        assertFalse(TransferNotificationPolicy.permits(paused, "job-a", "attempt-one", Action.CANCEL))
        assertTrue(TransferNotificationPolicy.permits(paused, "job-a", "paused-token", Action.RESUME))
        assertTrue(TransferNotificationPolicy.permits(paused, "job-a", "paused-token", Action.CANCEL))
        assertFalse(TransferNotificationPolicy.permits(paused, "job-a", "paused-token", Action.PAUSE))
        val resumed = Target("job-a", "attempt-two", Phase.TRANSFER)
        assertFalse(TransferNotificationPolicy.permits(resumed, "job-a", "paused-token", Action.CANCEL))
        assertFalse(TransferNotificationPolicy.permits(resumed, "job-a", "attempt-one", Action.CANCEL))
    }
    @Test fun protectedAndStoppingPhasesHaveNoTransferControls() {
        for (phase in listOf(Phase.PROTECTED, Phase.STOPPING, Phase.IDLE)) {
            assertTrue(TransferNotificationPolicy.actions(phase).isEmpty())
            for (action in Action.entries) {
                assertFalse(TransferNotificationPolicy.permits(Target("job", "token", phase), "job", "token", action))
            }
        }
        assertTrue(TransferNotificationPolicy.promoted(Phase.TRANSFER))
        assertTrue(TransferNotificationPolicy.promoted(Phase.PROTECTED))
        assertFalse(TransferNotificationPolicy.promoted(Phase.PAUSED))
        assertFalse(TransferNotificationPolicy.promoted(Phase.STOPPING))
        assertFalse(TransferNotificationPolicy.promoted(Phase.IDLE))
    }
}
