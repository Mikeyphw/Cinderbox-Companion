package com.sdvsync.qualification

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.*
import com.sdvsync.mods.models.*
import com.sdvsync.ui.viewmodels.ModManagerState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue

/** Deterministic synthetic catalog, no actual Stardew data or remote content. */
internal object CbUx08Fixtures {
    val sizes = listOf(523, 1000, 2000)
    fun enabled(i: Int) = i >= 4
    fun id(i: Int) = "fixture.mod${i.toString().padStart(4, '0')}"
    fun rows(size: Int): List<InstalledMod> {
        require(size in sizes)
        val frameworks = if (size == 523) 192 else size * 192 / 523
        return List(size) { i ->
            val folder = "Group${i % 11}/Nested${i % 5}/Tier${i % 3}/" +
                (if (enabled(i)) "" else ".") + "Mod${i.toString().padStart(4, '0')}"
            val dependencies = when (i) {
                1, 2 -> listOf(ModDependency(id(0)))
                3 -> listOf(ModDependency(id(1)), ModDependency(id(2)))
                else -> emptyList()
            }
            val manifest = ModManifest("Fixture mod ${i.toString().padStart(4, '0')}", "Author ${i % 73}", "1.0.0", id(i),
                "Synthetic qualification fixture", contentPackFor = if (i >= frameworks) ContentPackFor(id(4 + i % (frameworks - 4))) else null,
                dependencies = dependencies, updateKeys = if (i % 4 == 0) listOf("Nexus:${i + 1}") else emptyList())
            InstalledMod(manifest, folder, "/fixture/Mods/$folder", enabled(i),
                hasConfig = i % 3 == 0, localInstanceId = "fixture-$i")
        }
    }
    fun state(rows: List<InstalledMod>) = ModManagerState(installedMods = rows, folderScope = "fixture",
        isLoading = false, physicalCategories = InventoryIndexPolicy.parentCategories(rows.map { it.folderName }),
        searchFields = LocalSearchField.entries.toSet(),
        updates = rows.filterIndexed { i, _ -> i % 7 == 0 }.associate { mod ->
            mod.manifest.uniqueID to ModUpdateInfo(mod.manifest.uniqueID, mod.manifest.version, "2.0.0", null, "fixture")
        },
        compatibilityIssues = rows.filterIndexed { i, _ -> i % 29 == 0 }.map { mod ->
            ModCompatibilityIssue(mod.manifest.name, "Synthetic advisory", false, mod.manifest.uniqueID)
        })
}

/** Every record has a run identity and bounded payload; consumers cannot confuse partial/old runs. */
internal object CbUx08Evidence {
    private val args get() = InstrumentationRegistry.getArguments()
    fun enabled() {
        assumeTrue("CB-UX08 heavy benchmark requires explicit opt-in", args.getString("cbux08") == "true")
        require(runId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Provide a unique cbux08RunId" }
    }
    private val runId get() = args.getString("cbux08RunId").orEmpty()
    fun emit(record: JSONObject) {
        record.put("schema", 1).put("run_id", runId)
        val json = record.toString()
        check(json.length <= 3500)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("cbux08", json) })
    }
    fun samples(size: Int, metric: String, samples: List<Long>, meta: JSONObject = JSONObject()) {
        require(samples.isNotEmpty() && samples.all { it >= 0 })
        val chunks = samples.chunked(64)
        chunks.forEachIndexed { index, values ->
            emit(JSONObject().put("kind", "samples").put("size", size).put("metric", metric)
                .put("chunk", index).put("chunks", chunks.size).put("total", samples.size)
                .put("values", JSONArray(values)))
        }
        emit(JSONObject().put("kind", "metric_end").put("size", size).put("metric", metric)
            .put("total", samples.size).put("meta", meta))
    }
    fun elapsedUs(block: () -> Unit): Long {
        val start = System.nanoTime()
        block()
        return ((System.nanoTime() - start) / 1_000L).coerceAtLeast(0)
    }
}
