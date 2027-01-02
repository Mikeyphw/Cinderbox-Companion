package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import java.util.Locale

enum class LocalFolderGrouping(val label: String) {
    PHYSICAL("Physical folders"), NONE("No grouping"), AUTHOR("Author"), HOST("Content pack host"),
    TYPE("Mod type"), STATUS("Enabled state"), UPDATES("Update availability"), DEPENDENCIES("Dependency status"),
    SORT("Current sort field")
}

/** Exceptions relative to one default keep Expand/Collapse all constant-size. */
data class FolderExpansion(val defaultExpanded: Boolean = true, val exceptions: Set<String> = emptySet()) {
    fun expanded(key: String): Boolean = defaultExpanded != (key in exceptions)
    fun toggle(key: String) = copy(exceptions = if (key in exceptions) exceptions - key else exceptions + key)
}

data class LocalFolderGroup(val key: String, val label: String, val depth: Int, val physicalPath: String?,
    val total: Int, val enabled: Int, val deployedEnabled: Int, val eligibleIds: Set<String>, val eligibleEnabled: Int,
    val matching: Int, val expanded: Boolean)

sealed interface LocalFolderRow {
    data class Header(val group: LocalFolderGroup) : LocalFolderRow
    data class Mod(val mod: InstalledMod, val depth: Int) : LocalFolderRow
}

data class LocalFolderProjection(val rows: List<LocalFolderRow> = emptyList()) {
    val visibleMods: List<InstalledMod> = rows.mapNotNull { (it as? LocalFolderRow.Mod)?.mod }
}

/** Pure metadata-only hierarchy. Group actions always describe the entire group,
 * not only the currently visible or search-filtered members. */
object LocalFolderHierarchy {
    private fun id(value: String) = value.lowercase(Locale.ROOT)
    private data class Segment(val key: String, val label: String, val physicalPath: String? = null)
    private class Node(val segment: Segment, val depth: Int) {
        val children = linkedMapOf<String, Node>()
        val mods = mutableListOf<InstalledMod>()
        val eligible = linkedSetOf<String>()
        var total = 0
        var enabled = 0
        var deployedEnabled = 0
        var eligibleEnabled = 0
        var matching = 0
    }

    fun project(all: List<InstalledMod>, matching: List<InstalledMod>, physicalCategories: Set<String>,
        grouping: LocalFolderGrouping, pending: Map<String, Boolean>, updates: Set<String>,
        sections: Map<String, String>, expansion: FolderExpansion, revealMatches: Boolean,
        includeEmpty: Boolean, checkpoint: () -> Unit = {}): LocalFolderProjection {
        if (grouping == LocalFolderGrouping.NONE) return LocalFolderProjection(matching.mapIndexed { index, mod ->
            if (index % 128 == 0) checkpoint()
            LocalFolderRow.Mod(mod, 0)
        })
        val byId = all.groupBy { id(it.manifest.uniqueID) }
        fun desired(mod: InstalledMod) = if (byId[id(mod.manifest.uniqueID)]?.size == 1)
            pending[id(mod.manifest.uniqueID)] ?: mod.enabled else mod.enabled
        val dependencyBlockers = if (grouping == LocalFolderGrouping.DEPENDENCIES)
            ModCompatibility.audit(all, all.filter(::desired).map { id(it.manifest.uniqueID) }.toSet())
                .filter { it.blocking }.mapNotNull { it.uniqueId?.let(::id) }.toSet()
            else emptySet()
        fun physical(path: String): List<Segment> {
            if (path.isEmpty()) return emptyList()
            var parent = ""
            return path.split('/').map { name ->
                parent = if (parent.isEmpty()) name else "$parent/$name"
                Segment("physical:$parent", name, parent)
            }
        }
        fun virtual(key: String, label: String) = listOf(Segment("${grouping.name}:$key", label))
        // Section starts are generated in sorted order. Capture every full row's
        // section separately from the filtered list so sort grouping remains whole-group.
        var section = "Other"
        val sectionByPath = if (grouping == LocalFolderGrouping.SORT) all.associate { mod ->
            sections[mod.folderName]?.let { section = it }
            mod.folderName to section
        } else emptyMap()
        fun path(mod: InstalledMod): List<Segment> = when (grouping) {
            LocalFolderGrouping.PHYSICAL -> physical(mod.folderName.substringBeforeLast('/', ""))
            LocalFolderGrouping.AUTHOR -> mod.manifest.author.trim().ifEmpty { "Unknown author" }.let { virtual(id(it), it) }
            LocalFolderGrouping.HOST -> mod.manifest.contentPackFor?.uniqueID?.let { host ->
                val key = id(host)
                virtual("host:$key", byId[key]?.singleOrNull()?.manifest?.name?.takeIf { it.isNotBlank() }?.let { "$it ($host)" } ?: host)
            } ?: virtual("no-host", "No content pack host")
            LocalFolderGrouping.TYPE -> if (mod.manifest.contentPackFor == null) virtual("smapi", "SMAPI mods") else virtual("pack", "Content packs")
            LocalFolderGrouping.STATUS -> if (desired(mod)) virtual("enabled", "Enabled") else virtual("disabled", "Disabled")
            LocalFolderGrouping.UPDATES -> if (id(mod.manifest.uniqueID) in updates) virtual("updates", "Updates available") else virtual("other", "No listed update")
            LocalFolderGrouping.DEPENDENCIES -> {
                val required = ModDependencyPolicy.requirements(mod.manifest).filter { it.isRequired }
                when {
                    desired(mod) && id(mod.manifest.uniqueID) in dependencyBlockers ->
                        virtual("blocked", "Missing or incompatible requirements")
                    required.isEmpty() -> virtual("none", "No required dependencies")
                    required.any { edge ->
                        val provider = byId[id(edge.uniqueID)]?.singleOrNull()
                        provider == null || edge.minimumVersion?.let { ModCompatibility.atLeast(provider.manifest.version, it) != true } == true
                    } -> virtual("blocked", "Missing or incompatible requirements")
                    required.any { edge -> byId[id(edge.uniqueID)]?.singleOrNull()?.let { !desired(it) } == true } ->
                        virtual("disabled", "Disabled requirements")
                    else -> virtual("ready", "Required mods enabled")
                }
            }
            LocalFolderGrouping.SORT -> sectionByPath[mod.folderName]?.let { virtual(id(it), it) }.orEmpty()
            LocalFolderGrouping.NONE -> emptyList()
        }
        val root = Node(Segment("", ""), -1)
        fun nodes(path: List<Segment>): List<Node> {
            var parent = root
            return path.map { segment -> parent.children.getOrPut(segment.key) { Node(segment, parent.depth + 1) }.also { parent = it } }
        }
        if (grouping == LocalFolderGrouping.PHYSICAL) physicalCategories.forEach { nodes(physical(it)) }
        // SORT receives section starts from the full sorted catalog, not the filter.
        val chains = HashMap<String, List<Node>>(all.size)
        for ((index, mod) in all.withIndex()) {
            if (index % 128 == 0) checkpoint()
            val key = id(mod.manifest.uniqueID)
            val unique = byId[key]?.size == 1 && AdvancedLoadoutPolicy.validId(key)
            val enabled = desired(mod)
            val chain = nodes(path(mod))
            chains[mod.folderName] = chain
            for (node in chain) {
                node.total++
                if (enabled) node.enabled++
                if (mod.enabled) node.deployedEnabled++
                if (unique && node.eligible.add(key) && enabled) node.eligibleEnabled++
            }
        }
        for ((index, mod) in matching.withIndex()) {
            if (index % 128 == 0) checkpoint()
            val chain = chains[mod.folderName] ?: nodes(path(mod))
            chain.forEach { it.matching++ }
            (chain.lastOrNull() ?: root).mods += mod
        }
        val rows = mutableListOf<LocalFolderRow>()
        fun emit(node: Node) {
            checkpoint()
            if (node !== root) {
                if (node.matching == 0 && !(includeEmpty && node.total == 0)) return
                val expanded = revealMatches || expansion.expanded(node.segment.key)
                rows += LocalFolderRow.Header(LocalFolderGroup(node.segment.key, node.segment.label,
                    node.depth, node.segment.physicalPath, node.total, node.enabled, node.deployedEnabled, node.eligible.toSet(),
                    node.eligibleEnabled, node.matching, expanded))
                if (!expanded) return
            }
            // Folders precede leaves, with deterministic order; leaves retain the user's sort.
            node.children.values.sortedWith(compareBy<Node> { id(it.segment.label) }.thenBy { it.segment.key }).forEach(::emit)
            node.mods.forEach { rows += LocalFolderRow.Mod(it, node.depth + 1) }
        }
        emit(root)
        return LocalFolderProjection(rows)
    }
}
