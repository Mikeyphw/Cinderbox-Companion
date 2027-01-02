package com.sdvsync.rootprofiles

import org.junit.Assert.*
import org.junit.Test

class NativeReleaseSpecTest {
    private fun fields(version: String) = mapOf(
        "native_apk" to "a".repeat(64), "native_version" to version,
        "native_commit" to "b".repeat(40), "native_tag" to "native-$version",
        "native_archive_sha" to "c".repeat(64), "native_core_name" to "StardewModdingAPI.dll",
        "native_core_sha" to "d".repeat(64)
    )

    @Test fun exactDualVersionContract() {
        for (version in listOf("4.5.2.5", "4.5.2.6"))
            assertEquals(version, NativeReleaseSpec.from(fields(version)).version)
        assertThrows(IllegalArgumentException::class.java) {
            NativeReleaseSpec.from(fields("4.5.2.4"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeReleaseSpec.from(fields("4.5.2.5") + ("native_core_name" to "../bad.dll"))
        }
    }

    @Test fun nativeLaunchRequiresExplicitBackendReceipt() {
        val result = RootProfileResult(0, mapOf("protocol" to "1", "session" to "ACTIVE", "launch" to "READY"), "")
        assertFalse(result.nativeLaunch)
        assertTrue(result.copy(fields = result.fields + ("activation" to "NATIVE")).nativeLaunch)
    }
}
