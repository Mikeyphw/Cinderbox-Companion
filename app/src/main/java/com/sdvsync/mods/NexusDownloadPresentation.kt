package com.sdvsync.mods

import com.sdvsync.mods.api.NexusIdJumpPolicy
import com.sdvsync.mods.models.ModDownloadProgress
import com.sdvsync.mods.models.ModDownloadState
import com.sdvsync.mods.models.RemoteModFile

/** Read-only identity and status projection. Never grants admission or changes the journal. */
object NexusDownloadPresentation {
    fun exactFile(modId: String, fileId: String, files: List<RemoteModFile>): RemoteModFile? =
        if (NexusIdJumpPolicy.parse(modId, fileId)?.fileId != fileId || fileId.isBlank()) null
        else files.singleOrNull { it.fileId == fileId }

    fun scopedRecords(source: String, modId: String, records: List<ModDownloadRecord>): List<ModDownloadRecord> =
        records.filter { it.source == source && it.modId == modId }

    fun latestForFile(fileId: String, records: List<ModDownloadRecord>): ModDownloadRecord? =
        records.filter { it.fileId == fileId }.maxWithOrNull(
            compareBy<ModDownloadRecord> { it.createdAt }.thenBy { it.updatedAt }.thenBy { it.id })

    fun progress(record: ModDownloadRecord?): ModDownloadProgress {
        if (record == null) return ModDownloadProgress()
        val status = when (record.status) {
            "DOWNLOADING" -> ModDownloadState.DOWNLOADING
            "VALIDATING" -> ModDownloadState.EXTRACTING
            "INSTALLING" -> ModDownloadState.INSTALLING
            "REVIEW_REQUIRED", "BLOCKED" -> ModDownloadState.REVIEW_REQUIRED
            "INSTALLED", "COMPLETED" -> ModDownloadState.COMPLETED
            "FAILED", "INTERRUPTED", "VERIFY_REQUIRED" -> ModDownloadState.ERROR
            else -> ModDownloadState.IDLE
        }
        return ModDownloadProgress(status, record.name, record.received, record.total,
            errorMessage = record.detail.takeIf { status == ModDownloadState.ERROR && it.isNotBlank() })
    }

    fun blocksNewAdmission(record: ModDownloadRecord?): Boolean = record?.status in setOf(
        "QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING", "PAUSED", "REVIEW_REQUIRED", "BLOCKED", "VERIFY_REQUIRED")
}
