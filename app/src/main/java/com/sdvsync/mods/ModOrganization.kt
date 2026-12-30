package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import java.util.Locale

enum class OrganizationAction { ENABLE, DISABLE, MOVE, RENAME_CATEGORY, CREATE_CATEGORY, REMOVE_EMPTY_CATEGORY, UNDO }

data class OrganizationRequest(
    val action: OrganizationAction,
    val selectedIds: Set<String> = emptySet(),
    val sourceCategory: String = "",
    val destinationCategory: String = "",
    val expectedScope: String? = null,
    val expectedPaths: Map<String, String> = emptyMap()
)

data class OrganizationStep(val from: String, val to: String)

data class OrganizationInventory(
    val categories: List<String>,
    val installed: List<InstalledMod>,
    val hasUndo: Boolean,
    val provider: String = "DIRECT",
    val scope: String? = null
)

data class OrganizationPreview(
    val request: OrganizationRequest,
    val steps: List<OrganizationStep>,
    val affectedMods: Int,
    val inventoryFingerprint: String,
    val filesystemWitness: String,
    val provider: String = "DIRECT"
)

/** Paths and identities are checked again against disk and the transaction's exact byte review. */
internal object ModOrganization {
    private fun categoryName(path: String): Boolean = path.isEmpty() ||
        (ModTreePaths.valid(path) && !ModTreePaths.disabled(path) &&
            path.split('/').none { it.endsWith(".disabled", true) })
    private fun id(value: String) = value.lowercase(Locale.ROOT)
    private fun parent(path: String) = path.substringBeforeLast('/', "")
    private fun join(category: String, name: String) = if (category.isEmpty()) name else "$category/$name"

    fun validateInventory(mods: List<InstalledMod>) {
        require(mods.map { id(it.manifest.uniqueID) }.distinct().size == mods.size) {
            "Duplicate UniqueIDs; resolve them in Mod health first"
        }
        validatePaths(mods)
    }

    fun validatePaths(mods: List<InstalledMod>) {
        require(ModTreePaths.disjoint(mods.map { it.folderName })) { "Unsafe or ambiguous mod inventory" }
    }

    fun plan(request: OrganizationRequest, mods: List<InstalledMod>, categories: List<String>):
        Pair<BulkMoveKind, List<ProfileFolderMove>> {
        validatePaths(mods)
        if (request.action in setOf(OrganizationAction.ENABLE, OrganizationAction.DISABLE)) validateInventory(mods)
        val existing = categories.toSet() + ""
        fun requireCategory(path: String) {
            require(categoryName(path) && path in existing) { "Select an existing visible category" }
        }
        val (kind, moves) = when (request.action) {
            OrganizationAction.ENABLE, OrganizationAction.DISABLE -> {
                val preview = ModSelectionPolicy.preview(mods, request.selectedIds,
                    request.action == OrganizationAction.ENABLE, maxInventory = ModSelectionPolicy.MAX_SELECTION)
                require(preview.blockers.isEmpty()) { "Toggle blocked by the current mod dependencies" }
                BulkMoveKind.TOGGLE to preview.steps.map { ProfileFolderMove(it.fromFolder, it.toFolder) }
            }
            OrganizationAction.MOVE -> {
                requireCategory(request.destinationCategory)
                val ids = request.selectedIds.map(::id).toSet()
                require(ids.isNotEmpty() && ids.size <= ModSelectionPolicy.MAX_SELECTION) { "Select 1–${ModSelectionPolicy.MAX_SELECTION} mods" }
                val selected = mods.filter { id(it.manifest.uniqueID) in ids }
                val counts = selected.groupingBy { id(it.manifest.uniqueID) }.eachCount()
                require(ids.all { counts[it] == 1 }) {
                    "Missing or duplicate selected mod; select uniquely identified mods"
                }
                if (request.expectedPaths.isNotEmpty()) require(selected.associate { id(it.manifest.uniqueID) to it.folderName } == request.expectedPaths) {
                    "Selected mod paths changed; refresh folders before moving"
                }
                BulkMoveKind.RELOCATE to selected.mapNotNull { mod ->
                    require(!ModTreePaths.hiddenParent(mod.folderName)) {
                        "Enable the hidden parent category manually before moving ${mod.folderName}"
                    }
                    val to = join(request.destinationCategory, mod.folderName.substringAfterLast('/'))
                    require(ModTreePaths.valid(to)) { "Unsafe destination: $to" }
                    if (to == mod.folderName) null else ProfileFolderMove(mod.folderName, to)
                }.sortedBy { it.from }
            }
            OrganizationAction.RENAME_CATEGORY -> {
                requireCategory(request.sourceCategory)
                require(request.sourceCategory.isNotEmpty()) { "Cannot rename Mods root" }
                val to = request.destinationCategory
                require(categoryName(to) && to.isNotEmpty() && parent(to) == parent(request.sourceCategory) &&
                    id(to) != id(request.sourceCategory)) { "Choose a distinct sibling category name" }
                require(existing.none { id(it) == id(to) }) { "Destination category already exists" }
                // A longer category name must not invalidate any descendant folder path.
                categories.filter { it.startsWith(request.sourceCategory + "/") }.forEach {
                    require(ModTreePaths.valid(to + it.removePrefix(request.sourceCategory))) {
                        "Renamed category would create an unsafe category path"
                    }
                }
                mods.filter { it.folderName.startsWith(request.sourceCategory + "/") }.forEach {
                    require(ModTreePaths.valid(to + it.folderName.removePrefix(request.sourceCategory))) {
                        "Renamed category would create an unsafe mod path"
                    }
                }
                BulkMoveKind.CATEGORY_RENAME to listOf(ProfileFolderMove(request.sourceCategory, to))
            }
            OrganizationAction.CREATE_CATEGORY -> {
                val to = request.destinationCategory
                require(to.isNotEmpty() && categoryName(to)) { "Unsafe category name" }
                requireCategory(parent(to))
                require(existing.none { id(it) == id(to) }) { "Category already exists" }
                BulkMoveKind.CATEGORY_CREATE to listOf(ProfileFolderMove("", to))
            }
            OrganizationAction.REMOVE_EMPTY_CATEGORY -> {
                requireCategory(request.sourceCategory)
                require(request.sourceCategory.isNotEmpty()) { "Cannot remove Mods root" }
                require(mods.none { it.folderName.startsWith(request.sourceCategory + "/") }) {
                    "Category contains installed mods"
                }
                BulkMoveKind.CATEGORY_REMOVE to listOf(ProfileFolderMove(request.sourceCategory, ""))
            }
            OrganizationAction.UNDO -> error("Undo must be constructed from the durable transaction receipt")
        }
        require(moves.isNotEmpty()) { "No folder changes needed" }
        val endpoints = moves.flatMap { listOf(it.from, it.to) }.filter { it.isNotEmpty() }
        require(ModTreePaths.disjoint(endpoints)) { "Selected folders collide at the destination" }
        val occupied = mods.map { id(it.folderName) }.toSet()
        require(moves.none { it.to.isNotEmpty() && id(it.to) in occupied }) { "Another mod occupies the destination" }
        return kind to moves
    }

    fun affectedMods(moves: List<ProfileFolderMove>, mods: List<InstalledMod>): Int =
        mods.count { mod -> moves.any { it.from.isNotEmpty() &&
            (mod.folderName == it.from || mod.folderName.startsWith(it.from + "/")) } }

    /** Undo of enable/disable must be safe for the CURRENT dependency graph, not merely byte-identical. */
    fun validateUndo(kind: BulkMoveKind, moves: List<ProfileFolderMove>, mods: List<InstalledMod>) {
        if (kind != BulkMoveKind.TOGGLE) return
        validateInventory(mods)
        val byFolder = mods.associateBy { it.folderName }
        val selected = moves.map { requireNotNull(byFolder[it.from]) { "Undo source mod missing" } }
        val directions = moves.map { !ModTreePaths.disabled(it.to) }.distinct()
        require(directions.size == 1) { "Undo contains mixed enable/disable changes" }
        val plan = ModSelectionPolicy.preview(mods, selected.map { it.manifest.uniqueID }.toSet(),
            directions.single(), maxInventory = ModSelectionPolicy.MAX_SELECTION)
        require(plan.blockers.isEmpty() && plan.steps.map { ProfileFolderMove(it.fromFolder, it.toFolder) }.toSet() == moves.toSet()) {
            "Undo is blocked by the current dependency graph; review mod health first"
        }
    }

    /** Observation alone never authorizes writes. Operator must explicitly attest stopped game. */
    fun permitsReviewedWrite(stoppedAcknowledged: Boolean, observation: GameSessionObservation): Boolean =
        stoppedAcknowledged && observation != GameSessionObservation.RUNNING
}
