package com.sdvsync.download

import com.sdvsync.cinderbox.CinderboxPaths
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivilegedGameDownloadRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun providerAndDigestSurviveRestartAndBlockDirectPromotionOrDiscard() {
        val privateRoot = temp.newFolder("private")
        val target = File(CinderboxPaths.GAME_FILES_DIR)
        val recovery = GameDownloadRecovery(privateRoot)
        recovery.beginPrivileged(target, "public", "windows", true, "SHIZUKU", "fixed-parent-key")
        recovery.bindSteamBuildId(123L)
        recovery.bindDepotManifestFingerprint("a".repeat(64))
        val stage = recovery.requireActiveStage(target)
        assertEquals(privateRoot.canonicalFile, stage.parentFile)
        recovery.bindDeploymentDigest("b".repeat(64))
        val reopened = GameDownloadRecovery(privateRoot)
        val saved = checkNotNull(reopened.pending())
        assertEquals("SHIZUKU", saved.deploymentProvider)
        assertEquals("fixed-parent-key", saved.deploymentRootKey)
        assertEquals("b".repeat(64), saved.deploymentDigest)
        assertTrue(saved.matches(target, "public", "windows", true))
        assertFalse(saved.matches(File(privateRoot, "other"), "public", "windows", true))
        assertTrue(runCatching { reopened.bindDeploymentDigest("c".repeat(64)) }.isFailure)
        assertTrue(runCatching { reopened.promoteStaged(target) }.isFailure)
        assertTrue(runCatching { reopened.discard() }.isFailure)
        assertTrue(stage.exists())
    }
}
