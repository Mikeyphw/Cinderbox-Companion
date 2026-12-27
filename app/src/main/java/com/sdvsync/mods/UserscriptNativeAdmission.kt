package com.sdvsync.mods

import android.content.Context
import com.sdvsync.BuildConfig
import com.sdvsync.NxmAdmissionRuntime
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.api.NxmAdmissionQueue
import com.sdvsync.mods.api.NxmRecoveryPolicy
import com.sdvsync.mods.api.NxmUriPolicy
import com.sdvsync.mods.UserscriptDownloadCoordinator.Observation
import com.sdvsync.mods.UserscriptDownloadCoordinator.Reason

/** Adapter to the existing NXM policy, recovery ledger and native download manager. */
internal class UserscriptNativeAdmission(
    context: Context,
    private val nexusSource: NexusModSource,
    private val downloadManager: ModDownloadManager
) : UserscriptDownloadCoordinator.Admission {
    private val journal = ModDownloadJournal(context.applicationContext)
    private val outcomes = UserscriptOutcomeStore(context.applicationContext.filesDir)
    private val review = ModReviewQueue(context.applicationContext.filesDir)
    private val activeStatuses = setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING")
    private val duplicateStatuses = activeStatuses + setOf("PAUSED", "REVIEW_REQUIRED", "BLOCKED", "VERIFY_REQUIRED")
    override fun activeCount(): Int {
        check(!BuildConfig.CBNX_LAB)
        if (NxmAdmissionRuntime.providerCoolingDown()) return 4
        val native = journal.list().filter { it.status in activeStatuses }
        val nexus = native.filter { it.source == "nexus" }.map { it.modId to it.fileId }.toSet()
        val queue = NxmAdmissionRuntime.state.value
        val browser = (queue.waiting + listOfNotNull(queue.resolving)).map { it.modId to it.fileId }.toSet()
        val active = native.size + (browser - nexus).size
        // Reserve room for all active transfers in the existing bounded review backlog.
        return if (review.pendingCount() + active >= 24) 4 else active
    }

    override fun submit(jobId: String, modId: String, fileId: String, nxm: String): String {
        check(!BuildConfig.CBNX_LAB)
        val request = NxmUriPolicy.parse(nxm) ?: return "INVALID"
        if (request.modId != modId || request.fileId != fileId) return "INVALID"
        if (NxmAdmissionRuntime.providerCoolingDown()) return "BUSY"
        if (journal.list().any { it.source == "nexus" && it.modId == modId && it.fileId == fileId &&
                it.status in duplicateStatuses }) return "DUPLICATE"
        return when (NxmAdmissionRuntime.submit(request, nexusSource, downloadManager, jobId)) {
            NxmAdmissionQueue.Offer.START_WORKER, NxmAdmissionQueue.Offer.QUEUED -> "ACCEPTED"
            NxmAdmissionQueue.Offer.FULL -> "BUSY"
            NxmAdmissionQueue.Offer.DUPLICATE -> "DUPLICATE"
            NxmAdmissionQueue.Offer.TRACKING_REFUSED -> "BLOCKED"
        }
    }

    private fun exactRecord(jobId: String, modId: String, fileId: String): ModDownloadRecord? =
        journal.list().filter { it.id == jobId }.singleOrNull()?.takeIf {
            it.source == "nexus" && it.modId == modId && it.fileId == fileId
        }

    override fun progress(job: String, mod: String, file: String): LongArray {
        val record = exactRecord(job, mod, file) ?: return longArrayOf(0, 0)
        return longArrayOf(record.received, record.total)
    }

    override fun control(job: String, mod: String, file: String, action: String): Boolean {
        check(!BuildConfig.CBNX_LAB)
        val record = exactRecord(job, mod, file) ?: return false
        return runCatching {
            when {
                action == "PAUSE" && record.status in setOf("QUEUED", "DOWNLOADING") -> downloadManager.pause(job)
                action == "RESUME" && record.status == "PAUSED" -> downloadManager.resume(job)
                action == "CANCEL" && record.status in setOf("QUEUED", "DOWNLOADING", "PAUSED") -> downloadManager.cancelOne(job)
                else -> return false
            }
            true
        }.getOrDefault(false)
    }

    private fun observedStatus(status: String): Observation = when (status) {
        "QUEUED" -> Observation("ACTIVE", Reason.QUEUED)
        "DOWNLOADING" -> Observation("ACTIVE", Reason.TRANSFERRING)
        "VALIDATING" -> Observation("ACTIVE", Reason.VALIDATING)
        "INSTALLING" -> Observation("ACTIVE", Reason.INSTALLING)
        "REVIEW_REQUIRED" -> Observation("REVIEW", Reason.AWAITING_REVIEW)
        "INSTALLED" -> Observation("COMPLETE", Reason.INSTALL_CONFIRMED)
        "COMPLETED" -> Observation("COMPLETE", Reason.COMPLETION_UNVERIFIED)
        "PAUSED" -> Observation("PAUSED", Reason.PAUSED)
        "CANCELLED" -> Observation("CANCELLED", Reason.CANCELLED)
        "DISCARDED" -> Observation("CANCELLED", Reason.DISCARDED)
        "FAILED" -> Observation("FAILED", Reason.TRANSFER_FAILED)
        "INTERRUPTED" -> Observation("FAILED", Reason.INTERRUPTED)
        else -> Observation("BLOCKED", Reason.VERIFY_REQUIRED)
    }

    override fun inspect(jobId: String, modId: String, fileId: String): String =
        observation(null, -1, jobId, modId, fileId).status

    override fun observe(batch: String, index: Int, job: String, mod: String, file: String): Observation =
        observation(batch, index, job, mod, file)

    private fun observation(batch: String?, index: Int, jobId: String, modId: String, fileId: String): Observation {
        check(!BuildConfig.CBNX_LAB)
        val matches = journal.list().filter { it.id == jobId }
        if (matches.isNotEmpty()) {
            val record = matches.singleOrNull()?.takeIf {
                it.source == "nexus" && it.modId == modId && it.fileId == fileId
            } ?: return Observation("BLOCKED", Reason.IDENTITY_MISMATCH)
            return observedStatus(record.status)
        }
        if (batch != null) {
            val retained = runCatching { outcomes.lookup(batch, index, jobId, modId, fileId) }
            if (retained.isFailure) return Observation("BLOCKED", Reason.OUTCOME_UNAVAILABLE)
            retained.getOrNull()?.let { return observedStatus(it) }
        }
        val recovery = NxmAdmissionRuntime.recoveryState.value
        if (!recovery.available) return Observation("BLOCKED", Reason.TRACKING_UNAVAILABLE)
        val matchesRecovery = recovery.rows.filter { it.id == jobId }
        val row = matchesRecovery.singleOrNull { it.modId == modId && it.fileId == fileId }
            ?: return Observation("BLOCKED", if (matchesRecovery.isEmpty()) Reason.MISSING_RECEIPT else Reason.IDENTITY_MISMATCH)
        val failure = NxmAdmissionRuntime.batchFailure(jobId)
        return when (row.phase) {
            NxmRecoveryPolicy.Phase.WAITING, NxmRecoveryPolicy.Phase.DISPATCHING -> Observation("ACTIVE", Reason.RESOLVING)
            NxmRecoveryPolicy.Phase.REAUTH_REQUIRED -> when (failure) {
                "RATE_LIMITED" -> Observation("RATE_LIMITED", Reason.RATE_LIMITED)
                "AUTH_REQUIRED" -> Observation("REAUTH_REQUIRED", Reason.AUTH_REQUIRED)
                else -> Observation("RETRY", Reason.RETRY_DELAY)
            }
            NxmRecoveryPolicy.Phase.REFUSED -> if (failure == "RETRY") Observation("RETRY", Reason.RETRY_DELAY)
                else Observation("BLOCKED", Reason.ADMISSION_REFUSED)
            NxmRecoveryPolicy.Phase.VERIFY_REQUIRED -> Observation("BLOCKED", Reason.VERIFY_REQUIRED)
            NxmRecoveryPolicy.Phase.RECORDED -> Observation("BLOCKED", Reason.MISSING_RECEIPT)
        }
    }
}
