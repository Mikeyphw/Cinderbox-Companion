package com.sdvsync.rootprofiles

import org.junit.Assert.*
import org.junit.Test

class RootProfileClientTest {
    @Test fun allOperationsUseKernelSuMountMasterAndFixedModulePath() {
        for (action in RootProfileAction.values()) {
            assertEquals(listOf("/system/bin/su", "-M", "-c",
                "/system/bin/sh /data/adb/modules/cinderbox_companion_root04/bin/cbroot04 " + action.command),
                rootProfileCommand(action))
        }
    }

    @Test fun privateStorageRefusalDoesNotSuggestPermissionRepair() {
        val result = RootProfileResult(2, mapOf("protocol" to "1", "error" to "APP_PARENT"), "")
        assertFalse(result.success)
        assertTrue(result.description.contains("No permissions were changed"))
    }
}
