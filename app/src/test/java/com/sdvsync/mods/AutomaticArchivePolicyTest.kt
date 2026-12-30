package com.sdvsync.mods

import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.io.File

class AutomaticArchivePolicyTest {
    private fun mod(id: String, version: String = "1.0", listing: String? = null,
                    enabled: Boolean = true, deps: List<ModDependency> = emptyList(),
                    pack: ContentPackFor? = null) = InstalledMod(
        ModManifest(id, "Fixture", version, id, "", dependencies = deps,
            contentPackFor = pack, updateKeys = listOfNotNull(listing?.let { "Nexus:$it" })),
        if (enabled) id else ".$id", "/fixture/$id", enabled)

    private fun preview(vararg mods: InstalledMod, replacements: Set<String> = emptySet(),
                        provider: String = "DIRECT", warning: String? = null) =
        ModArchivePreview("a".repeat(64), mods.map {
            ModReviewChange(it.manifest.name, it.manifest.uniqueID, it.folderName,
                if (it.manifest.uniqueID in replacements) "REPLACE" else "ADD", 1, 0, 0)
        }, manifests = mods.map { it.manifest }, storageProvider = provider, inventoryWarning = warning)

    private fun check(p: ModArchivePreview, current: List<InstalledMod> = emptyList(),
                      source: String = "nexus", exact: Boolean = false, bound: DependencyFile? = null,
                      earlier: List<DependencyFile> = emptyList(), pins: Map<String, String> = emptyMap(),
                      invalid: Set<String> = emptySet()) =
        AutomaticArchivePolicy.check(p, current, source, "12", exact, bound, earlier, pins, invalid)

    @Test fun knownReplacementAndLocalImportDoNotNeedRoutineReview() {
        val old = mod("Author.Mod", listing = "12")
        val next = mod("Author.Mod", "2.0", "12")
        val p = preview(next, replacements = setOf("Author.Mod"))
        assertNull(check(p, listOf(old)))
        assertNull(check(p, listOf(old.copy(manifest = old.manifest.copy(updateKeys = emptyList()))), source = "local"))
        assertNotNull(check(p, listOf(old.copy(manifest = old.manifest.copy(updateKeys = listOf("Nexus:99"))))))
        assertNull(check(p, listOf(old.copy(manifest = old.manifest.copy(updateKeys = emptyList()))), exact = true))
        assertNotNull(check(p, listOf(old), pins = mapOf("author.mod" to "1.0")))
        assertNotNull(check(preview(old, replacements = setOf("Author.Mod")), listOf(next)))
    }

    @Test fun incomingBundleUsesProjectedGraphAndUnrelatedIssuesDoNotGate() {
        val host = mod("Host")
        val pack = mod("Pack", pack = ContentPackFor("Host", "1.0"))
        assertNull(check(preview(pack, host, warning = "unrelated invalid manifest"), invalid = setOf("unrelated")))
        assertTrue(check(preview(pack))!!.retryable)
        assertNotNull(check(preview(pack, host), invalid = setOf("host")))
        val disabled = host.copy(enabled = false, folderName = ".Host")
        val waiting = check(preview(pack), listOf(disabled))!!
        assertTrue(waiting.retryable)
        assertEquals(setOf("host"), waiting.enablePrerequisites)
        assertNull(check(preview(pack.copy(enabled = false, folderName = ".Pack"))))
        assertNull(check(preview(mod("Optional", deps = listOf(ModDependency("Missing", isRequired = false))))))
    }

    @Test fun dependencyIdentityAndEarlierPhysicalReadinessAreChecked() {
        val expected = DependencyFile("host", listOf("2.0"), "12", "34", "Host")
        val earlier = DependencyFile("base", emptyList(), "1", "2", "Base")
        val host = mod("Host", "2.0")
        assertNotNull(check(preview(mod("Other")), bound = expected))
        assertNotNull(check(preview(mod("Host", "1.0")), bound = expected))
        assertTrue(check(preview(host), bound = expected, earlier = listOf(earlier))!!.retryable)
        assertNull(check(preview(host), listOf(mod("Base")), bound = expected, earlier = listOf(earlier)))
        assertNotNull(check(preview(host, provider = "ROOT"), bound = expected))
    }

    @Test fun authorizedBacklogCanCommitWithoutConsumingBlockedHeadAndCannotReplay() {
        val root = Files.createTempDirectory("ux07-queue").toFile()
        try {
            val queue = ModReviewQueue(root)
            val archive = File(root, "test.zip").apply { writeText("fixture") }
            val scope = "a".repeat(64)
            val head = queue.enqueue(archive, "Parent", "local", "", autoScope = scope)
            val next = queue.enqueue(archive, "Parent", "local", "", autoScope = scope)
            val manual = queue.enqueue(archive, "Manual", "local", "")
            assertNotEquals(head.queueId, next.queueId)
            assertEquals(setOf(head, next), queue.automaticReceipts().toSet())
            queue.withAutomaticReceipt(next) {
                queue.disableAuto(next)
                queue.clearAutomatic(next)
            }
            assertEquals(head, queue.headReceipt())
            assertEquals(listOf(head), queue.automaticReceipts())
            assertThrows(IllegalStateException::class.java) { queue.withAutomaticReceipt(next) {} }
            queue.clear()
            assertEquals(manual, queue.headReceipt())
            val explicit = queue.authorizeInstall(manual, scope)
            assertTrue(explicit.explicitInstall)
            queue.disableAuto(explicit)
            assertTrue(queue.automaticReceipts().isEmpty())
        } finally { root.deleteRecursively() }
    }
}
