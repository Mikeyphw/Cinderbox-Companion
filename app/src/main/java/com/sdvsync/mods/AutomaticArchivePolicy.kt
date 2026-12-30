package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import java.util.Locale

/** Explicit download authorizes a clean, recoverable install, not an arbitrary identity replacement. */
internal object AutomaticArchivePolicy {
    data class Block(val message: String, val retryable: Boolean = false, val enablePrerequisites: Set<String> = emptySet())
    private fun key(id: String) = id.lowercase(Locale.ROOT)
    private fun nexusListing(mod: InstalledMod, listing: String): Boolean =
        mod.manifest.updateKeys.any { it.equals("Nexus:$listing", ignoreCase = true) }

    fun check(preview: ModArchivePreview, current: List<InstalledMod>, source: String,
              listing: String, exactUpdate: Boolean, dependency: DependencyFile?,
              previousDependencies: List<DependencyFile>, pins: Map<String, String> = emptyMap(),
              invalidIds: Set<String> = emptySet()): Block? {
        if (preview.storageProvider != "DIRECT")
            return Block("Confirm the game is fully closed for privileged installation.")
        val currentById = current.groupBy { key(it.manifest.uniqueID) }
        val incoming = preview.manifests.zip(preview.changes).map { (manifest, change) ->
            InstalledMod(manifest, change.folder, change.folder,
                !ModTreePaths.disabled(change.folder) && !change.folder.endsWith(".disabled"))
        }
        val incomingIds = incoming.map { key(it.manifest.uniqueID) }.toSet()
        for (change in preview.changes.filter { it.action != "ADD" }) {
            val existing = currentById[key(change.uniqueId)]?.singleOrNull()
                ?: return Block("Installed identity changed: ${change.uniqueId}")
            val replacement = incoming.single { key(it.manifest.uniqueID) == key(change.uniqueId) }
            if (key(change.uniqueId) in pins && replacement.manifest.version != existing.manifest.version)
                return Block("Mod is pinned: ${change.uniqueId}; unpin before a version change.")
            // Exact update bindings are independently verified under their store lock.
            // An unbound remote archive must identify the same listing on both sides.
            if (source != "local" && !exactUpdate &&
                (source != "nexus" || !nexusListing(existing, listing) ||
                    !nexusListing(replacement, listing)) &&
                !(dependency != null && key(dependency.uniqueId) == key(change.uniqueId) &&
                    nexusListing(existing, listing)))
                return Block("Replacement source is ambiguous for ${change.uniqueId}; choose an explicit replacement.")
            if (source != "local" && !exactUpdate && ModUpdatePolicy.assess(existing.manifest.version, replacement.manifest.version) !in
                setOf(UpdateAssessment.CURRENT, UpdateAssessment.NEWER))
                return Block("Replacement may downgrade ${change.uniqueId}; choose explicitly.")
        }
        if (dependency != null && !dependency.matches(preview.manifests))
            return Block("Expected dependency ${dependency.uniqueId} ≥ ${dependency.minimumVersions.joinToString().ifBlank { "any" }}; archive does not match.")
        val originalGraph = RequiredDependencyGraph(current)
        for (earlier in previousDependencies) {
            val provider = currentById[key(earlier.uniqueId)]?.singleOrNull()
            val resolved = originalGraph.resolve(mapOf(key(earlier.uniqueId) to true))
            if (provider == null || !provider.enabled || !earlier.matches(listOf(provider.manifest)) ||
                resolved.errors.isNotEmpty() || resolved.changes.isNotEmpty())
                return Block("Finish required dependency ${earlier.uniqueId} first.", true)
        }
        val projected = current.filterNot { key(it.manifest.uniqueID) in incomingIds } + incoming
        val graph = RequiredDependencyGraph(projected)
        val impacted = graph.dependentClosure(incomingIds)
        val enabled = projected.filter { it.enabled && key(it.manifest.uniqueID) in impacted }
            .associate { key(it.manifest.uniqueID) to true }
        val relevant = graph.prerequisiteClosure(enabled.keys) + incomingIds
        (relevant intersect invalidIds).firstOrNull()?.let { return Block("Invalid installed manifest conflicts with $it.") }
        val resolved = graph.resolve(enabled)
        resolved.errors.entries.firstOrNull()?.let { return Block(it.value, true) }
        if (resolved.changes.isNotEmpty())
            return Block("Enable required dependencies first: ${resolved.changes.keys.take(5).joinToString()}", true,
                resolved.changes.keys.takeIf { ids -> ids.none { it in incomingIds } }.orEmpty())
        return null
    }
}

internal sealed interface RequestedArchiveOutcome {
    data class Deferred(val message: String, val retryable: Boolean = false,
        val enablePrerequisites: Set<String> = emptySet(), val inventory: List<InstalledMod> = emptyList()) : RequestedArchiveOutcome
    data class Installed(val mods: List<InstalledMod>) : RequestedArchiveOutcome
    data class Uncertain(val message: String) : RequestedArchiveOutcome
}

/** A second positive game observation is a safe pre-mutation deferral. */
internal class ArchiveGameDeferred : IllegalStateException("Game running; installation will resume when closed.")
internal class ArchiveProfileDeferred : IllegalStateException("Waiting for pending profile deployment.")
