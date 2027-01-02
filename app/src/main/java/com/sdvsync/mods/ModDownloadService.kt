package com.sdvsync.mods

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.sdvsync.MainActivity
import com.sdvsync.R
import com.sdvsync.logging.AppLogger
import com.sdvsync.local.StoragePreflight
import com.sdvsync.mods.models.ModDownloadProgress
import com.sdvsync.mods.models.ModDownloadState
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import com.sdvsync.notifications.OperationNotifications
import com.sdvsync.mods.TransferNotificationPolicy.Action
import com.sdvsync.mods.TransferNotificationPolicy.Phase
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.koin.android.ext.android.inject

/** Serial bounded transfer worker. Never persists temporary Nexus download URLs. */
class ModDownloadService : Service() {
    companion object {
        private const val TAG = "ModDownloadService"
        private const val CHANNEL = "mod_download"
        private const val RESULTS_CHANNEL = "mod_download_results"
        private const val FOREGROUND_ID = 3
        private const val MAX_ARCHIVE_BYTES = 1_073_741_824L
        // Each completion gets its own notification and independent job deep link.
        private fun resultIdFor(jobId: String) = 100 + ((jobId.hashCode() and Int.MAX_VALUE) % 1_000_000_000)
        private const val EXTRA_URL = "url"
        private const val EXTRA_MOD_NAME = "mod_name"
        private const val EXTRA_MOD_ID = "mod_id"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_FILE_ID = "file_id"
        private const val EXTRA_JOB_ID = "job_id"
        private const val EXTRA_CONTROL_TOKEN = "control_token"
        private const val EXTRA_FORCE_REVIEW = "force_review"
        private const val ACTION_PAUSE_JOB = "com.sdvsync.mods.PAUSE_JOB"
        private const val ACTION_RESUME_JOB = "com.sdvsync.mods.RESUME_JOB"
        private const val ACTION_CANCEL_JOB = "com.sdvsync.mods.CANCEL_JOB"
        private const val ACTION_CANCEL_ALL = "com.sdvsync.mods.CANCEL_ALL_TRANSFERS"
        private const val ACTION_MOVE_UP = "com.sdvsync.mods.MOVE_UP"
        private const val ACTION_MOVE_DOWN = "com.sdvsync.mods.MOVE_DOWN"

        private fun control(context: Context, actionId: String, jobId: String) {
            // Explicit in-app action. No bearer URLs or credentials in control intents.
            val intent = Intent(context, ModDownloadService::class.java).apply {
                action = actionId
                putExtra(EXTRA_JOB_ID, jobId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }
        fun pause(context: Context, id: String) = control(context, ACTION_PAUSE_JOB, id)
        fun resume(context: Context, id: String) = control(context, ACTION_RESUME_JOB, id)
        fun cancelOne(context: Context, id: String) = control(context, ACTION_CANCEL_JOB, id)
        fun move(context: Context, id: String, delta: Int) = control(context,
            if (delta == -1) ACTION_MOVE_UP else ACTION_MOVE_DOWN, id)

        fun start(context: Context, url: String, modName: String, modId: String,
                  source: String, fileId: String, jobId: String, forceReview: Boolean = false) {
            val intent = Intent(context, ModDownloadService::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_MOD_NAME, modName)
                putExtra(EXTRA_MOD_ID, modId)
                putExtra(EXTRA_SOURCE, source)
                putExtra(EXTRA_FILE_ID, fileId)
                putExtra(EXTRA_JOB_ID, jobId)
                putExtra(EXTRA_FORCE_REVIEW, forceReview)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context) = control(context, ACTION_CANCEL_ALL, "")
    }

    private data class Work(val id: String, val url: String, val name: String,
        val modId: String, val source: String, val fileId: String, val forceReview: Boolean = false,
        val controlToken: String = java.util.UUID.randomUUID().toString())
    private val httpClient: OkHttpClient by inject()
    private val fileManager: ModFileManager by inject()
    private val dataStore: ModDataStore by inject()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val workLock = Any()
    private val queue = ArrayDeque<Work>()
    // These authorizations are process-local only; restart requires exact-file re-authorization.
    private val paused = mutableMapOf<String, Work>()
    private var activeCall: Call? = null
    private var activePhase = "IDLE"
    private var pauseRequested: String? = null
    private var cancelRequested: String? = null
    private var worker: Job? = null
    private var lastStartId = 0
    private var activeId: String? = null
    private var activeWork: Work? = null
    private var terminating = false
    private var progressText = "Preparing mod downloads"
    private var progressPercent: Int? = null
    private val journal by lazy { ModDownloadJournal(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        startForeground(FOREGROUND_ID, progressNotification(progressText, null))
        scope.launch {
            OperationNotifications.presentationChanges.collect {
                synchronized(workLock) { if (!terminating) publishProgressLocked() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(workLock) {
            if (terminating) { stopSelfResult(startId); return START_NOT_STICKY }
            lastStartId = startId
        }
        if (intent?.action == ACTION_CANCEL_ALL) {
            cancelAllTransfers()
            synchronized(workLock) {
                if (queue.isEmpty() && activeId == null && paused.isEmpty()) stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        if (intent?.action in setOf(ACTION_PAUSE_JOB, ACTION_RESUME_JOB,
                ACTION_CANCEL_JOB, ACTION_MOVE_UP, ACTION_MOVE_DOWN)) {
            val id = intent?.getStringExtra(EXTRA_JOB_ID).orEmpty()
            if (id.isNotBlank()) handleControl(intent?.action.orEmpty(), id, intent?.getStringExtra(EXTRA_CONTROL_TOKEN))
            synchronized(workLock) {
                if (queue.isEmpty() && activeId == null && paused.isEmpty()) stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        val url = intent?.getStringExtra(EXTRA_URL)
        val id = intent?.getStringExtra(EXTRA_JOB_ID)
        if (url.isNullOrBlank() || id.isNullOrBlank()) {
            synchronized(workLock) {
                if (queue.isEmpty() && activeId == null && paused.isEmpty()) stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        val next = Work(id, url, intent.getStringExtra(EXTRA_MOD_NAME) ?: "Unknown mod",
            intent.getStringExtra(EXTRA_MOD_ID) ?: "", intent.getStringExtra(EXTRA_SOURCE) ?: "",
            intent.getStringExtra(EXTRA_FILE_ID) ?: "", intent.getBooleanExtra(EXTRA_FORCE_REVIEW, false))
        synchronized(workLock) {
            lastStartId = startId
            // Replayed intents and mismatched work payloads cannot create a second transfer.
            if (!journal.isQueuedIdentity(next.id, next.source, next.modId, next.fileId) ||
                activeId == next.id || queue.any { it.id == next.id } || paused.containsKey(next.id)) {
                if (queue.isEmpty() && activeId == null && paused.isEmpty()) stopSelfResult(startId)
                return START_NOT_STICKY
            }
            if (queue.size + paused.size + (if (activeId != null) 1 else 0) >= 24) {
                journal.update(id, "FAILED", detail = "Queue is full; try again later")
                postResultNotification(id, "Download queue full", "Try again later")
                return START_NOT_STICKY
            }
            queue.addLast(next)
            if (worker?.isActive != true) worker = scope.launch { drain() }
        }
        return START_NOT_STICKY
    }

    private suspend fun drain() {
        while (true) {
            val next = synchronized(workLock) {
                if (terminating || queue.isEmpty()) { worker = null; null }
                else queue.removeFirst().also {
                    activeId = it.id
                    activeWork = it
                    activePhase = "DOWNLOADING"
                    progressText = "Downloading ${it.name.take(60)}"
                    progressPercent = null
                    publishProgressLocked()
                }
            } ?: break
            runTransfer(next)
            synchronized(workLock) {
                activeCall = null
                activeId = null
                activeWork = null
                activePhase = "IDLE"
                pauseRequested = null
                cancelRequested = null
            }
        }
        // A new start command can create a new worker before this point.
        synchronized(workLock) {
            if (worker == null && queue.isEmpty() && paused.isEmpty()) stopSelfResult(lastStartId)
            else if (worker == null && !terminating) publishProgressLocked()
        }
    }

    /** Explicit user cancellation is different from Android destroying the service. */
    private fun cancelAllTransfers() {
        synchronized(workLock) {
            for (job in queue) journal.cancelIfActive(job.id, "Cancelled all transfers")
            queue.clear()
            for ((id, _) in paused) journal.update(id, "CANCELLED",
                detail = "Paused transfer cancelled by user")
            paused.clear()
            if (activeId != null && activePhase == "DOWNLOADING") {
                cancelRequested = activeId
                pauseRequested = null
                activeCall?.cancel()
            }
            publishProgressLocked()
        }
    }

    private fun handleControl(action: String, id: String, token: String? = null) {
        synchronized(workLock) {
            if (terminating) return
            if (token != null) {
                val requested = when (action) {
                    ACTION_PAUSE_JOB -> Action.PAUSE
                    ACTION_RESUME_JOB -> Action.RESUME
                    ACTION_CANCEL_JOB -> Action.CANCEL
                    else -> return
                }
                if (!TransferNotificationPolicy.permits(notificationTargetLocked(), id, token, requested)) return
            }
            val waiting = queue.toMutableList()
            val index = waiting.indexOfFirst { it.id == id }
            val activeTransfer = activeId == id && activePhase == "DOWNLOADING"
            when (action) {
                ACTION_PAUSE_JOB -> when {
                    index >= 0 -> {
                        val work = waiting.removeAt(index)
                        queue.clear(); waiting.forEach(queue::addLast)
                        paused[id] = work.copy(controlToken = java.util.UUID.randomUUID().toString())
                        journal.update(id, "PAUSED", received = 0L, total = 0L,
                            detail = "Paused. Resume restarts from byte zero")
                    }
                    activeTransfer -> {
                        if (cancelRequested != id) pauseRequested = id
                        activeCall?.cancel()
                    }
                }
                ACTION_CANCEL_JOB -> when {
                    index >= 0 -> {
                        waiting.removeAt(index)
                        queue.clear(); waiting.forEach(queue::addLast)
                        journal.cancelIfActive(id, "Cancelled individually")
                    }
                    paused.remove(id) != null -> journal.update(id, "CANCELLED",
                        detail = "Paused transfer cancelled")
                    activeTransfer -> {
                        cancelRequested = id
                        pauseRequested = null // Explicit cancel takes precedence over an earlier pause.
                        activeCall?.cancel()
                    }
                }
                ACTION_RESUME_JOB -> {
                    val work = paused[id]
                    if (work != null && journal.resumePaused(id)) {
                        paused.remove(id)
                        queue.addLast(work.copy(controlToken = java.util.UUID.randomUUID().toString()))
                        if (worker?.isActive != true) worker = scope.launch { drain() }
                    } else if (work == null && journal.list().any {
                        it.id == id && it.status == "PAUSED"
                    }) {
                        journal.update(id, "INTERRUPTED", received = 0L, total = 0L,
                            detail = "Session expired. Reopen the exact Nexus file to retry")
                    }
                }
                ACTION_MOVE_UP, ACTION_MOVE_DOWN -> {
                    val delta = if (action == ACTION_MOVE_UP) -1 else 1
                    val target = index + delta
                    if (index >= 0 && target in waiting.indices && journal.moveQueued(id, delta)) {
                        val moved = waiting.removeAt(index)
                        waiting.add(target, moved)
                        queue.clear(); waiting.forEach(queue::addLast)
                    }
                }
            }
            publishProgressLocked()
        }
    }

    /** On Android 15+ a dataSync foreground service has a system time budget.
     * Mark recovery state before cancelling I/O; never treat timeout as user cancel. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        try { interruptService() } finally {
            try { stopForeground(STOP_FOREGROUND_REMOVE) } finally { stopSelf() }
        }
    }

    private fun interruptService() {
        synchronized(workLock) {
            if (terminating) return
            terminating = true
            // One journal write, scoped to this service's admitted jobs.
            runCatching {
                journal.markJobsInterrupted((queue.map { it.id } + paused.keys + listOfNotNull(activeId)).toSet())
            }.onFailure { AppLogger.e(TAG, "Transfer interruption journal unavailable; startup recovery required") }
            queue.clear()
            paused.clear()
            activeCall?.cancel()
        }
        worker?.cancel()
        scope.cancel()
        ModDownloadManager._progress.value = ModDownloadProgress()
    }

    override fun onDestroy() {
        interruptService()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private var reportedProgress: ModDownloadProgress
        get() = ModDownloadManager._progress.value
        set(value) {
            synchronized(workLock) {
                if (!terminating) ModDownloadManager._progress.value = value
            }
        }

    private suspend fun runTransfer(item: Work) {
        val tmp = File(cacheDir, "mod_download_${item.id}.zip")
        var downloaded = false
        var retainedForReview = false
        var phase = "storage"
        try {
            // An old/replayed service message cannot revive a cancelled or uncertain job.
            if (!journal.isQueuedIdentity(item.id, item.source, item.modId, item.fileId)) return
            StoragePreflight.requireWritable(cacheDir)
            fileManager.requireDownloadStorage()
            val authorizedScope = fileManager.workspaceDeploymentScope()
            phase = "transfer"
            synchronized(workLock) {
                if (terminating || !journal.update(item.id, "DOWNLOADING", detail = "Downloading archive")) return
            }
            reportedProgress = ModDownloadProgress(
                state = ModDownloadState.DOWNLOADING, modName = item.name)
            updateProgressNotification("Downloading ${item.name.take(60)}")
            fetch(item, tmp)
            // The control and phase transition share a lock: no pause/cancel may
            // be accepted once validation or installation has begun.
            synchronized(workLock) {
                if (terminating || pauseRequested == item.id || cancelRequested == item.id) {
                    throw IOException("User stopped transfer")
                }
                // Phase and journal transition are locked together: a stale worker cannot
                // enter validation if onDestroy or another control finalized the record.
                if (!journal.update(item.id, "VALIDATING",
                        detail = "Checking archive and target folders")) {
                    throw IOException("Download no longer admitted")
                }
                activePhase = "VALIDATING"
            }
            downloaded = true
            phase = "validation"
            updateProgressNotification("Validating mod archive")
            val requireApproval = item.forceReview || ModDownloadPreferences.requiresApproval(this) ||
                AdvancedUpdateStore(this).requiresReview(item.source, item.modId, item.fileId)
            val outcome = if (requireApproval || authorizedScope == null) {
                RequestedArchiveOutcome.Deferred(if (requireApproval) "Download ready; install when requested"
                    else "Original Mods storage could not be bound")
            } else {
                val gameBlocks = try {
                    fileManager.requireDirectMutationAllowed()
                    false
                } catch (_: IllegalStateException) { true }
                val profile = dataStore.profileSelection.first()
                if (gameBlocks) RequestedArchiveOutcome.Deferred("Game running; installation will resume when closed", true)
                else if (profile.pending || profile.deployment != null)
                    RequestedArchiveOutcome.Deferred("Waiting for pending profile deployment.", true)
                else fileManager.installRequestedArchive(tmp, item.source, item.modId, item.fileId, authorizedScope,
                    mode = ModReplacementChoices.mode(item.id) ?: ModReplacementMode.CLEAN_REPLACE) {
                    // Preference and process guard are checked against the exact fresh plan.
                    check(!ModDownloadPreferences.requiresApproval(this)) { "Download-only preference enabled" }
                    try { runBlocking { fileManager.requireDirectMutationAllowed() } }
                    catch (_: IllegalStateException) { throw ArchiveGameDeferred() }
                    val currentProfile = runBlocking { dataStore.profileSelection.first() }
                    if (currentProfile.pending || currentProfile.deployment != null) throw ArchiveProfileDeferred()
                    synchronized(workLock) {
                        check(!terminating) { "Transfer service interrupted" }
                        check(journal.update(item.id, "INSTALLING",
                            detail = "Validated; installing with rollback protection")) {
                            "Installation state changed; manual verification required"
                        }
                        activePhase = "INSTALLING"
                        phase = "installation"
                    }
                    reportedProgress = ModDownloadProgress(
                        state = ModDownloadState.INSTALLING, modName = item.name)
                    runCatching { updateProgressNotification("Installing ${item.name.take(60)}") }
                }
            }
            when (outcome) {
                is RequestedArchiveOutcome.Deferred -> {
                    ModReviewQueue(filesDir).enqueue(tmp, item.name, item.source, item.modId,
                        item.fileId, item.id, batchManaged = item.forceReview,
                        autoScope = authorizedScope.takeIf { !requireApproval && outcome.retryable })
                    retainedForReview = true
                    check(journal.update(item.id, "REVIEW_REQUIRED", detail = outcome.message)) { "Review state changed" }
                    if (authorizedScope != null && outcome.enablePrerequisites.isNotEmpty()) try {
                        dataStore.stageDeployment(authorizedScope, requests = outcome.enablePrerequisites.associateWith { true },
                            mods = outcome.inventory, archivePrerequisites = true)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) { AppLogger.e(TAG, "Prerequisite deployment deferred", e) }
                    reportedProgress = ModDownloadProgress(
                        state = ModDownloadState.REVIEW_REQUIRED, modName = item.name)
                    postResultNotification(item.id, "Mod archive ready", outcome.message)
                }
                is RequestedArchiveOutcome.Installed -> {
                    check(journal.update(item.id, "INSTALLED",
                        detail = "Installed successfully; snapshots retained")) {
                        "Install result requires manual reconciliation"
                    }
                    try {
                        dataStore.recordInstalledProfileMods(outcome.mods)
                        if (item.source != "local") for (mod in outcome.mods) {
                            dataStore.setModMetadata(mod.manifest.uniqueID,
                                ModMetadata(installedFrom = "${item.source}:${item.modId}", installedAt = System.currentTimeMillis()))
                        }
                    } catch (metadataError: Exception) {
                        AppLogger.e(TAG, "Install succeeded, metadata update failed", metadataError)
                    }
                    ModReplacementChoices.forget(item.id)
                    reportedProgress = ModDownloadProgress(
                        state = ModDownloadState.COMPLETED, modName = item.name)
                    postResultNotification(item.id, "Mod installed", "Open Downloads for details")
                }
                is RequestedArchiveOutcome.Uncertain -> error(outcome.message)
            }
        } catch (cancelled: CancellationException) {
            val advancedPhase = synchronized(workLock) {
                activePhase == "VALIDATING" || activePhase == "INSTALLING"
            }
            journal.update(item.id, if (advancedPhase) "VERIFY_REQUIRED" else "INTERRUPTED",
                detail = if (advancedPhase) "Installation interrupted; verify Mods before retry"
                else "Transfer interrupted; reopen the exact Nexus file")
            synchronized(workLock) {
                if (!terminating) reportedProgress = ModDownloadProgress(state = ModDownloadState.ERROR,
                    modName = item.name, errorMessage = "Download interrupted")
            }
            throw cancelled
        } catch (e: Exception) {
            val controlled = synchronized(workLock) {
                if (terminating) return
                val outcome = when {
                    cancelRequested == item.id -> "CANCELLED"
                    pauseRequested == item.id -> "PAUSED"
                    else -> null
                }
                if (outcome != null && !downloaded) {
                    if (outcome == "PAUSED") {
                        if (journal.update(item.id, "PAUSED", received = 0L, total = 0L,
                                detail = "Paused. Resume restarts from byte zero")) {
                            paused[item.id] = item.copy(controlToken = java.util.UUID.randomUUID().toString())
                        }
                    } else journal.update(item.id, "CANCELLED", received = 0L, total = 0L,
                        detail = "Transfer cancelled individually")
                    activePhase = "STOPPING"
                }
                outcome
            }
            if (controlled != null && !downloaded) {
                reportedProgress = ModDownloadProgress()
                return
            }
            // A fully downloaded but unsafe/rejected archive remains private for explicit
            // inspection. Incomplete network downloads are discarded, never staged.
            if (downloaded && !retainedForReview) {
                retainedForReview = runCatching {
                    ModReviewQueue(filesDir).enqueue(tmp, item.name, item.source, item.modId,
                        item.fileId, item.id, batchManaged = item.forceReview)
                    true
                }.getOrDefault(false)
            }
            AppLogger.e(TAG, "Mod download or installation failed (${e.javaClass.simpleName})")
            val safeFailure = when (phase) {
                "storage" -> "Storage unavailable; check game folder permissions and free space"
                "transfer" -> "Network transfer failed; reopen the Nexus file to retry"
                "validation" -> "Archive could not be validated or staged; inspect before installation"
                "installation" -> "Installation blocked by safety checks; inspect the archive"
                else -> "Download failed; reopen the Nexus file to retry"
            }
            // Once validation/installation starts, any abnormal exit can leave an
            // uncertain outcome. Approval OFF does not override this hard gate.
            val uncertain = synchronized(workLock) {
                activePhase == "VALIDATING" || activePhase == "INSTALLING"
            }
            journal.update(item.id, if (uncertain) "VERIFY_REQUIRED"
                else if (retainedForReview) "BLOCKED" else "FAILED",
                detail = if (uncertain) "Outcome uncertain; inspect Mods and operations before retry" else safeFailure)
            reportedProgress = ModDownloadProgress(state = ModDownloadState.ERROR,
                modName = item.name,
                errorMessage = if (retainedForReview) "Review downloaded archive" else "Download failed")
            postResultNotification(item.id, "Mod needs attention", "Open Downloads for details")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private suspend fun fetch(item: Work, dest: File) = withContext(Dispatchers.IO) {
        // Do not log or persist item.url: it can contain time-limited Nexus credentials.
        val request = Request.Builder().url(item.url).get().build()
        val call = httpClient.newCall(request)
        synchronized(workLock) {
            activeCall = call
            if (terminating || pauseRequested == item.id || cancelRequested == item.id) call.cancel()
        }
        try { call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("Provider HTTP error")
            val body = response.body ?: throw IOException("Empty response")
            val total = body.contentLength()
            if (total > MAX_ARCHIVE_BYTES) throw IOException("Archive exceeds download budget")
            var received = 0L
            var lastReported = 0L
            var lastReportedAt = 0L
            val buffer = ByteArray(64 * 1024)
            dest.outputStream().buffered().use { output ->
                body.byteStream().use { input ->
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        received += count
                        if (received > MAX_ARCHIVE_BYTES) throw IOException("Archive exceeds download budget")
                        synchronized(workLock) {
                            if (terminating) throw IOException("Transfer service interrupted")
                            ModDownloadManager._progress.update {
                                it.copy(downloadedBytes = received, totalBytes = total)
                            }
                        }
                        val now = android.os.SystemClock.elapsedRealtime()
                        if ((received - lastReported >= 262144 && now - lastReportedAt >= 400) ||
                            (total > 0 && received == total)) {
                            journal.update(item.id, "DOWNLOADING", received, total.coerceAtLeast(0L),
                                "Downloading archive")
                            updateProgressNotification("Downloading ${item.name.take(60)}",
                                if (total > 0) ((received * 100L) / total).toInt().coerceIn(0, 100)
                                else null)
                            lastReported = received
                            lastReportedAt = now
                        }
                    }
                }
            }
            if (received <= 0L || (total > 0 && received != total)) throw IOException("Incomplete archive")
            journal.update(item.id, "DOWNLOADING", received, total.coerceAtLeast(0L),
                "Download transferred; checking archive")
        } } finally {
            synchronized(workLock) { if (activeCall === call) activeCall = null }
        }
    }

    private fun contentIntent(jobId: String? = null): PendingIntent {
        val destination = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("cinderbox_open_downloads", true)
            // Never attach the provider URL or an auth token to a notification intent.
            if (jobId != null) putExtra("cinderbox_download_job_id", jobId)
        }
        return PendingIntent.getActivity(this, jobId?.let(::resultIdFor) ?: 3, destination,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,
            getString(R.string.mods_download_notification_channel), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(RESULTS_CHANNEL,
            "Mod download results", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun notificationTargetLocked(): TransferNotificationPolicy.Target? {
        val active = activeWork
        if (active != null) {
            val phase = when {
                activePhase == "DOWNLOADING" && pauseRequested == null && cancelRequested == null -> Phase.TRANSFER
                activePhase == "VALIDATING" || activePhase == "INSTALLING" -> Phase.PROTECTED
                else -> Phase.STOPPING
            }
            return TransferNotificationPolicy.Target(active.id, active.controlToken, phase)
        }
        // When the queue is idle expose only the exact paused transfer; never
        // show a promoted progress chip for a transfer that is not running.
        if (queue.isEmpty()) paused.values.firstOrNull()?.let {
            return TransferNotificationPolicy.Target(it.id, it.controlToken, Phase.PAUSED)
        }
        return null
    }

    private fun progressNotification(text: String, percent: Int?): Notification = synchronized(workLock) {
        val target = notificationTargetLocked()
        val phase = target?.phase ?: Phase.IDLE
        val controls = target?.let { selected ->
            TransferNotificationPolicy.actions(selected.phase).map { control ->
                val (actionId, label) = when (control) {
                    Action.PAUSE -> ACTION_PAUSE_JOB to "Pause"
                    Action.RESUME -> ACTION_RESUME_JOB to "Resume"
                    Action.CANCEL -> ACTION_CANCEL_JOB to "Cancel"
                }
                val intent = Intent(this, ModDownloadService::class.java).apply {
                    action = actionId
                    data = android.net.Uri.parse("cinderbox-transfer://control/${selected.jobId}/${selected.token}/$actionId")
                    putExtra(EXTRA_JOB_ID, selected.jobId)
                    putExtra(EXTRA_CONTROL_TOKEN, selected.token)
                }
                val pi = PendingIntent.getForegroundService(this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                OperationNotifications.Control(label, pi)
            }
        }.orEmpty()
        val detail = when (phase) {
            Phase.PAUSED -> "Paused ${paused[target?.jobId]?.name?.take(50).orEmpty()} · ${paused.size} paused"
            Phase.STOPPING -> "Stopping transfer"
            Phase.IDLE -> "Preparing mod downloads"
            else -> text
        }
        OperationNotifications.build(this, CHANNEL, "Cinderbox downloads", detail,
            contentIntent(target?.jobId), percent, controls = controls,
            promote = TransferNotificationPolicy.promoted(phase),
            showProgress = TransferNotificationPolicy.promoted(phase))
    }

    // The same lock serializes actions, phase transitions and notification
    // publication, so an older progress tick cannot resurrect transfer controls.
    private fun publishProgressLocked() {
        if (terminating || lastStartId != 0 && activeId == null && queue.isEmpty() && paused.isEmpty()) return
        runCatching { getSystemService(NotificationManager::class.java)
            .notify(FOREGROUND_ID, progressNotification(progressText, progressPercent)) }
    }

    private fun updateProgressNotification(text: String, percent: Int? = null) {
        synchronized(workLock) {
            if (terminating) return
            progressText = text
            progressPercent = percent
            publishProgressLocked()
        }
    }

    private fun postResultNotification(jobId: String, title: String, description: String): Unit = synchronized(workLock) {
        if (terminating) return@synchronized
        runCatching {
            getSystemService(NotificationManager::class.java).notify(resultIdFor(jobId),
                NotificationCompat.Builder(this, RESULTS_CHANNEL)
                    .setContentTitle(title).setContentText(description)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentIntent(contentIntent(jobId)).setAutoCancel(true)
                    .setOngoing(false).build())
        }
        Unit
    }
}
