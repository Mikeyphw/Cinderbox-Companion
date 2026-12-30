package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod

/** Display identity only. Deployment and organization still require their physical witnesses. */
object LocalSelectionIdentity {
    fun witness(mod: InstalledMod): String = mod.localInstanceId?.let { "instance:$it" }
        ?: "path:${mod.folderPath}\u0000${mod.manifest.version}"

    fun eligible(mods: List<InstalledMod>): Map<String, String> = mods
        .groupBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
        .filter { (id, copies) -> AdvancedLoadoutPolicy.validId(id) && copies.size == 1 }
        .mapValues { (_, copies) -> witness(copies.single()) }

    fun retain(selected: Set<String>, before: List<InstalledMod>, after: List<InstalledMod>): Set<String> {
        if (selected.isEmpty()) return emptySet()
        val old = eligible(before)
        val current = eligible(after)
        return selected.filterTo(mutableSetOf()) { old[it] != null && old[it] == current[it] }
    }

    fun merge(selected: Set<String>, incoming: Set<String>): Set<String>? =
        (selected + incoming).takeIf { it.size <= ModSelectionPolicy.MAX_SELECTION }
}
