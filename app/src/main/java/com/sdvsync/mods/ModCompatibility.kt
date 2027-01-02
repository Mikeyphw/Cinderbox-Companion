package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.security.MessageDigest
import java.util.Locale

/** Offline SMAPI-manifest dependency audit. No network or mutation. */
data class ModCompatibilityIssue(val mod: String, val message: String, val blocking: Boolean, val uniqueId: String? = null)

data class ModProfileStep(val uniqueId: String, val name: String, val fromFolder: String,
                          val toFolder: String, val enable: Boolean)

data class ModProfilePreview(val fingerprint: String, val steps: List<ModProfileStep>,
                             val issues: List<ModCompatibilityIssue>) {
    val blockers: List<ModCompatibilityIssue> get() = issues.filter { it.blocking }
}

object ModCompatibility {
    private fun id(value: String) = value.lowercase(Locale.ROOT)
    /** Both dependency and update decisions use the same SMAPI ordering. */
    fun atLeast(current: String, minimum: String): Boolean? =
        ModUpdatePolicy.compare(current, minimum)?.let { it >= 0 }

    fun fingerprint(mods: List<InstalledMod>): String {
        val entries = mods.map { mod ->
            val manifest = mod.manifest
            val deps = manifest.dependencies.map {
                listOf(id(it.uniqueID), it.minimumVersion.orEmpty(), it.isRequired.toString())
                    .joinToString(":" )
            }.sorted().joinToString(";")
            listOf(id(manifest.uniqueID), mod.folderName, mod.enabled.toString(),
                   manifest.version, manifest.minimumApiVersion.orEmpty(),
                   manifest.contentPackFor?.uniqueID.orEmpty(),
                   manifest.contentPackFor?.minimumVersion.orEmpty(), deps)
                .joinToString("\\u0000")
        }.sorted().joinToString("\\u000a")
        val bytes = MessageDigest.getInstance("SHA-256").digest(entries.toByteArray(Charsets.UTF_8))
        val alphabet = "0123456789abcdef"
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(alphabet[value ushr 4]); append(alphabet[value and 15])
            }
        }
    }

    /** Evaluate the proposed enabled set, not merely currently enabled mods. */
    fun audit(mods: List<InstalledMod>, enabledIds: Set<String> =
        mods.filter { it.enabled }.map { id(it.manifest.uniqueID) }.toSet()): List<ModCompatibilityIssue> {
        val installed = mods.groupBy { id(it.manifest.uniqueID) }
        val enabled = enabledIds.map(::id).toSet()
        val issues = mutableListOf<ModCompatibilityIssue>()
        for ((key, copies) in installed) {
            if (copies.size > 1 && key in enabled) issues += ModCompatibilityIssue(copies.first().manifest.name,
                "Duplicate SMAPI UniqueID: $key", true, key)
        }
        val edges = mutableMapOf<String, Set<String>>()
        val reverseRequired = mutableMapOf<String, MutableSet<String>>()
        for (mod in mods) {
            val manifest = mod.manifest
            if (id(manifest.uniqueID) !in enabled) continue
            val key = id(manifest.uniqueID)
            val requirements = ModDependencyPolicy.requirements(manifest)
            // Optional providers are not required to be present, but SMAPI checks
            // their declared minimum and loader ordering when they are selected.
            edges[key] = requirements.map { id(it.uniqueID) }.filter { it in enabled && it in installed }.toSet()
            for (dependency in requirements) {
                val requiredId = dependency.uniqueID
                val version = dependency.minimumVersion
                val role = if (dependency.isRequired) "dependency" else "optional dependency"
                if (dependency.isRequired) reverseRequired.getOrPut(id(requiredId)) { linkedSetOf() }.add(key)
                else if (id(requiredId) !in enabled || id(requiredId) !in installed) continue
                val provider = installed[id(requiredId)]?.singleOrNull()
                when {
                    provider == null -> issues += ModCompatibilityIssue(manifest.name,
                        "Missing or duplicate $role: $requiredId", true, manifest.uniqueID)
                    id(provider.manifest.uniqueID) !in enabled -> issues += ModCompatibilityIssue(manifest.name,
                        "Disabled $role: $requiredId", true, manifest.uniqueID)
                    version != null -> when (atLeast(provider.manifest.version, version)) {
                        false -> issues += ModCompatibilityIssue(manifest.name,
                            "$role $requiredId requires $version (installed ${provider.manifest.version})", true, manifest.uniqueID)
                        null -> issues += ModCompatibilityIssue(manifest.name,
                            "Cannot compare $role version: $requiredId (${provider.manifest.version} vs $version)", true, manifest.uniqueID)
                        true -> Unit
                    }
                }
            }

        }
        for (component in cycleComponents(edges)) {
            val label = component.sorted().joinToString(", ")
            for (key in component) {
                val manifest = installed[key]?.firstOrNull()?.manifest ?: continue
                issues += ModCompatibilityIssue(manifest.name, "Dependency cycle: $label", true, manifest.uniqueID)
            }
        }
        // A failed required provider also prevents every enabled dependent from loading.
        // Optional providers may fail without preventing their consumers from loading.
        val failed = issues.filter { it.blocking }.mapNotNull { it.uniqueId?.let(::id) }.toMutableSet()
        val pending = ArrayDeque(failed)
        while (pending.isNotEmpty()) {
            val provider = pending.removeFirst()
            for (dependent in reverseRequired[provider].orEmpty()) {
                if (!failed.add(dependent)) continue
                val manifest = installed[dependent]?.firstOrNull()?.manifest ?: continue
                issues += ModCompatibilityIssue(manifest.name, "Required dependency cannot load: $provider", true, manifest.uniqueID)
                pending.addLast(dependent)
            }
        }
        return issues.distinct()
    }

    /** Iterative Kosaraju: exact strongly connected components, including self-loops.
     * Avoid recursive stack overflow on large mod libraries. */
    internal fun cycleComponents(edges: Map<String, Set<String>>): List<Set<String>> {
        val nodes = edges.keys + edges.values.flatten()
        val visited = hashSetOf<String>()
        val finish = mutableListOf<String>()
        for (root in nodes.sorted()) {
            val pending = ArrayDeque<Pair<String, Boolean>>()
            pending.addLast(root to false)
            while (pending.isNotEmpty()) {
                val (node, exiting) = pending.removeLast()
                if (exiting) finish += node
                else if (visited.add(node)) {
                    pending.addLast(node to true)
                    edges[node].orEmpty().sortedDescending().forEach { pending.addLast(it to false) }
                }
            }
        }
        val reverse = edges.flatMap { (from, tos) -> tos.map { it to from } }
            .groupBy({ it.first }, { it.second })
        visited.clear()
        val components = mutableListOf<Set<String>>()
        for (root in finish.asReversed()) {
            if (!visited.add(root)) continue
            val component = linkedSetOf(root)
            val pending = ArrayDeque<String>()
            pending.addLast(root)
            while (pending.isNotEmpty()) {
                for (previous in reverse[pending.removeLast()].orEmpty()) {
                    if (visited.add(previous)) { component += previous; pending.addLast(previous) }
                }
            }
            if (component.size > 1 || root in edges[root].orEmpty()) components += component
        }
        return components
    }

    fun preview(mods: List<InstalledMod>, profile: ModProfile, compatibilityAdvisory: Boolean = false): ModProfilePreview {
        val target = profile.enabledModIds.map(::id).toSet()
        val currentById = mods.groupBy { id(it.manifest.uniqueID) }
        val errors = (target - currentById.keys).sorted().map { missing ->
            ModCompatibilityIssue(profile.name, "Profile references missing mod: $missing", !compatibilityAdvisory)
        }
        val pathIssues = mods.filterNot { ModTreePaths.valid(it.folderName) }.map {
            ModCompatibilityIssue(it.manifest.name, "Unsafe folder path: expected a valid Mods-relative path", true)
        }.toMutableList()
        val unorderedSteps = mods.filter { it.enabled != (id(it.manifest.uniqueID) in target) }
            .mapNotNull { mod ->
                val enable = id(mod.manifest.uniqueID) in target
                val name = mod.folderName
                // Invalid inventory paths are reported even when no rename can be constructed.
                if (!ModTreePaths.valid(name)) return@mapNotNull null
                if (ModTreePaths.hiddenParent(name)) {
                    pathIssues += ModCompatibilityIssue(mod.manifest.name, "Hidden category; enable the category manually first", true)
                    return@mapNotNull null
                }
                val destination = runCatching { ModTreePaths.toggle(name, enable) }.getOrNull()
                if (destination == null || destination == name) {
                    pathIssues += ModCompatibilityIssue(mod.manifest.name, "Unsafe folder rename", true)
                    null
                } else ModProfileStep(mod.manifest.uniqueID, mod.manifest.name, name, destination, enable)
            }
        val graph = RequiredDependencyGraph(mods)
        val (enables, enableCycles) = graph.order(unorderedSteps.filter { it.enable }.map { id(it.uniqueId) }.toSet())
        val (disables, disableCycles) = graph.order(unorderedSteps.filterNot { it.enable }.map { id(it.uniqueId) }.toSet())
        val ranks = (disableCycles.sorted() + disables.asReversed() + enables + enableCycles.sorted())
            .withIndex().associate { it.value to it.index }
        val steps = unorderedSteps.sortedWith(compareBy<ModProfileStep> { ranks[id(it.uniqueId)] ?: Int.MAX_VALUE }.thenBy { it.fromFolder })
        // Use the same case-folded, ancestor-aware collision rules as the transaction.
        // A destination occupied by another source is not a valid rename either.
        val occupiedAndDestinations = mods.map { it.folderName } + steps.map { it.toFolder }
        val nameIssues = if (!ModTreePaths.disjoint(occupiedAndDestinations)) {
            listOf(ModCompatibilityIssue(profile.name, "Destination folder collision or overlapping mod paths", true))
        } else emptyList()
        return ModProfilePreview(fingerprint(mods), steps,
            (errors + nameIssues + pathIssues + audit(mods, target).map { if (compatibilityAdvisory) it.copy(blocking = false) else it }).distinct())
    }
}
