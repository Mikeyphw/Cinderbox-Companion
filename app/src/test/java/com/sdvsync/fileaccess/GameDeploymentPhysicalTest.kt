package com.sdvsync.fileaccess

import java.io.*
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Cache/temp fixtures only; never invokes root, Shizuku or the real Cinderbox path. */
class GameDeploymentPhysicalTest {
    @get:Rule val temp = TemporaryFolder()
    private data class Fixture(val target: File, val source: File, val token: String,
                               val key: String, val hash: String, val engine: GameDeploymentPhysical)
    private fun fixture(): Fixture {
        val desktop = temp.newFolder("desktop")
        val source = temp.newFolder("source")
        val token = UUID.randomUUID().toString()
        File(source, GameDeploymentPhysical.MARKER).writeText(token)
        File(source, "Stardew Valley.dll").writeText("synthetic game bytes")
        File(source, "Content").mkdir()
        File(source, "Content/synthetic.xnb").writeText("fixture")
        val target = File(desktop, "GameFiles")
        val engine = GameDeploymentPhysical(target)
        return Fixture(target, source, token, engine.identity(), GameDeploymentPhysical.digest(source), engine)
    }
    private fun bytes(source: File): ByteArray = ByteArrayOutputStream().also { sink ->
        DataOutputStream(sink).use { ArchiveWire.writeTree(it, source, ArchiveWire.Budget(GameDeploymentPhysical.MAX_BYTES)) }
    }.toByteArray()
    private fun input(bytes: ByteArray) = DataInputStream(ByteArrayInputStream(bytes))

    @Test fun publishesExactTreeAndReconcilesLostReply() {
        val f = fixture()
        assertEquals(0, f.engine.status(f.key, f.token, f.hash))
        f.engine.publish(f.key, f.token, f.hash, input(bytes(f.source))) {}
        assertEquals(2, f.engine.status(f.key, f.token, f.hash))
        assertEquals(f.hash, GameDeploymentPhysical.digest(f.target))
        assertTrue(f.engine.published(f.key, f.token, f.hash))
        assertTrue(runCatching { f.engine.publish(f.key, f.token, f.hash, input(bytes(f.source))) {} }.isFailure)
    }

    @Test fun completeStageSurvivesInterruptionBeforeRename() {
        val f = fixture()
        assertTrue(runCatching {
            f.engine.publish(f.key, f.token, f.hash, input(bytes(f.source))) { error("interrupted") }
        }.isFailure)
        assertFalse(f.target.exists())
        assertEquals(1, f.engine.status(f.key, f.token, f.hash))
        f.engine.publish(f.key, f.token, f.hash, null) {}
        assertTrue(f.engine.published(f.key, f.token, f.hash))
    }

    @Test fun truncatedTransferIsPreservedAndRetryPublishesOnlyVerifiedBytes() {
        val f = fixture()
        val wire = bytes(f.source)
        assertTrue(runCatching { f.engine.publish(f.key, f.token, f.hash, input(wire.copyOf(wire.size - 3))) {} }.isFailure)
        assertFalse(f.target.exists())
        assertEquals(3, f.engine.status(f.key, f.token, f.hash))
        f.engine.publish(f.key, f.token, f.hash, input(wire), retryPartial = true) {}
        assertTrue(File(f.target.parentFile, ".GameFiles.cinderbox-privileged-partial-${f.token}").isDirectory)
        assertTrue(f.engine.published(f.key, f.token, f.hash))
    }

    @Test fun refusesExistingTargetUnknownStageAndWrongParent() {
        val f = fixture()
        assertTrue(runCatching { f.engine.status("wrong", f.token, f.hash) }.isFailure)
        val foreign = File(f.target.parentFile, ".GameFiles.cinderbox-m24-stage-${f.token}")
        foreign.mkdir(); File(foreign, "foreign").writeText("untouched")
        assertTrue(runCatching { f.engine.status(f.key, f.token, f.hash) }.isFailure)
        assertEquals("untouched", File(foreign, "foreign").readText())
        f.target.mkdir()
        File(f.target, "existing").writeText("original")
        assertTrue(runCatching { f.engine.publish(f.key, f.token, f.hash, input(bytes(f.source))) {} }.isFailure)
        assertEquals("original", File(f.target, "existing").readText())
    }

    @Test fun targetCollisionBetweenStagingAndPublicationIsNotOverwritten() {
        val f = fixture()
        assertTrue(runCatching {
            f.engine.publish(f.key, f.token, f.hash, input(bytes(f.source))) {
                f.target.mkdir(); File(f.target, "user-file").writeText("existing")
            }
        }.isFailure)
        assertEquals("existing", File(f.target, "user-file").readText())
    }

    @Test fun changedPublishedBytesRefuseReconciliation() {
        val f = fixture()
        f.engine.publish(f.key, f.token, f.hash, input(bytes(f.source))) {}
        File(f.target, "Stardew Valley.dll").writeText("changed")
        assertTrue(runCatching { f.engine.published(f.key, f.token, f.hash) }.isFailure)
    }
}
