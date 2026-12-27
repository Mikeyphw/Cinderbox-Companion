package com.sdvsync.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sdvsync.NxmAdmissionRuntime
import com.sdvsync.BuildConfig
import com.sdvsync.mods.ModDownloadJournal
import com.sdvsync.mods.UserscriptNativeAdmission
import com.sdvsync.mods.UserscriptProbe
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.ModDownloadManager
import com.sdvsync.mods.ModDownloadPreferences
import com.sdvsync.mods.ModDownloadRecord
import com.sdvsync.mods.ModDownloadEvidencePolicy
import com.sdvsync.mods.NexusPairingAuthority
import com.sdvsync.mods.NexusPairingBridge
import com.sdvsync.mods.NexusArchiveProvenance
import com.sdvsync.cinderbox.CinderboxPaths
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sdvsync.mods.ModQueueControlPolicy
import com.sdvsync.mods.ModReviewQueue
import com.sdvsync.mods.api.NxmRecoveryPolicy
import com.sdvsync.mods.api.NexusBrowserHandoff
import com.sdvsync.mods.api.NexusBrowserLauncher
import com.sdvsync.mods.models.ModDownloadState
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import org.koin.compose.koinInject
import org.koin.androidx.compose.koinViewModel
import com.sdvsync.ui.viewmodels.ModManagerViewModel

/** Native, actionable and restart-aware mod downloads. No guessed remote completion. */
@Composable
fun ModDownloadsScreen(
    onBack: () -> Unit,
    onReview: () -> Unit,
    onOpenMod: (String) -> Unit,
    onOpenOperations: () -> Unit,
    selectedJobId: String? = null
) {
    val context = LocalContext.current
    val legacyEnabled by NexusPairingBridge.legacyEnabled.collectAsState()
    val showLegacy = BuildConfig.CBNX_LAB || legacyEnabled
    var companionState by remember { mutableStateOf(NexusPairingBridge.snapshot()) }
    LaunchedEffect(showLegacy) {
        while (showLegacy) {
            companionState = NexusPairingBridge.snapshot()
            delay(2000L)
        }
    }
    val journal = remember(context) { ModDownloadJournal(context) }
    val manager: ModDownloadManager = koinInject()
    val reviewModel: ModManagerViewModel = koinViewModel()
    val reviewState by reviewModel.state.collectAsState()
    val progress by manager.progress.collectAsState()
    val revision by ModDownloadJournal.revision.collectAsState()
    val records = remember(revision) { journal.list() }
    val reviewQueue = remember(context) { ModReviewQueue(context.filesDir) }
    val reviewCount = remember(revision) { reviewQueue.pendingCount() }
    val reviewHead = remember(revision) { reviewQueue.receipt() }
    val previewMatchesCurrentArchive = reviewState.pendingJobId == reviewHead.jobId &&
        reviewState.pendingDigest == reviewHead.sha256 &&
        reviewState.pendingModId == reviewHead.modId &&
        reviewState.pendingFileId == reviewHead.fileId &&
        reviewState.pendingLabel == reviewHead.name
    var reviewOpen by remember { mutableStateOf(false) }
    var inspectingEvidenceJob by remember { mutableStateOf<String?>(null) }
    var evidenceBusy by remember { mutableStateOf(false) }
    var evidenceDetails by remember { mutableStateOf<ModDownloadEvidencePolicy.Details?>(null) }
    val evidenceScope = rememberCoroutineScope()
    val inspectEvidence: (ModDownloadRecord) -> Unit = { record ->
        if (!evidenceBusy) {
            inspectingEvidenceJob = record.id
            evidenceBusy = true
            evidenceDetails = null
            evidenceScope.launch {
                // Hashing a retained ZIP can be expensive; never run on Compose's UI thread.
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val recordsAtScan = journal.list()
                        val archive = NexusArchiveProvenance.inspect(recordsAtScan, context.filesDir)
                        val report = NexusPairingAuthority.snapshot(recordsAtScan,
                            File(CinderboxPaths.MODS_DIR), System.currentTimeMillis())
                        val rows = report.optJSONArray("items")
                        val matches = (0 until (rows?.length() ?: 0)).mapNotNull { index ->
                            rows?.optJSONObject(index)
                        }.filter { row ->
                            row.optString("mod_id") == record.modId &&
                                row.optString("file_id") == record.fileId
                        }
                        val row = matches.singleOrNull()
                        val exactArchiveVerified = archive.available &&
                            archive.confirmedJobIds.contains(record.id)
                        ModDownloadEvidencePolicy.evaluate(record.id, record.source,
                            record.modId, record.fileId, record.status, row?.let {
                                ModDownloadEvidencePolicy.Observation(
                                    jobId = record.id,
                                    modId = it.optString("mod_id"),
                                    fileId = it.optString("file_id"),
                                    archiveState = if (!archive.available) "UNAVAILABLE"
                                        else if (exactArchiveVerified) "VERIFIED_AT_SCAN"
                                        else "NO_RETAINED_ARCHIVE",
                                    archiveQualified = exactArchiveVerified,
                                    archiveScope = "LOCAL_ZIP_VS_APP_RECEIPT",
                                    inventoryState = report.optString("inventory_state"),
                                    modState = it.optString("installed_mod_state"),
                                    exactFileInstalled = it.optString("exact_file_installed")
                                )
                            })
                    }.getOrElse {
                        ModDownloadEvidencePolicy.evaluate(record.id, record.source,
                            record.modId, record.fileId, record.status, null)
                    }
                }
                if (inspectingEvidenceJob == record.id) evidenceDetails = result
                evidenceBusy = false
            }
        }
    }
    // ZIP previews can be expensive. Do not re-preview on each persisted byte update.
    LaunchedEffect(reviewHead.jobId, reviewHead.sha256, reviewCount) {
        if (reviewCount > 0) reviewModel.refreshSafetyState()
    }
    val showReview = {
        reviewModel.refreshSafetyState()
        reviewOpen = true
    }
    var approvalRequired by remember(context) { mutableStateOf(ModDownloadPreferences.requiresApproval(context)) }
    val approvalRevision by ModDownloadPreferences.revision.collectAsState()
    LaunchedEffect(approvalRevision) {
        approvalRequired = ModDownloadPreferences.requiresApproval(context)
    }
    var filter by remember { mutableStateOf("All") }
    var showUpdates by remember { mutableStateOf(false) }
    var preferenceError by remember { mutableStateOf(false) }
    var historyError by remember { mutableStateOf(false) }

    val attention = records.count { it.status in setOf("REVIEW_REQUIRED", "BLOCKED", "FAILED", "INTERRUPTED", "VERIFY_REQUIRED") }
    val pausedCount = records.count { it.status == "PAUSED" }
    val current = records.count { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING") }
    val visible = records.filter { record -> when (filter) {
        "Active" -> record.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING", "PAUSED")
        "Attention" -> record.status in setOf("REVIEW_REQUIRED", "BLOCKED", "FAILED", "INTERRUPTED", "VERIFY_REQUIRED")
        "Finished" -> record.status in setOf("INSTALLED", "COMPLETED", "CANCELLED", "DISCARDED")
        else -> true
    } }

    if (inspectingEvidenceJob != null) {
        AlertDialog(
            onDismissRequest = { inspectingEvidenceJob = null },
            title = { Text("Exact-file evidence") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (evidenceBusy || evidenceDetails == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Checking app-private receipts and SMAPI manifests…")
                    } else {
                        Text(evidenceDetails!!.journal)
                        Text(evidenceDetails!!.archive, modifier = Modifier.testTag("cbnx05.evidence.archive"))
                        Text(evidenceDetails!!.mod, modifier = Modifier.testTag("cbnx05.evidence.mod"))
                        Text(evidenceDetails!!.exactFile,
                            modifier = Modifier.testTag("cbnx05.evidence.exact-file"))
                    }
                    Text("Archive proof is app-local, not a Nexus checksum. " +
                        "Exact Nexus file installation not verified. " +
                        "Reading evidence does not download or install mods.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { inspectingEvidenceJob = null }) { Text("Close") } }
        )
    }

    if (reviewOpen) {
        AlertDialog(
            onDismissRequest = { if (!reviewState.isApplyingReview) reviewOpen = false },
            title = { Text("Review downloaded archive") },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(reviewState.pendingLabel.ifBlank { reviewHead.name })
                    if (reviewHead.modId.isNotBlank()) Text("Nexus mod: ${reviewHead.modId}")
                    if (reviewHead.fileId.isNotBlank()) Text("Exact file: ${reviewHead.fileId}")
                    if (reviewHead.sha256.isNotBlank()) Text("SHA-256: ${reviewHead.sha256}",
                        style = MaterialTheme.typography.bodySmall)
                    val preview = reviewState.pendingPreview.takeIf {
                        previewMatchesCurrentArchive && reviewCount > 0
                    }
                    if (preview == null) {
                        Text("This archive has no valid install preview. Installation is disabled; you may discard it.",
                            color = MaterialTheme.colorScheme.error)
                    } else {
                        ModInstallReviewOptions(reviewState, reviewModel::chooseReplacementMode, reviewModel::chooseInstallCategory, reviewModel::chooseBatchPolicy)
                        Text("Changes to review before installation:")
                        preview.changes.take(15).forEach { c ->
                            Text("${c.action}: ${c.modName} → ${c.folder}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    reviewState.importMessage?.let { Text(it, color = Dark.Muted) }
                    TextButton(onClick = { reviewOpen = false; onReview() }) {
                        Text("Advanced local manager")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { reviewModel.confirmPendingReview() },
                    enabled = reviewState.canInstallReviewed &&
                        previewMatchesCurrentArchive && reviewCount > 0) {
                    Text("Install reviewed archive")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { reviewModel.discardPendingReview() },
                        enabled = !reviewState.isApplyingReview) { Text("Discard") }
                    TextButton(onClick = { reviewOpen = false },
                        enabled = !reviewState.isApplyingReview) { Text("Close") }
                }
            }
        )
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 18.dp, vertical = 12.dp)
        .testTag("cinderbox.screen.download-queue-v2"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text("‹ Back") }
        Text("Downloads", style = MaterialTheme.typography.headlineMedium,
            color = Dark.Ink, fontWeight = FontWeight.Bold)
        Text("$current active · $pausedCount paused · $attention need attention · $reviewCount awaiting review",
            style = MaterialTheme.typography.bodyMedium, color = Dark.Muted)
        if (!BuildConfig.CBNX_LAB) {
            var batchOpen by remember { mutableStateOf(false) }
            Surface(color = Dark.Paper, border = BorderStroke(1.dp, Dark.Line),
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().testTag("cbusf07.dashboard")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { batchOpen = !batchOpen }) {
                        Text(if (batchOpen) "Hide batch dashboard" else "Open batch dashboard")
                    }
                    if (batchOpen) {
                        val nexus = koinInject<NexusModSource>()
                        val adapter = remember(context, nexus, manager) {
                            UserscriptNativeAdmission(context.applicationContext, nexus, manager)
                        }
                        val probe = UserscriptProbe.INSTANCE
                        var windowOpen by remember { mutableStateOf(probe.snapshot().downloadsEnabled) }
                        LaunchedEffect(probe) {
                            while (true) { windowOpen = probe.snapshot().downloadsEnabled; delay(1500) }
                        }
                        UserscriptBatchControls(probe, File(context.filesDir, "userscript-batches-v1"),
                            File(context.filesDir, "userscript-batch-runs-v1"), adapter, windowOpen,
                            onReview = showReview, onOperations = onOpenOperations)
                    }
                }
            }
            val admission by NxmAdmissionRuntime.state.collectAsState()
            val recovery by NxmAdmissionRuntime.recoveryState.collectAsState()
            var detailsOpen by remember { mutableStateOf(false) }
            var dismissRequest by remember { mutableStateOf<String?>(null) }
            if (dismissRequest != null) {
                AlertDialog(onDismissRequest = { dismissRequest = null },
                    title = { Text("Dismiss browser request tracking?") },
                    text = { Text("Inspect Downloads and installed Mods before dismissing an uncertain request. This removes tracking only; it does not cancel, install, or delete any mod.") },
                    confirmButton = { TextButton(onClick = {
                        NxmAdmissionRuntime.dismissRecovery(dismissRequest!!)
                        dismissRequest = null
                    }) { Text("Dismiss tracking") } },
                    dismissButton = { TextButton(onClick = { dismissRequest = null }) { Text("Keep") } })
            }
            Surface(color = Dark.Paper, border = BorderStroke(1.dp, Dark.Line),
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
                    .testTag("cbus02.downloads.admission")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Browser requests", style = MaterialTheme.typography.titleSmall, color = Dark.Ink)
                    Text("${admission.waiting.size} waiting · ${if (admission.resolving == null) 0 else 1} resolving",
                        style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
                    Text("Authorization stays in memory; exact-file recovery is saved. Admitted downloads appear below.",
                        style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
                    if (!recovery.available) {
                        Text("Browser request tracking unavailable. New requests are refused until tracking can be read.",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    } else {
                        val attentionCount = recovery.rows.count {
                            it.phase in setOf(NxmRecoveryPolicy.Phase.REAUTH_REQUIRED,
                                NxmRecoveryPolicy.Phase.REFUSED, NxmRecoveryPolicy.Phase.VERIFY_REQUIRED)
                        }
                        Text("$attentionCount browser requests need attention",
                            style = MaterialTheme.typography.bodySmall, color = Dark.Muted,
                            modifier = Modifier.testTag("cbus03.recovery.count"))
                    }
                    TextButton(onClick = { detailsOpen = !detailsOpen }) {
                        Text(if (detailsOpen) "Hide request details" else "Show request details")
                    }
                    if (detailsOpen) {
                        admission.resolving?.let { Text("Resolving mod ${it.modId}, file ${it.fileId}") }
                        admission.waiting.forEach { Text("Waiting: mod ${it.modId}, file ${it.fileId}") }
                        recovery.rows.filterNot { it.phase in setOf(NxmRecoveryPolicy.Phase.WAITING,
                            NxmRecoveryPolicy.Phase.DISPATCHING) }.forEach { row ->
                            val native = NxmRecoveryPolicy.exactReceipt(row, records)
                            val status = when (row.phase) {
                                NxmRecoveryPolicy.Phase.REAUTH_REQUIRED -> "Fresh authorization required"
                                NxmRecoveryPolicy.Phase.REFUSED -> "Native admission refused"
                                NxmRecoveryPolicy.Phase.RECORDED -> if (native != null)
                                    "Native record: ${native.status}" else "Previously recorded; no matching current journal row"
                                NxmRecoveryPolicy.Phase.VERIFY_REQUIRED -> "Dispatch outcome uncertain; inspect Downloads and Mods"
                                else -> "Pending"
                            }
                            Text("Mod ${row.modId}, file ${row.fileId}: $status",
                                style = MaterialTheme.typography.bodySmall, color = Dark.Ink)
                            if (row.phase in setOf(NxmRecoveryPolicy.Phase.REAUTH_REQUIRED, NxmRecoveryPolicy.Phase.REFUSED)) {
                                TextButton(onClick = {
                                    NexusBrowserHandoff.createUrl(row.modId, row.fileId)?.let {
                                        NexusBrowserLauncher.open(context, it)
                                    }
                                }, modifier = Modifier.testTag("cbus03.recovery.retry-exact")) {
                                    Text("Request fresh link")
                                }
                            }
                            TextButton(onClick = { dismissRequest = row.id },
                                modifier = Modifier.testTag("cbus03.recovery.dismiss")) {
                                Text("Dismiss tracking")
                            }
                        }
                        admission.recent.asReversed().forEach {
                            Text("Mod ${it.identity.modId}, file ${it.identity.fileId}: ${it.message}",
                                style = MaterialTheme.typography.bodySmall, color = Dark.Ink)
                        }
                    }
                }
            }
        }
        if (showLegacy) Surface(color = Dark.Paper, border = BorderStroke(1.dp, Dark.Line),
            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
                .testTag("cbnx05b.downloads.companion")) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Firefox companion", style = MaterialTheme.typography.titleSmall, color = Dark.Ink)
                Text(when {
                    !companionState.listening -> "Disconnected · browser downloads still available"
                    companionState.connected && companionState.handoffEnabled -> "Connected · exact-file requests allowed"
                    companionState.connected -> "Connected · handoff requests turned off"
                    else -> "Pairing window open · not yet connected"
                }, style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
                Text("Pair or revoke in Settings. Choose a download destination in Firefox.",
                    style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !showUpdates, onClick = { showUpdates = false },
                label = { Text("Download queue") }, modifier = Modifier.testTag("cbnx04d.download-tab"))
            FilterChip(selected = showUpdates, onClick = { showUpdates = true },
                label = { Text("Updates") }, modifier = Modifier.testTag("cbnx04d.updates-tab"))
        }
        if (showUpdates) {
            Cbnx04UpdatesDashboard(reviewState,
                onCheckNow = { reviewModel.checkForUpdates() },
                onIgnoreVersion = { reviewModel.ignoreUpdate(it) },
                onRestoreVersion = { reviewModel.unignoreUpdate(it) },
                onOpenNexusMod = onOpenMod)
        } else {
        if (reviewCount > 0) {
            Surface(color = Dark.Paper, border = BorderStroke(1.dp, Dark.Line),
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Mod archive needs attention", color = Dark.Ink,
                        style = MaterialTheme.typography.titleSmall)
                    Text("$reviewCount archive(s) are safely stored. Inspect and install or discard them.",
                        style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
                    Button(onClick = showReview, modifier = Modifier.fillMaxWidth()
                        .testTag("cbnx02.downloads.review")) { Text("Review and install next archive") }
                }
            }
        }

        Surface(color = Dark.Paper, shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, Dark.Line)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Require approval before installing", color = Dark.Ink,
                            style = MaterialTheme.typography.bodyMedium)
                        Text("Off by default. Auto-install still validates the archive, checks destination changes, and retains rollback snapshots.",
                            color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = approvalRequired, onCheckedChange = { checked ->
                        val result = runCatching { ModDownloadPreferences.setRequiresApproval(context, checked) }
                        if (result.isSuccess) { approvalRequired = checked; preferenceError = false }
                        else preferenceError = true
                    }, modifier = Modifier.testTag("cbnx02.downloads.approval-toggle"))
                }
                if (preferenceError) Text("Could not save this setting", color = MaterialTheme.colorScheme.error)
            }
        }

        Row(Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in listOf("All", "Active", "Attention", "Finished")) {
                FilterChip(selected = filter == option, onClick = { filter = option },
                    label = { Text(option, style = MaterialTheme.typography.labelSmall) })
            }
        }

        if (visible.isEmpty()) {
            Surface(color = Dark.Paper, shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Dark.Line), modifier = Modifier.fillMaxWidth()) {
                Text("No downloads in this view. New Nexus downloads appear here automatically.",
                    color = Dark.Muted, modifier = Modifier.padding(16.dp))
            }
        }
        // Completion notifications prioritize the exact job, not an unrelated FIFO item.
        for (record in visible.sortedBy { if (it.id == selectedJobId) 0 else 1 }) {
            DownloadRecordCard(record, progress.state, showReview, onOpenMod,
                onCancel = { manager.cancelDownload() },
                isReviewHead = record.id == reviewHead.jobId,
                fromNotification = record.id == selectedJobId,
                onPause = { manager.pause(record.id) },
                onResume = { manager.resume(record.id) },
                onCancelOne = { manager.cancelOne(record.id) },
                onMoveUp = { manager.move(record.id, -1) },
                onMoveDown = { manager.move(record.id, 1) },
                onInspectEvidence = { inspectEvidence(record) },
                onRetryExact = {
                    NexusBrowserHandoff.createUrl(record.modId, record.fileId)?.let { url ->
                        NexusBrowserLauncher.open(context, url)
                    }
                })
        }
        if (records.any { it.status in setOf("INSTALLED", "COMPLETED", "CANCELLED", "FAILED", "DISCARDED") }) {
            if (historyError) Text("History retained: could not preserve exact batch outcome evidence.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { historyError = runCatching { journal.clearHistory() }.isFailure }, modifier = Modifier.fillMaxWidth()) {
                Text("Clear finished history")
            }
        }
        OutlinedButton(onClick = onOpenOperations, modifier = Modifier.fillMaxWidth()) {
            Text("Open operation center")
        }
        } // Download queue is hidden while the native Updates view is selected.
    }
}

@Composable
internal fun DownloadRecordCard(record: ModDownloadRecord, current: ModDownloadState,
    onReview: () -> Unit, onOpenMod: (String) -> Unit, onCancel: () -> Unit,
    isReviewHead: Boolean = true, fromNotification: Boolean = false,
    onPause: () -> Unit = {}, onResume: () -> Unit = {},
    onCancelOne: () -> Unit = {}, onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {}, onRetryExact: () -> Unit = {},
    onInspectEvidence: () -> Unit = {}) {
    val active = record.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING")
    val needsReview = record.status in setOf("REVIEW_REQUIRED", "BLOCKED")
    val fraction = if (record.total > 0) (record.received.toFloat() / record.total)
        .coerceIn(0f, 1f) else null
    Surface(color = Dark.Paper, shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Dark.Line), modifier = Modifier.fillMaxWidth()
            .testTag("cbnx02.downloads.job")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (fromNotification) Text("Opened from notification", color = Dark.Forest,
                style = MaterialTheme.typography.labelSmall)
            Text(record.name, color = Dark.Ink, style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold)
            Text(buildString {
                append(record.source.ifBlank { "Mod" })
                if (record.modId.isNotBlank()) append(" · Mod ${record.modId}")
                if (record.fileId.isNotBlank()) append(" · File ${record.fileId}")
            }, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            Text(record.status.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() },
                color = Dark.Forest, style = MaterialTheme.typography.labelMedium)
            if (record.detail.isNotBlank()) Text(record.detail, color = Dark.Muted,
                style = MaterialTheme.typography.bodySmall)
            if (record.status == "PAUSED") {
                Text("Resume only works during this app session, restarts from zero, and may require fresh Nexus authorization.",
                    style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
            }
            if (record.status == "INTERRUPTED") {
                Text("Authorization is not retained after a restart. Reopen the exact file in Firefox.",
                    style = MaterialTheme.typography.bodySmall, color = Dark.Muted)
            }
            if (record.status == "VERIFY_REQUIRED") {
                Text("Installation outcome needs inspection. Check installed Mods and the operation center before retrying.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (active && record.status == "DOWNLOADING") {
                if (fraction != null) LinearProgressIndicator(progress = { fraction },
                    modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(if (record.total > 0) "${record.received / 1024} / ${record.total / 1024} KiB"
                    else "${record.received / 1024} KiB received",
                    color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
            }
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (needsReview && isReviewHead) Button(onClick = onReview,
                    modifier = Modifier.testTag("cbnx02.downloads.review-item")) {
                    Text("Review and install")
                }
                if (needsReview && !isReviewHead) {
                    Text("Waiting for earlier reviews", color = Dark.Muted,
                        style = MaterialTheme.typography.labelSmall)
                }
                if (record.modId.isNotBlank()) {
                    OutlinedButton(onClick = { onOpenMod(record.modId) }) { Text("Mod details") }
                }
                if (record.source == "nexus" && record.modId.isNotBlank() &&
                    record.fileId.isNotBlank()) {
                    OutlinedButton(onClick = onInspectEvidence,
                        modifier = Modifier.testTag("cbnx05.evidence.open")) {
                        Text("Evidence details")
                    }
                }
                if (record.status == "DOWNLOADING" && current == ModDownloadState.DOWNLOADING) {
                    TextButton(onClick = onCancel) { Text("Cancel all transfers") }
                }
                if (record.status == "QUEUED") {
                    TextButton(onClick = onMoveUp, modifier = Modifier.testTag("cbnx02b.queue.up")) {
                        Text("Move up")
                    }
                    TextButton(onClick = onMoveDown, modifier = Modifier.testTag("cbnx02b.queue.down")) {
                        Text("Move down")
                    }
                }
                if (record.status in setOf("QUEUED", "DOWNLOADING")) {
                    TextButton(onClick = onPause, modifier = Modifier.testTag("cbnx02b.queue.pause")) {
                        Text("Pause")
                    }
                }
                if (record.status == "PAUSED") {
                    TextButton(onClick = onResume, modifier = Modifier.testTag("cbnx02b.queue.resume")) {
                        Text("Resume from start")
                    }
                }
                if (record.status in setOf("QUEUED", "DOWNLOADING", "PAUSED")) {
                    TextButton(onClick = onCancelOne, modifier = Modifier.testTag("cbnx02b.queue.cancel-one")) {
                        Text("Cancel this")
                    }
                }
                if (record.source == "nexus" &&
                    ModQueueControlPolicy.freshLinkAllowed(record.source, record.modId, record.fileId, record.status)) {
                    TextButton(onClick = onRetryExact, modifier = Modifier.testTag("cbnx02b.queue.retry-exact")) {
                        Text("Fresh link in Firefox")
                    }
                }
            }
        }
    }
}
