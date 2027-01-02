package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest

/** Batch review checks the projected installed graph, including incoming providers.
 * The existing transaction rechecks this against fresh inventory before mutation. */
internal object ImportDependencyPolicy {
    fun block(current: List<InstalledMod>, manifests: List<ModManifest>,
              changes: List<ModReviewChange>, invalidIds: Set<String> = emptySet()): String? {
        val incoming = manifests.zip(changes).map { (manifest, change) ->
            InstalledMod(manifest, change.folder, change.folder,
                !ModTreePaths.disabled(change.folder) && !change.folder.endsWith(".disabled"))
        }
        val ids = incoming.map { ModUpdatePolicy.normalizedId(it.manifest.uniqueID) }.toSet()
        val projected = current.filterNot { ModUpdatePolicy.normalizedId(it.manifest.uniqueID) in ids } + incoming
        val previousIssues = ModCompatibility.audit(current).filter { it.blocking }.toSet()
        ModCompatibility.audit(projected).firstOrNull { it.blocking && it !in previousIssues }?.let {
            return "${it.message}. Review dependencies or move this archive to the end."
        }
        val graph = RequiredDependencyGraph(projected)
        val impacted = graph.dependentClosure(ids)
        val enabled = projected.filter { it.enabled && ModUpdatePolicy.normalizedId(it.manifest.uniqueID) in impacted }
            .associate { ModUpdatePolicy.normalizedId(it.manifest.uniqueID) to true }
        val relevant = graph.prerequisiteClosure(enabled.keys) + ids
        (relevant intersect invalidIds).firstOrNull()?.let { return "Invalid installed manifest conflicts with $it." }
        val resolved = graph.resolve(enabled)
        resolved.errors.values.firstOrNull()?.let { return "$it. Review dependencies or move this archive to the end." }
        if (resolved.changes.isNotEmpty())
            return "Enable required dependencies first: ${resolved.changes.keys.take(5).joinToString()}"
        return null
    }
}
