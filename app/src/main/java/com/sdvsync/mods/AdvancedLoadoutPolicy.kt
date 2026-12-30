package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.util.Locale

data class LoadoutComparison(val onlyLeft: Set<String>, val onlyRight: Set<String>, val common: Int)
data class LoadoutPlan(val source: ModProfile, val target: ModProfile, val included: Set<String>,
                       val omitted: Set<String>, val missing: Set<String>, val ambiguous: Set<String>,
                       val issues: List<String>, val preview: ModProfilePreview,
                       val provider: String? = null, val filesystemWitness: String? = null,
                       val displayRevision: Long? = null,
                       val membershipChanges: Map<String, Boolean>? = null,
                       val membershipErrors: Map<String, String> = emptyMap(),
                       val membershipGuardIds: Set<String> = emptySet()) {
    val canSwitch: Boolean get() = preview.blockers.isEmpty()
}

object AdvancedLoadoutPolicy {
    fun key(id: String) = id.lowercase(Locale.ROOT)
    fun ids(profile: ModProfile) = profile.enabledModIds.map(::key).toSet()
    fun compare(left: ModProfile, right: ModProfile): LoadoutComparison {
        val a = ids(left); val b = ids(right)
        return LoadoutComparison(a - b, b - a, (a intersect b).size)
    }
    private val idPattern = Regex("[a-z0-9_.-]{1,128}")
    fun validId(id: String) = idPattern.matches(id)
    fun validSaveName(name: String) = name.length in 1..255 && name != "." && name != ".." &&
        !name.startsWith(".") && name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }

    /** Traverse installed required edges only. Missing providers remain in the proposed
     * IDs as advisory findings; optional dependencies are intentionally left alone. */
    fun plan(profile: ModProfile, mods: List<InstalledMod>, includeRequired: Boolean, omitMissing: Boolean): LoadoutPlan {
        val original = ids(profile)
        require(original.all(::validId))
        val groups = mods.groupBy { key(it.manifest.uniqueID) }
        val omitted = if (omitMissing) original.filter { groups[it].isNullOrEmpty() }.toSet() else emptySet()
        val selected = (original - omitted).toMutableSet()
        val pending = ArrayDeque<String>()
        selected.sorted().forEach(pending::addLast)
        val scanned = mutableSetOf<String>()
        val problems = mutableSetOf<String>()
        val edges = mutableMapOf<String, Set<String>>()
        while (pending.isNotEmpty()) {
            val id = pending.removeFirst()
            if (!scanned.add(id)) continue
            val manifest = groups[id]?.singleOrNull()?.manifest ?: continue
            val deps = ModDependencyPolicy.dependencies(manifest).filter { it.isRequired }.map { it.uniqueID to it.minimumVersion } +
                listOfNotNull(ModDependencyPolicy.contentPackFor(manifest)?.let { it.uniqueID to it.minimumVersion })
            val required = mutableSetOf<String>()
            for ((raw, minimum) in deps) {
                val dep = key(raw)
                if (!validId(dep)) { problems += "$id has an invalid required dependency ID"; continue }
                required += dep
                if (includeRequired && dep !in selected) {
                    selected += dep
                    pending.addLast(dep)
                }
                if (dep !in selected) problems += "$id requires $dep (not selected)"
                val provider = groups[dep]?.singleOrNull()?.manifest
                if (provider != null && minimum != null && ModUpdatePolicy.assess(minimum, provider.version) !in
                    setOf(UpdateAssessment.NEWER, UpdateAssessment.CURRENT)) {
                    problems += "$id requires $dep ≥ $minimum (installed ${provider.version})"
                }
            }
            edges[id] = required
        }
        // Detect selected required cycles without recursion. A residual may include
        // dependents of a cycle; report the cycle as an advisory finding, not an exact diagnosis.
        val remaining = selected.associateWith { id -> edges[id].orEmpty().count { it in selected } }.toMutableMap()
        val ready = ArrayDeque<String>()
        remaining.filterValues { it == 0 }.keys.forEach(ready::addLast)
        var resolved = 0
        val reverse = edges.flatMap { (id, deps) -> deps.map { it to id } }.groupBy({ it.first }, { it.second })
        while (ready.isNotEmpty()) {
            val id = ready.removeFirst(); resolved++
            for (dependent in reverse[id].orEmpty()) {
                val count = remaining.getValue(dependent) - 1
                remaining[dependent] = count
                if (count == 0) ready.addLast(dependent)
            }
        }
        if (resolved != selected.size) problems += "Selected loadout contains a required dependency cycle"
        val target = profile.copy(enabledModIds = selected.toSet())
        return LoadoutPlan(profile, target, selected - original, omitted,
            selected.filter { groups[it].isNullOrEmpty() }.toSet(),
            selected.filter { (groups[it]?.size ?: 0) > 1 }.toSet(), problems.toList(),
            ModCompatibility.preview(mods, target, compatibilityAdvisory = true))
    }

    /** Only call after the provider has verified every physical move (or for prediction). */
    fun postimage(mods: List<InstalledMod>, preview: ModProfilePreview): List<InstalledMod> {
        val moves = preview.steps.associateBy { it.fromFolder }
        return mods.map { mod ->
            moves[mod.folderName]?.let { step ->
                val root = mod.folderPath.removeSuffix(mod.folderName)
                mod.copy(folderName = step.toFolder, folderPath = root + step.toFolder, enabled = step.enable)
            } ?: mod
        }
    }

    fun afterFingerprint(mods: List<InstalledMod>, preview: ModProfilePreview): String =
        ModCompatibility.fingerprint(postimage(mods, preview))
}
