package com.sdvsync.mods

import android.content.Context
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.installation.GameInstallationAdapter
import com.sdvsync.local.StoragePreflight
import com.sdvsync.mods.models.ModDownloadProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Admission is journal-atomic; @Synchronized on this manager is NOT the concurrency boundary. */
class ModDownloadManager(private val context: Context,
                         private val installation: GameInstallationAdapter = CinderboxInstallationAdapter) {
    companion object { internal val _progress = MutableStateFlow(ModDownloadProgress()) }
    val progress: StateFlow<ModDownloadProgress> = _progress.asStateFlow()

    fun startDownload(url: String, modName: String, modId: String, source: String,
                      fileId: String = "", requestedJobId: String? = null, forceReview: Boolean = false): ModDownloadAdmission {
        // Storage preflight precedes journal allocation. A failed preflight leaves no ghost QUEUED row.
        val storageReady = runCatching {
            StoragePreflight.requireWritable(context.cacheDir)
            ModFileManager(context, ModManifestParser(), installation).requireDownloadStorage()
        }.isSuccess
        if (!storageReady) return refused("STORAGE_UNAVAILABLE")
        if (source == "nexus" && !url.startsWith("https://", ignoreCase = true)) {
            return refused("INVALID_IDENTITY")
        }
        val journal = ModDownloadJournal(context)
        val admission = try { journal.admit(modName, source, modId, fileId, requestedJobId) }
                        catch (_: Exception) { ModDownloadAdmission(reason = "JOURNAL_UNAVAILABLE") }
        if (!admission.accepted) return refused(admission.reason)
        val id = admission.jobId ?: return refused("JOURNAL_UNAVAILABLE")
        return try {
            if (forceReview) ModDownloadService.start(context, url, modName, modId, source, fileId, id, forceReview = true)
            else ModDownloadService.start(context, url, modName, modId, source, fileId, id)
            admission
        } catch (_: Exception) {
            // Do not report success if Android refused to start; this failed attempt stays auditable.
            journal.update(id, "FAILED", detail = "Android could not start download service")
            refused("START_FAILED")
        }
    }

    private fun refused(reason: String): ModDownloadAdmission {
        val outcome = ModDownloadAdmission(reason = reason)
        // Never change the progress of an unrelated transfer merely because admission was refused.
        return outcome
    }

    fun recordsForMod(source: String, modId: String): List<ModDownloadRecord> =
        NexusDownloadPresentation.scopedRecords(source, modId, ModDownloadJournal(context).list())

    fun pause(id: String) { ModDownloadService.pause(context, id) }
    fun resume(id: String) { ModDownloadService.resume(context, id) }
    fun cancelOne(id: String) { ModDownloadService.cancelOne(context, id) }
    fun move(id: String, delta: Int) {
        require(delta == -1 || delta == 1)
        ModDownloadService.move(context, id, delta)
    }
    fun cancelDownload() { ModDownloadService.stop(context) }
    fun resetProgress() { _progress.value = ModDownloadProgress() }
}
