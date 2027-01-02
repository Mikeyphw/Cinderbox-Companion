package com.sdvsync.ui.viewmodels

import com.sdvsync.mods.*
import com.sdvsync.mods.models.InstalledMod

/** The production metadata-only projection is also the exact workload used by qualification.
 * No Android, file access, network, or transaction calls. */
internal object LocalLibraryProjection {
    data class Result(val mods: List<InstalledMod>, val folderProjection: LocalFolderProjection,
        val sectionStarts: Map<String, String>, val selectableIds: Set<String>)

    fun project(state: ModManagerState, checkpoint: () -> Unit = {}): Result {
        checkpoint()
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
            val search = LocalModSearch.Index(state.installedMods, state.searchQuery, state.searchFields)
            mods = mods.filter(search::matches)
        }

        // M25-03 R1 group/filter remains read-only and deterministic.
        val issues = state.compatibilityIssues.mapNotNull { it.uniqueId?.let(ModSelectionPolicy::normalized) }.toSet()
        if (state.groupMode != ModGroupMode.ALL) mods = mods.filter { ModSelectionPolicy.matches(it, state.groupMode, attention, issues) }

        checkpoint()
        val order = if (state.groupMode == ModGroupMode.BY_AUTHOR) ModSortOrder.AUTHOR else state.sortOrder
        val result = LocalModSortPolicy.project(mods, state.installedMods, order,
            state.sortReversed, state.groupBySort || state.groupMode == ModGroupMode.BY_AUTHOR,
            state.compatibilityIssues, attention, state.recordedInstallDates)
        mods = result.mods
        checkpoint()
        val fullSort = if (state.folderGrouping == LocalFolderGrouping.SORT) {
            if (mods.size == state.installedMods.size && (state.groupBySort || state.groupMode == ModGroupMode.BY_AUTHOR)) result
            else LocalModSortPolicy.project(state.installedMods, state.installedMods, order, state.sortReversed,
                true, state.compatibilityIssues, attention, state.recordedInstallDates)
        } else null
        checkpoint()
        val folderProjection = LocalFolderHierarchy.project(fullSort?.mods ?: state.installedMods, mods,
            state.physicalCategories, state.folderGrouping, membership, attention,
            fullSort?.sectionStarts ?: result.sectionStarts, state.folderExpansion, state.searchQuery.isNotBlank(),
            state.searchQuery.isBlank() && state.filter == ModFilter.ALL && !state.updatableOnly && state.groupMode == ModGroupMode.ALL)
        checkpoint()
        val selectableIds = state.installedMods.groupingBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.eachCount()
            .filter { (id, count) -> count == 1 && AdvancedLoadoutPolicy.validId(id) }.keys
        checkpoint()
        return Result(mods, folderProjection, result.sectionStarts, selectableIds)
    }
}
