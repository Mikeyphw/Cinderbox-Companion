package com.sdvsync.mods

import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import java.util.Locale

enum class DependencyStatus { READY, MISSING, DISABLED, OUTDATED, AMBIGUOUS, UNKNOWN_VERSION, STAGED }

data class DependencyNeed(
    val id: String,
    val required: Boolean,
    val minimumVersions: List<String>,
    val requestedBy: List<String>,
    val status: DependencyStatus,
    val installedVersion: String?,
    val paths: List<String>,
    val nexusHints: List<String>,
    val uncertainConstraints: Boolean = false
) {
    val downloadable: Boolean get() = status in setOf(DependencyStatus.MISSING, DependencyStatus.OUTDATED, DependencyStatus.UNKNOWN_VERSION)
}

data class DependencyPlan(
    val ordered: List<DependencyNeed>,
    val cycles: List<List<String>>,
    val complete: Boolean,
    val limited: Boolean,
    val incomingIds: List<String>,
    val requiredEdges: Map<String, Set<String>> = emptyMap()
) {
    /** Known required transitive edges only; optional integrations never gate a required step. */
    fun unresolvedPrerequisites(id: String): Set<String> {
        val byId = ordered.associateBy { it.id }
        val seen = hashSetOf(id)
        val pending = java.util.ArrayDeque<String>()
        pending.add(id)
        val unresolved = linkedSetOf<String>()
        while (pending.isNotEmpty()) {
            for (dependency in requiredEdges[pending.removeFirst()].orEmpty()) {
                if (!seen.add(dependency)) continue
                if (byId[dependency]?.status != DependencyStatus.READY) unresolved.add(dependency)
                pending.add(dependency)
            }
        }
        return unresolved
    }
}

/** Local evidence only. Missing/remote candidates have no known manifest topology. */
object ModDependencyPlanner {
    private const val MAX_NODES = 4000
    private const val MAX_EDGES = 16000
    internal fun key(id: String) = id.lowercase(Locale.ROOT)
    internal fun acceptableId(id: String) = id.isNotBlank() && id.length <= 256 &&
        id.none { it.isISOControl() || it.isWhitespace() }
    private fun requirements(manifest: ModManifest): List<ModDependency> = ModDependencyPolicy.dependencies(manifest) +
        listOfNotNull(ModDependencyPolicy.contentPackFor(manifest)?.let { ModDependency(it.uniqueID, it.minimumVersion, true) })

    fun plan(report: ModHealthReport, incoming: List<ModManifest> = emptyList(),
             includeOptional: Boolean = false, rootIds: Set<String>? = null): DependencyPlan {
        val installed = report.entries.groupBy { key(it.manifest.uniqueID) }
        val staged = incoming.groupBy { key(it.uniqueID) }
        data class Constraint(val by: String, val minimum: String?, val required: Boolean)
        val constraints = linkedMapOf<String, MutableList<Constraint>>()
        val graph = linkedMapOf<String, MutableSet<String>>()
        val requiredEdges = linkedMapOf<String, MutableSet<String>>()
        val expanded = hashSetOf<Pair<String, Boolean>>()
        val cycles = linkedSetOf<List<String>>()
        val order = linkedSetOf<String>()
        var edges = 0
        var limited = false
        var ambiguousGraph = false
        fun manifestFor(id: String): ModManifest? =
            if (installed[id].orEmpty().size > 1 || staged[id].orEmpty().size > 1) null
            else staged[id]?.singleOrNull() ?: installed[id]?.singleOrNull()?.manifest
        val roots = if (incoming.isNotEmpty()) staged.keys else rootIds?.map(::key)?.toSet() ?:
            report.entries.filter { it.enabled }.map { key(it.manifest.uniqueID) }.toSet()
        // Expand each ID at most twice, once for each requiredness. Iterative
        // traversal avoids truncating an otherwise valid long dependency chain.
        val pending = ArrayDeque<Pair<String, Boolean>>()
        roots.sortedDescending().forEach { if (acceptableId(it)) pending.addLast(it to true) else limited = true }
        while (pending.isNotEmpty()) {
            val (id, mandatory) = pending.removeLast()
            if (!expanded.add(id to mandatory)) continue
            if (expanded.size > MAX_NODES * 2 || constraints.size >= MAX_NODES || edges >= MAX_EDGES) {
                limited = true; break
            }
            if (mandatory && (installed[id].orEmpty().size > 1 || staged[id].orEmpty().size > 1)) ambiguousGraph = true
            val manifest = manifestFor(id)
            if (manifest != null) for (dep in requirements(manifest)) {
                if (++edges > MAX_EDGES || constraints.size >= MAX_NODES) { limited = true; break }
                val dependency = key(dep.uniqueID)
                if (!acceptableId(dep.uniqueID) || dep.minimumVersion.orEmpty().length > 128) {
                    limited = true; continue
                }
                val required = mandatory && dep.isRequired
                constraints.getOrPut(dependency) { mutableListOf() }.add(Constraint(id, dep.minimumVersion, required))
                if (!dep.isRequired && !includeOptional) continue
                graph.getOrPut(id) { linkedSetOf() }.add(dependency)
                if (required) requiredEdges.getOrPut(id) { linkedSetOf() }.add(dependency)
                pending.addLast(dependency to required)
            }
            order.add(id)
        }
        // Report exact mandatory cycles, not optional-only download suggestions.
        // Each path follows actual required edges and closes on its starting node.
        for (component in ModCompatibility.cycleComponents(requiredEdges).take(100)) {
            val start = component.minOrNull() ?: continue
            val parents = mutableMapOf<String, String>()
            val queue = ArrayDeque<String>()
            queue.addLast(start)
            val visited = hashSetOf(start)
            var closing: String? = null
            while (queue.isNotEmpty() && closing == null) {
                val node = queue.removeFirst()
                for (dep in requiredEdges[node].orEmpty().filter { it in component }.sorted()) {
                    if (dep == start) { closing = node; break }
                    if (visited.add(dep)) { parents[dep] = node; queue.addLast(dep) }
                }
            }
            if (closing != null) {
                val path = mutableListOf(closing)
                while (path.last() != start) path.add(parents.getValue(path.last()))
                cycles.add(path.asReversed() + start)
            }
        }
        val sorted = linkedSetOf<String>()
        val seen = hashSetOf<String>()
        for (root in roots.sorted() + order + constraints.keys) {
            val stack = ArrayDeque<Pair<String, Boolean>>()
            stack.addLast(root to false)
            while (stack.isNotEmpty()) {
                val (id, exiting) = stack.removeLast()
                if (exiting) sorted.add(id)
                else if (seen.add(id)) {
                    stack.addLast(id to true)
                    graph[id].orEmpty().sortedDescending().forEach { stack.addLast(it to false) }
                }
            }
        }
        val needs = sorted.mapNotNull { id ->
            val rows = constraints[id] ?: return@mapNotNull null
            val required = rows.any { it.required }
            val minimums = rows.filter { !required || it.required }.mapNotNull { it.minimum }.distinct().sorted()
            val copies = installed[id].orEmpty()
            val candidate = staged[id].orEmpty()
            val provider = copies.singleOrNull()
            val observed = candidate.singleOrNull() ?: provider?.manifest
            val comparisons = minimums.map { minimum -> observed?.let { ModCompatibility.atLeast(it.version, minimum) } }
            val uncertainConstraints = minimums.any { ModCompatibility.atLeast(it, it) == null } ||
                minimums.zipWithNext().any { (a, b) -> ModCompatibility.atLeast(a, b) == null ||
                    ModCompatibility.atLeast(b, a) == null }
            val status = when {
                copies.size > 1 || candidate.size > 1 -> DependencyStatus.AMBIGUOUS
                observed == null -> DependencyStatus.MISSING
                comparisons.any { it == false } -> DependencyStatus.OUTDATED
                comparisons.any { it == null } -> DependencyStatus.UNKNOWN_VERSION
                candidate.isNotEmpty() -> DependencyStatus.STAGED
                provider?.enabled != true -> DependencyStatus.DISABLED
                else -> DependencyStatus.READY
            }
            val hints = observed?.updateKeys.orEmpty().mapNotNull {
                it.takeIf { value -> value.startsWith("Nexus:", true) }?.substringAfter(':')
                    ?.takeIf { value -> Regex("[1-9][0-9]{0,11}").matches(value) }
            }.distinct()
            DependencyNeed(id, required, minimums, rows.map { it.by }.distinct().sorted(), status,
                observed?.version, copies.map { it.path }, hints, uncertainConstraints)
        }
        return DependencyPlan(needs, cycles.toList(), report.complete && !limited && !ambiguousGraph, limited, staged.keys.sorted(), requiredEdges.mapValues { it.value.toSet() })
    }

    /** A queue step is done only after a fresh complete inventory establishes the exact installed identity. */
    fun isSatisfied(report: ModHealthReport, id: String, minimums: List<String>): Boolean {
        if (!report.complete) return false
        val provider = report.entries.filter { key(it.manifest.uniqueID) == key(id) }.singleOrNull() ?: return false
        if (!provider.enabled || !minimums.all { ModCompatibility.atLeast(provider.manifest.version, it) == true }) return false
        val graph = plan(report, rootIds = setOf(id))
        return graph.complete && graph.cycles.isEmpty() && graph.unresolvedPrerequisites(key(id)).isEmpty()
    }
}
