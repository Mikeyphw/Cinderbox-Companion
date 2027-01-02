package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import java.util.Locale

/** Only cached catalog fields; no provider, file or network access. */
enum class ModSortOrder(val label: String, val first: String, val reverse: String, val canGroup: Boolean = true) {
    NAME("Mod name", "A–Z", "Z–A", false),
    AUTHOR("Author", "A–Z", "Z–A"),
    ID("Mod ID", "A–Z", "Z–A", false),
    STATUS("Enabled state", "Enabled first", "Disabled first"),
    TYPE("Mod type", "SMAPI mods first", "Content packs first"),
    TARGET("Content pack target", "A–Z", "Z–A"),
    COMPATIBILITY("Compatibility", "Problems first", "No reported problems first"),
    UPDATE("Update availability", "Updates first", "No listed update first"),
    CONFIG("Configuration", "With configs first", "Without configs first"),
    INSTALLED("Installation date (recorded)", "Newest first", "Oldest first", false),
    MODIFIED("Manifest modified (cached)", "Newest first", "Oldest first", false),
    SIZE("Mod size (cached)", "Largest first", "Smallest first", false)
}

data class LocalModSortResult(val mods: List<InstalledMod>, val sectionStarts: Map<String, String>,
    val groupKeys: Map<String, Pair<String, String>> = emptyMap()) {
    /** Filtering a full stable sort preserves its comparator order. Derive section
     * titles from the first surviving row, not the unfiltered group's label. */
    fun filtered(matches: Set<String>, grouped: Boolean): LocalModSortResult {
        val selected = mods.filter { it.folderName in matches }
        val sections = linkedMapOf<String, String>()
        var previous: String? = null
        if (grouped) for (mod in selected) {
            val (identity, title) = groupKeys[mod.folderName] ?: continue
            if (identity != previous) sections[mod.folderName] = title
            previous = identity
        }
        return LocalModSortResult(selected, sections)
    }
}

object LocalModSortPolicy {
    private fun key(value: String) = value.trim().lowercase(Locale.ROOT)

    private data class SortKey(val unknown: Boolean = false, val number: Long = 0L,
                               val text: String = "", val identity: String = "", val title: String = "")
    private data class Row(val mod: InstalledMod, val value: SortKey,
                           val name: String = key(mod.manifest.name),
                           val id: String = key(mod.manifest.uniqueID))

    fun project(
        mods: List<InstalledMod>, all: List<InstalledMod>, order: ModSortOrder,
        reversed: Boolean, grouped: Boolean, issues: List<ModCompatibilityIssue>,
        updateIds: Set<String>, installedDates: Map<String, Long> = emptyMap(), checkpoint: () -> Unit = {}
    ): LocalModSortResult {
        val severity = if (order == ModSortOrder.COMPATIBILITY)
            issues.mapNotNull { issue -> issue.uniqueId?.let { key(it) to if (issue.blocking) 0L else 1L } }
                .groupBy({ it.first }, { it.second }).mapValues { (_, values) -> values.minOrNull() ?: 2L }
        else emptyMap()
        val hosts = if (order == ModSortOrder.TARGET)
            all.groupBy { key(it.manifest.uniqueID) }.mapValues { (_, rows) -> rows.singleOrNull()?.manifest?.name }
        else emptyMap()
        val updates = if (order == ModSortOrder.UPDATE) updateIds.map(::key).toSet() else emptySet()
        fun textValue(value: String, unknownTitle: String): SortKey {
            val normalized = key(value)
            return SortKey(unknown = normalized.isEmpty(), text = normalized, identity = normalized,
                title = value.trim().ifBlank { unknownTitle })
        }
        fun rank(number: Long, title: String, unknown: Boolean = false) =
            SortKey(unknown = unknown, number = number, identity = number.toString(), title = title)
        val rows = mods.mapIndexed { index, mod ->
            if (index % 128 == 0) checkpoint()
            val m = mod.manifest
            val value = when (order) {
                ModSortOrder.NAME -> textValue(m.name, "Unknown name")
                ModSortOrder.AUTHOR -> textValue(m.author, "Unknown author")
                ModSortOrder.ID -> textValue(m.uniqueID, "Unknown ID")
                ModSortOrder.STATUS -> if (mod.enabled) rank(0, "Enabled") else rank(1, "Disabled")
                ModSortOrder.TYPE -> if (m.contentPackFor == null) rank(0, "SMAPI mods") else rank(1, "Content packs")
                ModSortOrder.TARGET -> {
                    val target = m.contentPackFor?.uniqueID
                    if (target.isNullOrBlank()) SortKey(unknown = true, title = "No content pack target")
                    else {
                        val id = key(target)
                        val name = hosts[id]?.takeIf { it.isNotBlank() }
                        val title = if (name == null) target else "$name ($target)"
                        SortKey(text = key(name ?: target), identity = id, title = title)
                    }
                }
                ModSortOrder.COMPATIBILITY -> when (severity[key(m.uniqueID)]) {
                    0L -> rank(0, "Blocking problems")
                    1L -> rank(1, "Warnings")
                    else -> rank(2, "No reported issues")
                }
                ModSortOrder.UPDATE -> if (key(m.uniqueID) in updates) rank(0, "Updates available") else rank(1, "No listed update")
                ModSortOrder.CONFIG -> when (mod.hasConfig) {
                    true -> rank(0, "With configs")
                    false -> rank(1, "Without configs")
                    null -> rank(2, "Config status unknown", unknown = true)
                }
                // Existing inventory timestamp is manifest mtime, not a trustworthy install date.
                // No invented sizes or dates: unavailable metadata stays last in either direction.
                ModSortOrder.INSTALLED -> {
                    val date = installedDates[key(m.uniqueID)] ?: 0L
                    SortKey(unknown = date <= 0, number = -date.coerceAtLeast(0))
                }
                ModSortOrder.MODIFIED -> SortKey(unknown = mod.installedAt <= 0, number = -mod.installedAt.coerceAtLeast(0))
                ModSortOrder.SIZE -> SortKey(unknown = mod.fileSize <= 0, number = -mod.fileSize.coerceAtLeast(0))
            }
            Row(mod, value)
        }
        val primary = compareBy<Row> { it.value.number }.thenBy { it.value.text }.thenBy { it.value.identity }
        val comparator = compareBy<Row> { it.value.unknown }
            .then(if (reversed) primary.reversed() else primary)
            .thenBy { it.name }.thenBy { it.id }.thenBy { it.mod.folderName }
        checkpoint()
        val sorted = rows.sortedWith(comparator)
        checkpoint()
        val sections = linkedMapOf<String, String>()
        val groupKeys = linkedMapOf<String, Pair<String, String>>()
        if (grouped && order.canGroup) {
            var previous: String? = null
            for (row in sorted) {
                val current = row.value.identity
                groupKeys[row.mod.folderName] = current to row.value.title
                if (current != previous) sections[row.mod.folderName] = row.value.title
                previous = current
            }
        }
        return LocalModSortResult(sorted.map { it.mod }, sections, groupKeys)
    }
}
