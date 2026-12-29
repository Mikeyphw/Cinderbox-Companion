package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModUpdateInfo
import java.util.Locale

data class UpdateFileSelection(val uniqueId: String, val installedVersion: String, val targetVersion: String,
                               val folder: String, val modId: String, val fileId: String, val name: String) {
    val exactKey: String get() = "$modId:$fileId"
}

object AdvancedUpdatePolicy {
    fun key(id: String) = id.lowercase(Locale.ROOT)
    fun eligible(mods: List<InstalledMod>, updates: Collection<ModUpdateInfo>, pins: Map<String, String>): List<InstalledMod> {
        val groups = mods.groupBy { key(it.manifest.uniqueID) }
        return mods.filter { mod ->
            val id = key(mod.manifest.uniqueID)
            groups[id]?.size == 1 && id !in pins && updates.any {
                key(it.uniqueID) == id && it.installedVersion == mod.manifest.version &&
                    ModUpdatePolicy.assess(mod.manifest.version, it.latestVersion) == UpdateAssessment.NEWER
            }
        }
    }

    /** Known installed graph only. Recheck actual incoming manifests at archive review. */
    fun order(mods: List<InstalledMod>, files: List<UpdateFileSelection>): List<UpdateFileSelection> {
        val selected = files.associateBy { it.uniqueId }
        require(selected.size == files.size && files.map { it.exactKey }.distinct().size == files.size)
        val visiting = mutableSetOf<String>()
        val done = mutableSetOf<String>()
        val result = mutableListOf<UpdateFileSelection>()
        fun visit(id: String) {
            if (id in done) return
            check(visiting.add(id)) { "Circular selected dependencies; update individually after review" }
            val mod = mods.single { key(it.manifest.uniqueID) == id }
            val deps = ModDependencyPolicy.dependencies(mod.manifest).filter { it.isRequired }.map { key(it.uniqueID) } +
                listOfNotNull(ModDependencyPolicy.contentPackFor(mod.manifest)?.let { key(it.uniqueID) })
            deps.distinct().sorted().filter { it in selected }.forEach(::visit)
            visiting.remove(id)
            done.add(id)
            result += selected.getValue(id)
        }
        selected.keys.sorted().forEach(::visit)
        return result
    }

    fun installed(mods: List<InstalledMod>, file: UpdateFileSelection): InstalledMod? =
        mods.filter { key(it.manifest.uniqueID) == file.uniqueId }.singleOrNull()

    fun completed(mods: List<InstalledMod>, file: UpdateFileSelection): Boolean =
        installed(mods, file)?.let { it.folderName == file.folder && it.manifest.version == file.targetVersion } == true

    fun validateSource(mods: List<InstalledMod>, file: UpdateFileSelection, pins: Map<String, String>) {
        val local = requireNotNull(installed(mods, file)) { "Installed UniqueID missing or duplicated" }
        check(local.folderName == file.folder && local.manifest.version == file.installedVersion) {
            "Installed version or folder changed; rebuild the update plan"
        }
        check(file.uniqueId !in pins) { "Mod is pinned; unpin it before version changes" }
        check(ModUpdatePolicy.assess(file.installedVersion, file.targetVersion) in
            setOf(UpdateAssessment.NEWER, UpdateAssessment.INSTALLED_AHEAD)) { "Versions are not orderable or are equivalent" }
    }

    /** Compare the actual archive, never the Nexus listing, with the replacement contract. */
    fun verify(mods: List<InstalledMod>, file: UpdateFileSelection, manifests: List<ModManifest>) {
        val incoming = manifests.singleOrNull()
        check(incoming != null && key(incoming.uniqueID) == file.uniqueId && incoming.version == file.targetVersion) {
            "Update archive must contain exactly ${file.uniqueId} v${file.targetVersion}"
        }
        val local = requireNotNull(installed(mods, file))
        val proposed = mods.map { if (it == local) it.copy(manifest = incoming) else it }
        // Existing unrelated broken mods do not prevent repair. Evaluate the actual
        // required edges in both directions; use the strict update version comparator.
        val before = blockers(mods)
        val after = blockers(proposed)
        val introduced = after.filter { it !in before || it.first == file.uniqueId }
        check(introduced.isEmpty()) { "Incompatible version: ${introduced.first().second}" }
    }

    private fun blockers(mods: List<InstalledMod>): Set<Pair<String, String>> {
        val groups = mods.groupBy { key(it.manifest.uniqueID) }
        val enabled = mods.filter { it.enabled }
        val problems = mutableSetOf<Pair<String, String>>()
        val edges = mutableMapOf<String, List<String>>()
        for (mod in enabled) {
            val id = key(mod.manifest.uniqueID)
            val required = ModDependencyPolicy.dependencies(mod.manifest).filter { it.isRequired }.map { it.uniqueID to it.minimumVersion } +
                listOfNotNull(ModDependencyPolicy.contentPackFor(mod.manifest)?.let { it.uniqueID to it.minimumVersion })
            edges[id] = required.map { key(it.first) }
            for ((providerId, minimum) in required) {
                val provider = groups[key(providerId)]?.singleOrNull()
                if (provider == null || !provider.enabled) {
                    problems += id to "$id requires enabled, unique $providerId"
                } else if (minimum != null && ModUpdatePolicy.assess(minimum, provider.manifest.version) !in
                    setOf(UpdateAssessment.CURRENT, UpdateAssessment.NEWER)) {
                    problems += id to "$id requires $providerId ≥ $minimum (found ${provider.manifest.version})"
                }
            }
        }
        // Bound cycle detection to the observed directed graph, with no recursive stack.
        for (start in edges.keys) {
            val visited = mutableSetOf<String>()
            val pending = ArrayDeque<String>()
            edges[start].orEmpty().forEach(pending::addLast)
            while (pending.isNotEmpty()) {
                val node = pending.removeFirst()
                if (node == start) {
                    problems += start to "Circular required dependencies involving $start"
                    break
                }
                if (visited.add(node)) edges[node].orEmpty().forEach(pending::addLast)
            }
        }
        return problems
    }
}
