package com.sdvsync.diagnostics

import com.sdvsync.ui.policy.WorkspaceTab

enum class OperationArea(val title: String) {
    LOCAL("Local Mods"), DISCOVER("Discover Mods"), STEAM("Steam & Saves"), SYSTEM("System")
}

/** Closed routing contract; display strings are never navigation identifiers. */
enum class OperationDestination(val route: String, val tab: WorkspaceTab? = null) {
    QUEUE("download_queue"), DEPENDENCIES("download_queue"),
    LOCAL_HEALTH(WorkspaceTab.HEALTH.route, WorkspaceTab.HEALTH),
    PROFILES(WorkspaceTab.PROFILES.route, WorkspaceTab.PROFILES),
    MOD_BACKUPS(WorkspaceTab.MOD_BACKUPS.route, WorkspaceTab.MOD_BACKUPS),
    CLOUD(WorkspaceTab.CLOUD.route, WorkspaceTab.CLOUD),
    SAVE_BACKUPS(WorkspaceTab.SAVE_BACKUPS.route, WorkspaceTab.SAVE_BACKUPS),
    GAME_FILES(WorkspaceTab.GAME_FILES.route, WorkspaceTab.GAME_FILES),
    SMAPI("smapi_overview"), HEALTH("installation_health"), SYNC_LOG("sync_log")
}

data class WorkspaceOperation(val card: CenterItem, val area: OperationArea, val destination: OperationDestination)

object WorkspaceOperationsPolicy {
    private val activeStatuses = setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING")
    private val attentionStatuses = setOf("PAUSED", "VERIFY_REQUIRED", "BLOCKED", "INTERRUPTED", "FAILED", "REVIEW_REQUIRED")
    private val finishedStatuses = setOf("INSTALLED", "COMPLETED", "DISCARDED", "CANCELLED")

    fun build(
        legacy: List<CenterItem>,
        evidence: OperationCenterEvidence?,
        active: Map<WorkspaceActivityKind, Int>
    ): List<WorkspaceOperation> {
        val result = mutableListOf<WorkspaceOperation>()
        fun add(id: String, title: String, status: CenterStatus, detail: String,
                area: OperationArea, destination: OperationDestination, action: String) {
            result += WorkspaceOperation(CenterItem(id, title, status, detail, action), area, destination)
        }
        val states = evidence?.downloadStatuses
        val liveMod = legacy.firstOrNull { it.id == "mod_download" }
        if (states != null) {
            val running = states.count { it in activeStatuses }
            // The separate archive card represents retained receipts. Keep journal review
            // counts visible even when a receipt is missing; they are not additive totals.
            val attention = states.count { it in attentionStatuses }
            val finished = states.count { it in finishedStatuses }
            add("mod_queue_active", "Mod transfers",
                if (running > 0 || liveMod?.status == CenterStatus.ACTIVE) CenterStatus.ACTIVE else CenterStatus.IDLE,
                "$running queued or marked active in the journal; execution may require reconciliation.", OperationArea.DISCOVER,
                OperationDestination.QUEUE, "Open downloads")
            if (attention > 0 || liveMod?.status == CenterStatus.ACTION_REQUIRED)
                add("mod_queue_attention", "Download follow-up", CenterStatus.ACTION_REQUIRED,
                    "$attention retained journal entries need inspection (includes review states).",
                    OperationArea.DISCOVER, OperationDestination.QUEUE, "Inspect queue")
            if (finished > 0) add("mod_queue_history", "Download history", CenterStatus.COMPLETED,
                "$finished finished entries, including cancellations and discards.",
                OperationArea.DISCOVER, OperationDestination.QUEUE, "Open history")
        } else if (evidence != null) {
            add("mod_queue_unavailable", "Download journal unavailable", CenterStatus.ACTION_REQUIRED,
                "Open Downloads to inspect retained transfers; queue totals could not be read.",
                OperationArea.DISCOVER, OperationDestination.QUEUE, "Open downloads")
        }
        if (states == null && liveMod != null && liveMod.status != CenterStatus.IDLE)
            result += WorkspaceOperation(liveMod, OperationArea.DISCOVER, OperationDestination.QUEUE)
        if (evidence != null) {
            val count = evidence.reviewCount
            if (count == null || count > 0) add("mod_review", "Archive reviews", CenterStatus.ACTION_REQUIRED,
                if (count == null) "Review storage could not be fully inspected."
                else "$count retained archive or receipt entries. Explicit review is required.",
                OperationArea.LOCAL, OperationDestination.QUEUE, "Open archive reviews")
            val dependencies = evidence.dependencyCount
            if (dependencies == null || dependencies > 0) add("dependency_queue", "Dependency queue", CenterStatus.ACTION_REQUIRED,
                if (dependencies == null) "Saved dependency selections could not be read."
                else "$dependencies selected exact files. Check the dependency queue for remaining work.",
                OperationArea.DISCOVER, OperationDestination.DEPENDENCIES, "Open dependency queue")
        }
        if (evidence?.journals?.contains("mod_organization") == true)
            add("mod_organization", "Mod organization checkpoint",
                if ((active[WorkspaceActivityKind.MOD_BULK] ?: 0) > 0) CenterStatus.ACTIVE else CenterStatus.ACTION_REQUIRED,
                "Inspect the reviewed organization workflow before attempting further changes.",
                OperationArea.LOCAL, OperationDestination.LOCAL_HEALTH, "Open mod health")
        for (item in legacy) {
            val destination = when (item.id) {
                "game_download", "download", "cinderbox_apk" -> OperationDestination.GAME_FILES
                "smapi" -> OperationDestination.SMAPI
                "mod_install", "mod_batch" -> OperationDestination.LOCAL_HEALTH
                "mod_profile" -> OperationDestination.PROFILES
                "game_repair" -> OperationDestination.HEALTH
                "save_restore" -> OperationDestination.SAVE_BACKUPS
                "sync" -> OperationDestination.SYNC_LOG
                else -> continue
            }
            val area = when (item.id) {
                "mod_install", "mod_batch", "mod_profile" -> OperationArea.LOCAL
                "cinderbox_apk", "game_repair" -> OperationArea.SYSTEM
                else -> OperationArea.STEAM
            }
            val action = when (destination) {
                OperationDestination.LOCAL_HEALTH -> "Open mod health"
                OperationDestination.PROFILES -> "Open profiles"
                OperationDestination.SAVE_BACKUPS -> "Open save backups"
                OperationDestination.SMAPI -> "Open SMAPI"
                OperationDestination.GAME_FILES -> "Open game files"
                else -> item.action
            }
            val marker = item.id in setOf("download", "mod_install", "mod_profile", "mod_batch", "game_repair", "save_restore")
            val markerActive = when (item.id) {
                "download" -> legacy.any { it.id == "game_download" && it.status == CenterStatus.ACTIVE }
                "mod_install", "mod_batch" -> (active[WorkspaceActivityKind.MOD_INSTALL] ?: 0) > 0
                "mod_profile" -> (active[WorkspaceActivityKind.MOD_PROFILE] ?: 0) > 0
                "save_restore" -> (active[WorkspaceActivityKind.SAVE_RESTORE] ?: 0) > 0
                else -> false
            }
            val card = if (marker) item.copy(status = if (markerActive) CenterStatus.ACTIVE else item.status, title = item.title.replace("Interrupted game download", "Game download checkpoint"),
                detail = "Recovery checkpoint present. Inspect the relevant workflow if it is no longer running.", action = action)
            else item.copy(action = action)
            result += WorkspaceOperation(card, area, destination)
        }
        for ((kind, count) in active) {
            if (count <= 0) continue
            val (title, area, destination) = when (kind) {
                WorkspaceActivityKind.MOD_INSTALL -> Triple("Reviewed mod installation", OperationArea.LOCAL, OperationDestination.QUEUE)
                WorkspaceActivityKind.MOD_BULK -> Triple("Reviewed bulk changes", OperationArea.LOCAL, OperationDestination.LOCAL_HEALTH)
                WorkspaceActivityKind.MOD_PROFILE -> Triple("Reviewed profile switch", OperationArea.LOCAL, OperationDestination.PROFILES)
                WorkspaceActivityKind.MOD_RESTORE -> Triple("Mod snapshot restoration", OperationArea.LOCAL, OperationDestination.MOD_BACKUPS)
                WorkspaceActivityKind.SYNC_PREVIEW -> Triple("Save sync preview", OperationArea.STEAM, OperationDestination.CLOUD)
                WorkspaceActivityKind.SYNC_TRANSFER -> Triple("Steam Cloud transfer", OperationArea.STEAM, OperationDestination.CLOUD)
                WorkspaceActivityKind.SAVE_BACKUP -> Triple("Save backup creation", OperationArea.STEAM, OperationDestination.SAVE_BACKUPS)
                WorkspaceActivityKind.SAVE_RESTORE -> Triple("Save backup restoration", OperationArea.STEAM, OperationDestination.SAVE_BACKUPS)
            }
            add("live_" + kind.name.lowercase(java.util.Locale.ROOT), title, CenterStatus.ACTIVE,
                "$count operation(s) currently running in this process.", area, destination, "Open workflow")
        }
        return result.sortedBy { when (it.card.status) {
            CenterStatus.ACTION_REQUIRED -> 0
            CenterStatus.ACTIVE -> 1
            CenterStatus.COMPLETED -> 2
            CenterStatus.IDLE -> 3
        } }
    }
}
