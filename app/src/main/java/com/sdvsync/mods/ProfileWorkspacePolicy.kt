package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.util.Locale

/** Shared local profile/search policy. No filesystem mutation or network access. */
object ProfileWorkspacePolicy {
    const val DEFAULT_ID = "ab3abda9-b4ef-4df7-8d3a-32b9d519809d"
    fun isDefault(profile: ModProfile) = profile.name.equals("Default", true) || profile.id == DEFAULT_ID
    fun defaultProfile() = ModProfile("Default", emptySet(), createdAt = 0, id = DEFAULT_ID, isProtected = true)
    fun enabled(mods: List<InstalledMod>) = mods.filter { it.enabled }.map { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }.toSet()
    fun nexusId(mod: InstalledMod): String? = mod.manifest.updateKeys.mapNotNull {
        Regex("(?i)^Nexus:([1-9][0-9]{0,11})$").matchEntire(it.trim())?.groupValues?.get(1)
    }.distinct().singleOrNull()
    fun membership(active: ModProfile, all: List<InstalledMod>, selected: Set<String>, enable: Boolean): ModProfile {
        val ids = all.map { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }.toSet()
        require(selected.isNotEmpty() && selected.all { it in ids })
        val current = enabled(all)
        val target = if (enable) current + selected else current - selected
        // Explicitly scoped to the actual local inventory; a switch remains separately reviewed.
        return active.copy(enabledModIds = target)
    }
}

enum class LocalSearchField(val title: String) {
    AUTHOR("Author"), NAME("Mod name"), GROUP("Group"), TOP_GROUP("Top-level group"), REQUIREMENTS("Requirements")
}

object LocalModSearch {
    private fun normalize(text: String) = text.replace(" ", "").lowercase(Locale.ROOT)

    /** Query-independent normalized metadata, scoped to one immutable inventory. */
    class Catalog(all: List<InstalledMod>, checkpoint: () -> Unit = {}) {
        private val namesById = all.groupBy { it.manifest.uniqueID.lowercase(Locale.ROOT) }
            .mapValues { (_, mods) -> mods.map { normalize(it.manifest.name) } }
        private fun document(mod: InstalledMod): Map<LocalSearchField, List<String>> {
            val manifest = mod.manifest
            val group = mod.folderName.substringBeforeLast('/', "")
            val requirements = ModDependencyPolicy.dependencies(manifest).map { it.uniqueID } +
                listOfNotNull(ModDependencyPolicy.contentPackFor(manifest)?.uniqueID)
            return mapOf(
                LocalSearchField.AUTHOR to listOf(normalize(manifest.author)),
                LocalSearchField.NAME to listOf(normalize(manifest.name)),
                LocalSearchField.GROUP to listOf(group, mod.folderName, manifest.contentPackFor?.uniqueID.orEmpty()).map(::normalize),
                LocalSearchField.TOP_GROUP to listOf(group.substringBefore('/'), manifest.contentPackFor?.uniqueID.orEmpty()).map(::normalize),
                LocalSearchField.REQUIREMENTS to requirements.flatMap { id ->
                    listOf(normalize(id)) + namesById[id.lowercase(Locale.ROOT)].orEmpty()
                }
            )
        }
        private val documents = java.util.IdentityHashMap<InstalledMod, Map<LocalSearchField, List<String>>>().apply {
            all.forEachIndexed { index, mod ->
                if (index % 128 == 0) checkpoint()
                put(mod, document(mod))
            }
        }
        fun query(query: String, fields: Set<LocalSearchField>): (InstalledMod) -> Boolean {
            val q = normalize(query)
            return { mod ->
                q.isBlank() || fields.isEmpty() || (documents[mod] ?: document(mod)).let { doc ->
                    fields.any { field -> doc[field].orEmpty().any { q in it } }
                }
            }
        }
    }

    class Index(all: List<InstalledMod>, query: String, fields: Set<LocalSearchField>) {
        private val predicate = Catalog(all).query(query, fields)
        fun matches(mod: InstalledMod): Boolean = predicate(mod)
    }

    fun matches(mod: InstalledMod, query: String, fields: Set<LocalSearchField>, all: List<InstalledMod>): Boolean =
        Index(all, query, fields).matches(mod)
}
