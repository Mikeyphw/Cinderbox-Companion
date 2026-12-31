package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModUpdateInfo
import com.sdvsync.mods.models.RemoteModFile
import java.util.Locale

data class UpdateFileSelection(val uniqueId: String, val installedVersion: String, val targetVersion: String,
                               val folder: String, val modId: String, val fileId: String, val name: String) {
    val exactKey: String get() = "$modId:$fileId"
}

object AdvancedUpdatePolicy {
    fun key(id: String) = id.lowercase(Locale.ROOT)
    fun eligible(mods: List<InstalledMod>, updates: Collection<ModUpdateInfo>, pins: Map<String, String>): List<InstalledMod> {
        val groups = mods.groupBy { key(it.manifest.uniqueID) }
        val byId = updates.groupBy { key(it.uniqueID) }
        return mods.filter { mod ->
            val id = key(mod.manifest.uniqueID)
            groups[id]?.size == 1 && id !in pins && byId[id].orEmpty().any {
                key(it.uniqueID) == id && it.installedVersion == mod.manifest.version &&
                    ModUpdatePolicy.assess(mod.manifest.version, it.latestVersion) == UpdateAssessment.NEWER
            }
        }
    }

    /** Listings can distinguish file packaging version from mod version. Both are hints;
     * the archive manifest must still match the exact selected target. */
    fun listingTarget(installed: String, candidate: String?, fileVersion: String, modVersion: String?): String? {
        val versions = listOfNotNull(fileVersion, modVersion).distinct()
        return if (candidate != null) candidate.takeIf {
            it in versions && ModUpdatePolicy.assess(installed, it) == UpdateAssessment.NEWER
        } else fileVersion.takeIf {
            ModUpdatePolicy.assess(installed, it) == UpdateAssessment.INSTALLED_AHEAD
        } // Never infer a downgrade from a listing-wide mod version.
    }

    /** Bulk lookup never guesses between alternate main/optional files.
     * Both the listing and selected version must be unambiguous. */
    fun uniqueListing(mod: InstalledMod): String? = mod.manifest.updateKeys.mapNotNull {
        it.takeIf { key -> key.matches(Regex("(?i)Nexus:[1-9][0-9]{0,11}")) }?.substringAfter(':')
    }.distinct().singleOrNull()

    fun uniqueExactFile(mod: InstalledMod, target: String, listing: String,
                        files: List<RemoteModFile>): UpdateFileSelection? {
        if (uniqueListing(mod) != listing) return null
        val matches = files.filter {
            it.fileId.matches(Regex("[1-9][0-9]{0,11}")) &&
                it.categoryName.uppercase(Locale.ROOT) !in setOf("ARCHIVED", "DELETED") &&
                listingTarget(mod.manifest.version, target, it.fileVersion, it.modVersion) == target
        }
        val file = matches.singleOrNull() ?: return null
        return UpdateFileSelection(key(mod.manifest.uniqueID), mod.manifest.version, target,
            mod.folderName, listing, file.fileId, file.fileName.take(160).ifBlank { mod.manifest.name.take(160) })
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

    internal fun sameLogicalFolder(a: String, b: String): Boolean =
        ModTreePaths.valid(a) && ModTreePaths.valid(b) &&
            a.split('/').map { it.removePrefix(".") } == b.split('/').map { it.removePrefix(".") }

    fun completed(mods: List<InstalledMod>, file: UpdateFileSelection): Boolean =
        installed(mods, file)?.let { sameLogicalFolder(it.folderName, file.folder) && it.manifest.version == file.targetVersion } == true

    fun validateSource(mods: List<InstalledMod>, file: UpdateFileSelection, pins: Map<String, String>) {
        val local = requireNotNull(installed(mods, file)) { "Installed UniqueID missing or duplicated" }
        check(sameLogicalFolder(local.folderName, file.folder) && local.manifest.version == file.installedVersion) {
            "Installed version or folder changed; rebuild the update plan"
        }
        check(file.uniqueId !in pins) { "Mod is pinned; unpin it before version changes" }
        check(ModUpdatePolicy.assess(file.installedVersion, file.targetVersion) in
            setOf(UpdateAssessment.NEWER, UpdateAssessment.INSTALLED_AHEAD)) { "Versions are not orderable or are equivalent" }
    }

    /** Compare the actual archive, never the Nexus listing, with the replacement contract. */
    fun verify(mods: List<InstalledMod>, file: UpdateFileSelection, manifests: List<ModManifest>,
               pins: Map<String, String> = emptyMap()) {
        val incoming = manifests.groupBy { key(it.uniqueID) }
        check(incoming.values.all { it.size == 1 } &&
            incoming[file.uniqueId]?.singleOrNull()?.version == file.targetVersion) {
            "Update archive must contain exactly one ${file.uniqueId} v${file.targetVersion}"
        }
        val installed = mods.groupBy { key(it.manifest.uniqueID) }
        // A bundle may refresh other existing mods, but cannot silently add a new
        // identity, downgrade a companion, or change a pinned companion version.
        incoming.forEach { (id, versions) ->
            val local = installed[id]?.singleOrNull() ?: error("Unexpected or duplicate update identity: $id")
            val target = versions.single()
            if (id != file.uniqueId) {
                check(target.version == local.manifest.version || id !in pins &&
                    ModUpdatePolicy.assess(local.manifest.version, target.version) == UpdateAssessment.NEWER) {
                    "Unexpected companion version change: $id"
                }
            }
        }
        val proposed = mods.map { local ->
            incoming[key(local.manifest.uniqueID)]?.singleOrNull()?.let { local.copy(manifest = it) } ?: local
        }
        // Compare actual required edges; existing unrelated problems do not block repair.
        val before = blockers(mods)
        val after = blockers(proposed)
        val introduced = after.filter { it !in before || it.first in incoming }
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
