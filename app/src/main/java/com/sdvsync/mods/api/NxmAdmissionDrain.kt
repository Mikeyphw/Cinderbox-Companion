package com.sdvsync.mods.api

import com.sdvsync.mods.ModDownloadAdmission

/** Process-owned serial resolver. Dependencies permit deterministic offline lifecycle qualification. */
internal class NxmAdmissionDrain(
    private val queue: NxmAdmissionQueue,
    private val resolve: suspend (NxmUriPolicy.Request) -> Resolved,
    private val prepareDispatch: (NxmUriPolicy.Request) -> String?,
    private val dispatch: (NxmUriPolicy.Request, Resolved, String) -> ModDownloadAdmission,
    private val complete: (NxmUriPolicy.Request, ModDownloadAdmission?) -> Unit,
    private val event: (Event) -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() / 1000L }
) {
    // Deliberately not a data class: never print a resolved bearer URL.
    class Resolved(val url: String, val modName: String) {
        operator fun component1() = url
        operator fun component2() = modName
    }

    enum class Event {
        NXM_ADMISSION_EXPIRED, NXM_URL_RESOLUTION_STARTED, NXM_DOWNLOAD_MANAGER_REQUESTED,
        NXM_MANAGER_RETURNED_NOT_STAGED_PROOF, NXM_RESOLUTION_OR_DOWNLOAD_FAILURE,
        NXM_RECOVERY_COMPLETION_FAILED, NXM_INFLIGHT_RELEASED
    }

    private fun expired(parsed: NxmUriPolicy.Request) =
        parsed.expires.toLongOrNull()?.let { it <= now() } != false

    suspend fun drain() {
        while (true) {
            val parsed = queue.next() ?: return
            var message = "Resolution failed; request a fresh Nexus link."
            var receipt: ModDownloadAdmission? = null
            try {
                if (expired(parsed)) {
                    event(Event.NXM_ADMISSION_EXPIRED)
                    message = "Authorization expired while waiting; request a fresh Nexus link."
                    continue
                }
                event(Event.NXM_URL_RESOLUTION_STARTED)
                val resolved = resolve(parsed)
                // Resolution and metadata lookup can take long enough for consent to expire.
                if (expired(parsed)) {
                    event(Event.NXM_ADMISSION_EXPIRED)
                    message = "Authorization expired before dispatch; request a fresh Nexus link."
                    continue
                }
                val jobId = prepareDispatch(parsed)
                if (jobId == null) {
                    message = "Cannot persist request dispatch; native download was not started."
                    continue
                }
                // Persistence may also block. A known pre-allocation refusal is safe to retry.
                if (expired(parsed)) {
                    receipt = ModDownloadAdmission(reason = "AUTH_EXPIRED")
                    event(Event.NXM_ADMISSION_EXPIRED)
                    message = "Authorization expired before dispatch; request a fresh Nexus link."
                    continue
                }
                event(Event.NXM_DOWNLOAD_MANAGER_REQUESTED)
                val admission = dispatch(parsed, resolved, jobId)
                receipt = admission
                message = admission.userMessage
                event(Event.NXM_MANAGER_RETURNED_NOT_STAGED_PROOF)
            } catch (_: Exception) {
                // Report only fixed enums; provider exceptions can contain credentials.
                event(Event.NXM_RESOLUTION_OR_DOWNLOAD_FAILURE)
            } finally {
                try {
                    complete(parsed, receipt)
                } catch (_: Exception) {
                    message = "Request outcome requires verification; inspect Downloads."
                    event(Event.NXM_RECOVERY_COMPLETION_FAILED)
                } finally {
                    // Recovery write failures must not strand the FIFO or active identity.
                    queue.finish(parsed, message)
                    event(Event.NXM_INFLIGHT_RELEASED)
                }
            }
        }
    }
}
