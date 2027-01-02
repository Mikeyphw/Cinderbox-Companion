package com.sdvsync.mods

import android.content.Context
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.models.InstalledMod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Explicit operator action; queue and archive review remain the only authorities.
 * URLs are acquired on demand and never stored in the update plan. */
internal object BulkUpdateDispatch {
    data class Result(val queued: Int, val existing: Int, val deferred: Int, val stopped: String?) {
        fun message(): String = buildString {
            append("$queued queued · $existing already active · $deferred remaining")
            stopped?.let { append(". ").append(it) }
        }
    }

    suspend fun enqueue(context: Context, store: AdvancedUpdateStore, fresh: List<InstalledMod>,
                        nexus: NexusModSource, downloads: ModDownloadManager, storageBinding: String): Result = withContext(Dispatchers.IO) {
        val active = store.active()
        val pinsNow = store.pins()
        val remaining = active.filterNot { store.completed(fresh, it, storageBinding) }
        val journal = com.sdvsync.mods.ModDownloadJournal(context)
        // Fail before any transfer if the queue is stale, contains downgrades,
        // or belongs to a different storage root.
        for (file in remaining) {
            store.validateDispatch(fresh, file, storageBinding)
            check(ModUpdatePolicy.assess(file.installedVersion, file.targetVersion) == UpdateAssessment.NEWER) {
                "Bulk download only supports upgrades; use the individual exact file for downgrades"
            }
        }
        var count = 0
        var existing = 0
        var stopped: String? = null
        for (file in remaining) {
            val records = journal.list()
            val previous = records.filter { it.source == "nexus" && it.modId == file.modId && it.fileId == file.fileId }
            if (previous.any { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "REVIEW_REQUIRED") }) {
                existing++; continue
            }
            if (previous.any { it.status in setOf("PAUSED", "VERIFY_REQUIRED", "BLOCKED", "INTERRUPTED", "INSTALLING") }) {
                stopped = "Resolve the existing download for ${file.uniqueId} first"; break
            }
            val reserved = com.sdvsync.mods.ModReviewQueue(context.filesDir).pendingCount() +
                records.count { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING") }
            if (reserved >= 24) { stopped = "Review capacity reached; resume after installing or discarding archives"; break }
            val url = try { nexus.getDownloadUrl(file.modId, file.fileId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { stopped = "Direct link unavailable for ${file.uniqueId}; use the browser"; break }
            if (store.active() != active || store.pins() != pinsNow) {
                stopped = "Update plan changed; reopen planner"; break
            }
            val admission = downloads.startDownload(url, file.name, file.modId, "nexus", file.fileId)
            if (!admission.accepted) { stopped = admission.userMessage; break }
            count++
        }
        Result(count, existing, remaining.size - count - existing, stopped)
    }
}
