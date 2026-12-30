package com.sdvsync.mods

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceDeploymentCodecDeviceTest {
    @Test fun restartRestoresDesiredSelectionUndoScopeAndErrors() {
        val draft = WorkspaceDeployment("generation-C", "root-provider-key",
            WorkspaceDesired("profile-C", mapOf("profile-C" to setOf("missing.mod", "base.mod"),
                "profile-B" to setOf("other.mod"))),
            WorkspaceDesired("profile-B", mapOf("profile-B" to setOf("old.mod", "dependency.mod"))),
            applyRequested = true, error = "Missing required mod", requiresReconcile = true,
            rowErrors = mapOf("missing.mod" to "Missing required mod"), deleteProfileId = "profile-A")
        assertEquals(draft, WorkspaceDeployment.decode(draft.encode()))
        assertEquals(draft.copy(applyRequested = false, error = null, rowErrors = emptyMap()),
            WorkspaceDeployment.decode(draft.copy(applyRequested = false, error = null,
                rowErrors = emptyMap()).encode()))
    }
}
