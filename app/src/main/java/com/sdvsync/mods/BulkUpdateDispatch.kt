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
    suspend fun enqueue(context: Context, store: AdvancedUpdateStore, fresh: List<InstalledMod>,
                        nexus: NexusModSource, downloads: ModDownloadManager): Int = withContext(Dispatchers.IO) {
        val active = store.active()
        val pinsNow = store.pins()
        val remaining = active.filterNot { AdvancedUpdatePolicy.completed(fresh, it) }
        val journal = com.sdvsync.mods.ModDownloadJournal(context)
        var count = 0
        for (file in remaining) {
            AdvancedUpdatePolicy.validateSource(fresh, file, pinsNow)
            check(AdvancedUpdatePolicy.assess(file.installedVersion, file.targetVersion) == UpdateAssessment.NEWER) {
                "Bulk download only supports upgrades; use the individual exact file for downgrades"
            }
            val records = journal.list()
            val previous = records.filter { it.source == "nexus" && it.modId == file.modId && it.fileId == file.fileId }
            if (previous.any { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "REVIEW_REQUIRED") }) continue
            check(previous.none { it.status in setOf("PAUSED", "VERIFY_REQUIRED", "BLOCKED", "INTERRUPTED", "INSTALLING") }) {
                "Resolve the existing download for ${file.uniqueId} first"
            }
            val reserved = com.sdvsync.mods.ModReviewQueue(context.filesDir).pendingCount() +
                records.count { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING") }
            if (reserved >= 24) break
            val url = try { nexus.getDownloadUrl(file.modId, file.fileId) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error("Direct link unavailable for ${file.uniqueId}; use the browser for free Nexus downloads") }
            check(store.active() == active && store.pins() == pinsNow) { "Update plan changed; reopen planner" }
            val admission = downloads.startDownload(url, file.name, file.modId, "nexus", file.fileId)
            check(admission.accepted) { admission.userMessage }
            count++
        }
        count
    }
}
