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
            groups[id]?.size == 1 && id !in pins && byId[id].orEmpty().distinct().singleOrNull()?.let {
                it.installedVersion == mod.manifest.version &&
                    ModUpdatePolicy.assess(mod.manifest.version, it.latestVersion) == UpdateAssessment.NEWER
            } == true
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
        val inventory = mods.groupBy { key(it.manifest.uniqueID) }
        val edges = selected.keys.associateWith { id ->
            val mod = requireNotNull(inventory[id]?.singleOrNull()) { "Missing or duplicate update identity: $id" }
            ModDependencyPolicy.requirements(mod.manifest).filter {
                it.isRequired || inventory[key(it.uniqueID)]?.singleOrNull()?.enabled == true
            }.map { key(it.uniqueID) }.filter { it in selected }.toSet()
        }
        val reverse = edges.flatMap { (id, deps) -> deps.map { it to id } }.groupBy({ it.first }, { it.second })
        val remaining = edges.mapValues { it.value.size }.toMutableMap()
        val ready = java.util.PriorityQueue<String>()
        remaining.filterValues { it == 0 }.keys.forEach { ready.add(it) }
        val result = mutableListOf<UpdateFileSelection>()
        while (ready.isNotEmpty()) {
            val id = ready.remove()
            result += selected.getValue(id)
            reverse[id].orEmpty().forEach { dependent ->
                val count = remaining.getValue(dependent) - 1
                remaining[dependent] = count
                if (count == 0) ready.add(dependent)
            }
        }
        check(result.size == selected.size) { "Circular selected dependencies; update individually after review" }
        return result
    }

    fun installed(mods: List<InstalledMod>, file: UpdateFileSelection): InstalledMod? =
        mods.filter { key(it.manifest.uniqueID) == file.uniqueId }.singleOrNull()

    private fun logicalParts(path: String): List<String> = path.split('/').let { parts ->
        parts.mapIndexed { index, part ->
            val normalized = part.removePrefix(".")
            if (index == parts.lastIndex && !part.startsWith(".")) normalized.removeSuffix(".disabled")
            else normalized
        }
    }

    internal fun sameLogicalFolder(a: String, b: String): Boolean =
        ModTreePaths.valid(a) && ModTreePaths.valid(b) && logicalParts(a) == logicalParts(b)

    /** Version / folder presence is not evidence of the exact selected archive. */
    fun targetPresent(mods: List<InstalledMod>, file: UpdateFileSelection): Boolean =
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
               pins: Map<String, String> = emptyMap(), otherSelected: Set<String> = emptySet()) {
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
                check(id !in otherSelected) { "Archive also contains another selected exact-file identity: $id; review as one bundle instead" }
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

    private fun blockers(mods: List<InstalledMod>): Set<Pair<String, String>> =
        ModCompatibility.audit(mods).filter { it.blocking }.mapNotNull { issue ->
            issue.uniqueId?.let { key(it) to issue.message }
        }.toSet()
}
