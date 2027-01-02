package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile

/** Immutable graph of the complete inventory, not the filtered list. */
internal class RequiredDependencyGraph(private val mods: List<InstalledMod>) {
    private val optionalParticipants = mods.flatMap { mod ->
        ModDependencyPolicy.requirements(mod.manifest).filterNot { it.isRequired }.flatMap {
            listOf(AdvancedLoadoutPolicy.key(mod.manifest.uniqueID), AdvancedLoadoutPolicy.key(it.uniqueID))
        }
    }.toSet()
    private val occupied = mods.map { it.folderName.lowercase(java.util.Locale.ROOT) }.toSet()
    private val groups = mods.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
    private val forward = groups.mapValues { (_, copies) ->
        copies.flatMap { ModDependencyPolicy.requirements(it.manifest) }
            .filter { edge -> edge.isRequired }.groupBy { AdvancedLoadoutPolicy.key(it.uniqueID) }
    }
    private val reverse = forward.flatMap { (id, deps) -> deps.keys.map { it to id } }
        .groupBy({ it.first }, { it.second })

    data class Result(val changes: Map<String, Boolean>, val errors: Map<String, String>,
                      val unchangedPrerequisites: Set<String>, val warnings: List<String>,
                      val resolvedEnabled: Set<String> = emptySet())

    /** Stable topological walk; residual nodes represent a cycle or dependence on one. */
    internal fun order(nodes: Set<String>): Pair<List<String>, Set<String>> {
        val remaining = nodes.associateWith { id -> forward[id].orEmpty().keys.count { it in nodes } }.toMutableMap()
        val ready = java.util.PriorityQueue<String>()
        remaining.filterValues { it == 0 }.keys.forEach { ready.add(it) }
        val ordered = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val id = ready.remove()
            ordered += id
            reverse[id].orEmpty().filter { it in nodes }.forEach { dependent ->
                val count = remaining.getValue(dependent) - 1
                remaining[dependent] = count
                if (count == 0) ready.add(dependent)
            }
        }
        return ordered to (nodes - ordered.toSet())
    }

    private fun closure(seeds: Collection<String>, neighbors: (String) -> Collection<String>): Set<String> {
        val visited = linkedSetOf<String>()
        val pending = ArrayDeque<String>()
        seeds.forEach(pending::addLast)
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (visited.add(id)) neighbors(id).forEach(pending::addLast)
        }
        return visited
    }

    private fun closure(seed: String, neighbors: (String) -> Collection<String>) = closure(listOf(seed), neighbors)

    fun prerequisiteClosure(ids: Set<String>): Set<String> = closure(ids) { id -> forward[id].orEmpty().keys }

    fun dependentClosure(ids: Set<String>): Set<String> = closure(ids) { id -> reverse[id].orEmpty() }

    private fun problem(id: String): String? {
        if (!AdvancedLoadoutPolicy.validId(id)) return "Invalid required mod ID: $id"
        val copies = groups[id].orEmpty()
        if (copies.isEmpty()) return "Required mod missing: $id"
        if (copies.size != 1) return "Duplicate mod ID: $id — resolve installed copies first"
        return null
    }

    private fun enableProblem(id: String, disabled: Set<String>, normalized: Map<String, Boolean>): String? =
        problem(id) ?: pathProblem(id, true) ?: if (id in disabled || normalized[id] == false)
            "Required mod is being disabled: $id" else forward[id].orEmpty().entries.firstNotNullOfOrNull { (dep, declarations) ->
                val provider = groups[dep]?.singleOrNull()
                if (provider == null) problem(dep) else declarations.firstNotNullOfOrNull { edge ->
                    edge.minimumVersion?.let { minimum ->
                        if (ModCompatibility.atLeast(provider.manifest.version, minimum) != true)
                            "$id requires $dep ≥ $minimum (installed ${provider.manifest.version})" else null
                    }
                }
            }

    /** A valid whole-profile target has one closure, one ordering, and at most
     * one compatibility audit. Invalid targets retain the original per-root
     * diagnostics and partial-resolution semantics. */
    private fun resolveValidTarget(normalized: Map<String, Boolean>): Result? {
        val nodes = prerequisiteClosure(normalized.keys)
        if (nodes.any { enableProblem(it, emptySet(), normalized) != null }) return null
        val (ordered, cycles) = order(nodes)
        if (cycles.isNotEmpty()) return null
        if (nodes.any { it in optionalParticipants } && ModCompatibility.audit(mods, nodes).any { it.blocking }) return null
        val changes = ordered.filter { groups[it]?.singleOrNull()?.enabled == false }.associateWith { true }
        return Result(changes, emptyMap(), nodes - changes.keys, emptyList(), nodes)
    }

    fun resolve(requests: Map<String, Boolean>, targetOnly: Boolean = false): Result {
        val normalized = requests.entries.groupBy { AdvancedLoadoutPolicy.key(it.key) }
            .mapValues { (_, entries) -> entries.all { it.value } }
        if (targetOnly && normalized.values.all { it }) resolveValidTarget(normalized)?.let { return it }
        val changes = linkedMapOf<String, Boolean>()
        val errors = linkedMapOf<String, String>()
        // A disable wins over an enable in the same batch. Later batches may reverse it.
        val disabled = linkedSetOf<String>()
        for ((root, _) in normalized.filterValues { !it }.toSortedMap()) {
            if (root in disabled) continue
            val nodes = closure(root) { reverse[it].orEmpty() }
            val error = problem(root) ?: nodes.firstNotNullOfOrNull { id ->
                if (groups[id].orEmpty().any { it.enabled }) problem(id) ?: pathProblem(id, false) else null
            }
            if (error != null) errors[root] = error else disabled += nodes
        }
        val (disableOrder, disableCycles) = order(disabled)
        (disableCycles.sorted() + disableOrder.asReversed()).forEach { id ->
            if (groups[id]?.singleOrNull()?.enabled == true) changes[id] = false
        }
        val enabled = linkedSetOf<String>()
        val actual = if (targetOnly) emptySet() else mods.filter { it.enabled }.map { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }.toSet()
        val baseline = if (optionalParticipants.isNotEmpty() && normalized.values.any { it }) ModCompatibility.audit(mods, actual - disabled).filter { it.blocking }.toSet() else emptySet()
        for ((root, _) in normalized.filterValues { it }.toSortedMap()) {
            if (root in enabled) continue
            val nodes = closure(root) { forward[it].orEmpty().keys }
            val error = nodes.firstNotNullOfOrNull { id -> enableProblem(id, disabled, normalized) }
                ?: if (order(nodes).second.isNotEmpty()) "Required dependency cycle involving $root" else null
            val activeProblem = if (error == null && nodes.any { it in optionalParticipants }) {
                ModCompatibility.audit(mods, (actual - disabled) + enabled + nodes)
                    .firstOrNull { it.blocking && it !in baseline }
            } else null
            if (error != null) errors[root] = error
            else if (activeProblem != null) errors[root] = activeProblem.message
            else enabled += nodes
        }
        order(enabled).first.forEach { id ->
            if (groups[id]?.singleOrNull()?.enabled == false) changes[id] = true
        }
        return Result(changes, errors, enabled - changes.keys,
            if (disableCycles.isEmpty()) emptyList() else listOf("Required dependency cycle: affected enabled mods are being disabled together"), enabled)
    }

    private fun pathProblem(id: String, enable: Boolean): String? {
        val mod = groups[id]?.singleOrNull() ?: return null
        if (mod.enabled == enable) return null
        val target = runCatching { ModTreePaths.membershipToggle(mod.folderName, enable) }.getOrNull()
        if (target == null || target == mod.folderName) return "Unsafe or hidden category for $id"
        if (target.lowercase(java.util.Locale.ROOT) in occupied)
            return "Destination folder already exists for $id"
        return null
    }

    companion object {
        /** Use only the proven changes, never normalize unrelated duplicate copies or paths. */
        fun plan(source: ModProfile, mods: List<InstalledMod>, changes: Map<String, Boolean>): LoadoutPlan {
            val groups = mods.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
            val steps = changes.mapNotNull { (id, enable) ->
                val mod = requireNotNull(groups[id]?.singleOrNull()) { "Missing or duplicate mod: $id" }
                if (mod.enabled == enable) null else ModProfileStep(mod.manifest.uniqueID, mod.manifest.name,
                    mod.folderName, ModTreePaths.membershipToggle(mod.folderName, enable), enable)
            }
            val target = (ProfileWorkspacePolicy.enabled(mods) - changes.filterValues { !it }.keys) +
                changes.filterValues { it }.keys
            val safe = ModTreePaths.disjoint(mods.map { it.folderName } + steps.map { it.toFolder })
            val issues = if (safe) emptyList() else listOf(ModCompatibilityIssue(source.name, "Folder collision or overlapping mod paths", true))
            return LoadoutPlan(source, source.copy(enabledModIds = target), emptySet(), emptySet(), emptySet(), emptySet(),
                emptyList(), ModProfilePreview(ModCompatibility.fingerprint(mods), steps, issues), membershipChanges = changes)
        }
    }
}
