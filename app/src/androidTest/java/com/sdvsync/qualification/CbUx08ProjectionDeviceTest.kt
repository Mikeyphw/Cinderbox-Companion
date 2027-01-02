package com.sdvsync.qualification

import android.content.Context
import android.content.ContextWrapper
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.BuildConfig
import com.sdvsync.mods.*
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.ui.viewmodels.LocalLibraryProjection
import com.sdvsync.ui.viewmodels.ModFilter
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class CbUx08ProjectionDeviceTest {
    @Test fun productionProjectionAtScale() {
        CbUx08Evidence.enabled()
        for (size in CbUx08Fixtures.sizes) {
            val rows = CbUx08Fixtures.rows(size)
            val state = CbUx08Fixtures.state(rows)
            assertEquals(size, rows.size)
            if (size == 523) assertEquals(331, rows.count { it.manifest.contentPackFor != null })
            val variants = listOf(
                "projection_warm" to state,
                "projection_search" to state.copy(searchQuery = "author 17"),
                "projection_grouped" to state.copy(folderGrouping = LocalFolderGrouping.SORT, sortOrder = ModSortOrder.AUTHOR, groupBySort = true),
                "projection_collapsed" to state.copy(folderExpansion = FolderExpansion(false)),
                "projection_pending" to state.copy(pendingMembership = (0..3).associate { CbUx08Fixtures.id(it) to true }, filter = ModFilter.ENABLED)
            )
            val cache = LocalLibraryProjection.Cache()
            for ((metric, input) in variants) {
                val expected = LocalLibraryProjection.project(input)
                if (metric == "projection_warm") assertEquals(size, expected.folderProjection.visibleMods.size)
                if (metric == "projection_search") assertTrue(expected.mods.isNotEmpty() && expected.mods.size < size)
                if (metric == "projection_collapsed") assertTrue(expected.folderProjection.visibleMods.isEmpty())
                if (metric == "projection_pending") assertEquals(size, expected.mods.size)
                repeat(5) { LocalLibraryProjection.project(input, cache) }
                var result = expected
                val samples = List(100) {
                    CbUx08Evidence.elapsedUs { result = LocalLibraryProjection.project(input, cache) }
                }
                assertEquals(expected, result)
                CbUx08Evidence.samples(size, metric, samples, JSONObject()
                    .put("visible_rows", expected.folderProjection.visibleMods.size).put("projected_rows", expected.folderProjection.rows.size)
                    .put("lane", "production_projection_cpu_only"))
            }
            val desired = ProfileWorkspacePolicy.enabled(rows)
            val graph = RequiredDependencyGraph(rows)
            val root = CbUx08Fixtures.id(3)
            val closure = (0..3).map(CbUx08Fixtures::id).toSet()
            assertEquals(closure, graph.resolve(mapOf(root to true)).changes.keys)
            val gestures = List(100) {
                CbUx08Evidence.elapsedUs {
                    assertEquals(desired + closure, WorkspaceDeploymentPolicy.gesture(rows, desired, mapOf(root to true)))
                }
            }
            CbUx08Evidence.samples(size, "dependency_gesture_cpu", gestures, JSONObject().put("closure", closure.size))
            val profiles = List(30) {
                CbUx08Evidence.elapsedUs {
                    assertEquals(closure, WorkspaceDeploymentPolicy.difference(rows, desired + closure, graph).changes.keys)
                }
            }
            CbUx08Evidence.samples(size, "profile_difference_cpu", profiles, JSONObject().put("changed", closure.size))
            val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            CbUx08Evidence.emit(JSONObject().put("kind", "memory").put("size", size).put("lane", "projection")
                .put("pss_kib", mem.totalPss).put("java_used_bytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()))
        }
        CbUx08Evidence.emit(JSONObject().put("kind", "complete").put("lane", "projection"))
    }

    /** Explicit opt-in only. Isolated root, isolated journals and cache DB; no shared-storage game data. */
    @Test fun directFixtureWarmCacheAndScopedRenames() {
        CbUx08Evidence.enabled()
        assumeFalse("Use the ordinary debug test target for this app-private fixture", BuildConfig.CBNX_LAB)
        val real = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(real.cacheDir.toPath(), "cbux08-owned-").toFile()
        val context = object : ContextWrapper(real) {
            private val files = File(root, "files").apply { mkdirs() }
            private val noBackup = File(root, "no-backup").apply { mkdirs() }
            override fun getFilesDir(): File = files
            override fun getNoBackupFilesDir(): File = noBackup
            override fun getCacheDir(): File = root
        }
        val modsRoot = File(root, "Mods").apply { mkdirs() }
        val manager = ModFileManager(context, ModManifestParser(), modsRoot)
        try {
            val size = 523
            CbUx08Fixtures.rows(size).forEach { row ->
                val m = row.manifest
                val dir = File(modsRoot, row.folderName).apply { mkdirs() }
                val json = JSONObject().put("Name", m.name).put("Author", m.author).put("Version", m.version)
                    .put("UniqueID", m.uniqueID).put("Description", m.description)
                m.contentPackFor?.let { json.put("ContentPackFor", JSONObject().put("UniqueID", it.uniqueID)) }
                json.put("Dependencies", JSONArray(m.dependencies.map { JSONObject().put("UniqueID", it.uniqueID).put("IsRequired", it.isRequired) }))
                File(dir, "manifest.json").writeText(json.toString())
            }
            val cold = CbUx08Evidence.elapsedUs { assertEquals(size, manager.listInstalledModsForDisplay().size) }
            val afterCold = manager.inventoryWorkSnapshot()
            assertEquals(1L, afterCold.fullDisplay)
            assertEquals(size.toLong(), afterCold.directManifestReads)
            CbUx08Evidence.samples(size, "isolated_cold_inventory", listOf(cold), JSONObject()
                .put("full_display", afterCold.fullDisplay).put("manifest_reads", afterCold.directManifestReads)
                .put("manifest_read_bytes", afterCold.directManifestBytes))
            val warm = List(100) {
                CbUx08Evidence.elapsedUs { assertEquals(size, manager.warmDisplayInventory()!!.mods.size) }
            }
            assertEquals(afterCold, manager.inventoryWorkSnapshot())
            CbUx08Evidence.samples(size, "isolated_warm_cache", warm)
            val target = CbUx08Fixtures.id(size - 1)
            val scope = requireNotNull(manager.verifiedInventoryScope())
            val before = manager.inventoryWorkSnapshot()
            val renameSamples = mutableListOf<Long>()
            val previewSamples = mutableListOf<Long>()
            repeat(20) { iteration ->
                val current = requireNotNull(manager.cachedDisplayInventory()).mods
                val source = ModProfile("Fixture", ProfileWorkspacePolicy.enabled(current))
                val next = if (iteration % 2 == 0) source.enabledModIds - target else source.enabledModIds + target
                var preview: Pair<LoadoutPlan, List<com.sdvsync.mods.models.InstalledMod>>? = null
                previewSamples += CbUx08Evidence.elapsedUs { preview = manager.previewWorkspaceDeployment(source, next, scope) }
                val plan = requireNotNull(preview).first
                assertEquals(1, plan.preview.steps.size)
                renameSamples += CbUx08Evidence.elapsedUs {
                    assertEquals(1, manager.switchReviewedLoadout(plan, true, GameSessionObservation.NOT_OBSERVED))
                }
                assertEquals(iteration % 2 != 0, manager.cachedDisplayInventory()!!.mods.single { it.manifest.uniqueID == target }.enabled)
            }
            val delta = manager.inventoryWorkSnapshot() - before
            assertEquals(0L, delta.fullDisplay)
            assertEquals(0L, delta.scopedDisplay)
            assertEquals(0L, delta.strictInventory)
            assertEquals(0L, delta.catalogInventory)
            CbUx08Evidence.samples(size, "isolated_rename_preflight", previewSamples)
            CbUx08Evidence.samples(size, "isolated_rename_commit", renameSamples)
            CbUx08Evidence.emit(JSONObject().put("kind", "inventory_counters").put("size", size)
                .put("lane", "isolated_direct_rename").put("full_display", delta.fullDisplay)
                .put("scoped_display", delta.scopedDisplay).put("strict_inventory", delta.strictInventory)
                .put("catalog_inventory", delta.catalogInventory).put("direct_manifest_reads", delta.directManifestReads)
                .put("direct_manifest_bytes", delta.directManifestBytes).put("parsed_folder_reads", delta.parsedFolderReads)
                .put("scoped_witness_moves", delta.scopedWitnessMoves).put("prerequisite_witnesses", delta.prerequisiteWitnesses))
            CbUx08Evidence.emit(JSONObject().put("kind", "complete").put("lane", "isolated_direct"))
        } finally {
            try { manager.closeFixtureInventory() }
            finally { check(root.deleteRecursively()) { "Fixture cleanup failed" } }
        }
    }
}
