package com.sdvsync.mods

import java.util.Locale

data class ModFileOwner(val mod: ModHealthEntry, val relative: String, val bytes: Long) {
    val path: String get() = "${mod.path}/$relative"
}
data class AssetPatch(val mod: ModHealthEntry, val source: String, val index: Int, val action: String,
                      val target: String, val entries: Set<String>?, val conditional: Boolean)
data class ConflictFinding(val kind: String, val subject: String, val explanation: String,
                           val owners: List<ModHealthEntry>, val paths: List<String>, val guidance: String)
data class ConflictScan(val root: String, val entries: List<ModHealthEntry>, val files: List<ModFileOwner>,
                        val findings: List<ConflictFinding>, val complete: Boolean,
                        val unresolved: Int, val omitted: Int, val hashedBytes: Long,
                        val scannedAt: Long = System.currentTimeMillis())
data class ConflictLogEvidence(val finding: SmapiLogFinding, val source: String?, val owners: List<ModHealthEntry>)

internal object ModConflictPolicy {
    fun key(value: String) = value.lowercase(Locale.ROOT)
    fun differentOwners(mods: List<ModHealthEntry>) = mods.map { it.path }.distinct().size > 1
    fun owners(files: List<ModFileOwner>) = files.map { it.mod }.distinctBy { it.path }.sortedBy { it.path }

    fun duplicate(digest: String, files: List<ModFileOwner>): ConflictFinding? {
        val mods = owners(files)
        if (mods.size < 2) return null
        return ConflictFinding("IDENTICAL_PAYLOAD", digest.take(12),
            "Identical SHA-256 content in separate mod folders (${files.first().bytes} bytes). Shared libraries and bundled assets may be intentional.",
            mods, files.map { it.path }.sorted(),
            "Compare the original archives and manifests. Do not delete shared files based on equality alone; keep each mod's private assets intact.")
    }

    fun library(name: String, files: List<ModFileOwner>): ConflictFinding? {
        val mods = owners(files)
        if (mods.size < 2) return null
        return ConflictFinding("DLL_NAME", name,
            "Multiple enabled mods contain a DLL of the same filename. This is not proof of the same assembly identity or a loader conflict.",
            mods, files.map { it.path }.sorted(),
            "Check the SMAPI log for assembly/load errors and the authors' compatibility notes. Do not remove bundled dependencies indiscriminately.")
    }

    /** A shared target is only a static observation; conditions, order and runtime tokens are not evaluated. */
    fun asset(target: String, patches: List<AssetPatch>): ConflictFinding? {
        val mods = patches.map { it.mod }.distinctBy { it.path }.sortedBy { it.path }
        if (mods.size < 2) return null
        val loads = patches.filter { it.action == "load" }
        val competingLoad = differentOwners(loads.map { it.mod })
        // For EditData, entry keys are conservative (field edits to the same entry
        // may still be compatible); a null scope means the edit could not be bounded.
        val byEntry = mutableMapOf<String, String>()
        var overlappingEntry = false
        for (patch in patches.filter { it.action == "editdata" }) {
            patch.entries?.forEach { entry ->
                val old = byEntry.putIfAbsent(entry, patch.mod.path)
                if (old != null && old != patch.mod.path) overlappingEntry = true
            }
        }
        val disjoint = patches.all { it.action == "editdata" && it.entries != null } && !overlappingEntry
        val kind = when {
            competingLoad -> "COMPETING_LOAD"
            overlappingEntry -> "DATA_ENTRY_OVERLAP"
            disjoint -> "SHARED_DATA_TARGET"
            else -> "SHARED_ASSET_TARGET"
        }
        val detail = when (kind) {
            "COMPETING_LOAD" -> "Several enabled packs declare Load for this target."
            "DATA_ENTRY_OVERLAP" -> "Enabled packs declare edits to at least one common data entry key."
            "SHARED_DATA_TARGET" -> "Enabled packs declare edits to different statically identified data keys."
            else -> "Enabled packs declare changes to the same asset; effective edit regions or order are not established."
        }
        val conditions = if (patches.any { it.conditional }) " At least one patch has conditions." else ""
        return ConflictFinding(kind, target, "$detail$conditions Conditions, priority and runtime tokens may change the result.",
            mods, patches.map { "${it.source} · Changes[${it.index}]" }.distinct().sorted(),
            "Inspect the listed content.json/include entries and configuration. Check Content Patcher warnings and compatibility notes; choose changes manually, then rescan and test with a fresh SMAPI log.")
    }

    private val bracketSource = Regex("""^\s*\[\s*\d{1,2}:\d{2}:\d{2}(?:\.\d+)?\s+(?:ERROR|WARN(?:ING)?)\s+([^\]]{1,160})]""", RegexOption.IGNORE_CASE)
    private val separatedSource = Regex("""^\s*\d{1,2}:\d{2}:\d{2}(?:\.\d+)?\s*\t\s*(?:ERROR|WARN(?:ING)?)\s*\t\s*([^\t]{1,160})\t""", RegexOption.IGNORE_CASE)
    private val relevant = Regex("""conflict|duplicate|already (?:loaded|registered)|could not load|failed to load|patch|asset|assembly|dependenc|multiple copies|skipped mods""", RegexOption.IGNORE_CASE)

    /** Logger labels are exact hints, not path evidence or a diagnosis of causation. */
    fun correlate(log: SmapiLogReport?, entries: List<ModHealthEntry>): List<ConflictLogEvidence> {
        val index = mutableMapOf<String, MutableList<ModHealthEntry>>()
        entries.forEach { mod ->
            setOf(key(mod.manifest.name), key(mod.manifest.uniqueID)).forEach { id ->
                index.getOrPut(id) { mutableListOf() }.add(mod)
            }
        }
        return log?.findings.orEmpty().mapNotNull { line ->
            val source = (bracketSource.find(line.text) ?: separatedSource.find(line.text))?.groupValues?.get(1)?.trim()
            val matches = source?.let { index[key(it)] }.orEmpty()
            if (matches.isEmpty() && !relevant.containsMatchIn(line.text)) null
            else ConflictLogEvidence(line, source, matches.take(32))
        }
    }
}
