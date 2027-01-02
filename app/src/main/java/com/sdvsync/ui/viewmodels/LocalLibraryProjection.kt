package com.sdvsync.ui.viewmodels

import com.sdvsync.mods.*
import com.sdvsync.mods.models.InstalledMod

/** The production metadata-only projection is also the exact workload used by qualification.
 * No Android, file access, network, or transaction calls. */
internal object LocalLibraryProjection {
    data class Result(val mods: List<InstalledMod>, val folderProjection: LocalFolderProjection,
        val sectionStarts: Map<String, String>, val selectableIds: Set<String>)

    /** One bounded cache per ViewModel; never spans storage scope or inventory identity.
     * Cancelled jobs may finish computing, but cannot publish stale state. */
    class Cache {
        private var entry: Entry? = null
        @Synchronized internal fun inventory(state: ModManagerState): Entry {
            val current = entry
            if (current != null && current.mods === state.installedMods && current.scope == state.folderScope) return current
            return Entry(state.installedMods, state.folderScope).also { entry = it }
        }
    }
    internal data class SortInputs(val order: ModSortOrder, val reversed: Boolean,
        val issues: List<ModCompatibilityIssue>, val attention: Set<String>, val dates: Map<String, Long>)
    internal class Entry(val mods: List<InstalledMod>, val scope: String?) {
        val selectableIds by lazy {
            mods.groupingBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.eachCount()
                .filter { (id, count) -> count == 1 && AdvancedLoadoutPolicy.validId(id) }.keys
        }
        @Volatile private var catalog: LocalModSearch.Catalog? = null
        @Volatile private var sort: Pair<SortInputs, LocalModSortResult>? = null
        fun search(checkpoint: () -> Unit): LocalModSearch.Catalog =
            catalog ?: LocalModSearch.Catalog(mods, checkpoint).also { checkpoint(); catalog = it }
        fun sorted(state: ModManagerState, order: ModSortOrder, attention: Set<String>,
            checkpoint: () -> Unit): LocalModSortResult {
            val inputs = SortInputs(order, state.sortReversed,
                if (order == ModSortOrder.COMPATIBILITY) state.compatibilityIssues else emptyList(),
                if (order == ModSortOrder.UPDATE) attention else emptySet(),
                if (order == ModSortOrder.INSTALLED) state.recordedInstallDates else emptyMap())
            sort?.takeIf { it.first == inputs }?.let { return it.second }
            return LocalModSortPolicy.project(mods, state.installedMods, order, inputs.reversed, true,
                inputs.issues, inputs.attention, inputs.dates, checkpoint).also { checkpoint(); sort = inputs to it }
        }
    }

    fun project(state: ModManagerState, cache: Cache = Cache(), checkpoint: () -> Unit = {}): Result {
        checkpoint()
        val entry = cache.inventory(state)
        var mods = state.installedMods
        val membership = state.effectiveMembership()

        val attention = state.updates.keys.map(ModSelectionPolicy::normalized).toSet()
        // Filter
        mods = when (state.filter) {
            ModFilter.ALL -> mods
            ModFilter.ENABLED -> mods.filter { membership[ModSelectionPolicy.normalized(it.manifest.uniqueID)] ?: it.enabled }
            ModFilter.DISABLED -> mods.filter { !(membership[ModSelectionPolicy.normalized(it.manifest.uniqueID)] ?: it.enabled) }
            ModFilter.HAS_UPDATE -> mods.filter { mod -> ModSelectionPolicy.normalized(mod.manifest.uniqueID) in attention }
            ModFilter.HAS_CONFIG -> mods.filter { it.hasConfig == true }
        }

        checkpoint()
        // Independent column selection and update filter, matching Stardrop's OR search.
        if (state.updatableOnly) mods = mods.filter { mod -> ModSelectionPolicy.normalized(mod.manifest.uniqueID) in attention }
        if (state.searchQuery.isNotBlank() && state.searchFields.isNotEmpty()) {
            val search = entry.search(checkpoint).query(state.searchQuery, state.searchFields)
            mods = mods.filter(search)
        }

        // M25-03 R1 group/filter remains read-only and deterministic.
        val issues = state.compatibilityIssues.mapNotNull { it.uniqueId?.let(ModSelectionPolicy::normalized) }.toSet()
        if (state.groupMode != ModGroupMode.ALL) mods = mods.filter { ModSelectionPolicy.matches(it, state.groupMode, attention, issues) }

        checkpoint()
        val order = if (state.groupMode == ModGroupMode.BY_AUTHOR) ModSortOrder.AUTHOR else state.sortOrder
        val grouped = state.groupBySort || state.groupMode == ModGroupMode.BY_AUTHOR
        val sorted = entry.sorted(state, order, attention, checkpoint)
        val result = if (mods === state.installedMods) {
            if (grouped) sorted else LocalModSortResult(sorted.mods, emptyMap())
        } else sorted.filtered(mods.map { it.folderName }.toSet(), grouped)
        mods = result.mods
        val fullSort = sorted.takeIf { state.folderGrouping == LocalFolderGrouping.SORT }
        checkpoint()
        val folderProjection = LocalFolderHierarchy.project(fullSort?.mods ?: state.installedMods, mods,
            state.physicalCategories, state.folderGrouping, membership, attention,
            fullSort?.sectionStarts ?: result.sectionStarts, state.folderExpansion, state.searchQuery.isNotBlank(),
            state.searchQuery.isBlank() && state.filter == ModFilter.ALL && !state.updatableOnly && state.groupMode == ModGroupMode.ALL, checkpoint)
        checkpoint()
        val selectableIds = entry.selectableIds
        checkpoint()
        return Result(mods, folderProjection, result.sectionStarts, selectableIds)
    }
}
