package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import com.sdvsync.mods.api.NexusIdJumpPolicy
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
import com.sdvsync.mods.ModArchivePreview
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
import com.sdvsync.installation.GameInstallationAdapter
import com.sdvsync.installation.InstallationCapability
import com.sdvsync.installation.InstallationLocation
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
import com.sdvsync.ui.theme.CinderboxColors as Dark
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
    selectedJobId: String? = null,
    openDependencyQueue: Boolean = false,
    onDependencyQueueOpened: () -> Unit = {},
    onOpenExactFile: (String, String) -> Unit = { modId, _ -> onOpenMod(modId) }
) {
    val context = LocalContext.current
    val legacyEnabled by NexusPairingBridge.legacyEnabled.collectAsState()
    val showLegacy = BuildConfig.CBNX_LAB || legacyEnabled
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    var companionState by remember { mutableStateOf(NexusPairingBridge.snapshot()) }
    LaunchedEffect(showLegacy, toolsOpen) {
        while (showLegacy && toolsOpen) {
            companionState = NexusPairingBridge.snapshot()
            delay(2000L)
        }
    }
    val journal = remember(context) { ModDownloadJournal(context) }
    val manager: ModDownloadManager = koinInject()
    val installation: GameInstallationAdapter = koinInject()
    val reviewModel: ModManagerViewModel = koinViewModel()
    val reviewState by reviewModel.state.collectAsState()
    val importRevision by reviewModel.importRevision.collectAsState()
    val persistentImportRunning by reviewModel.persistentImportRunning.collectAsState()
    val savedImport = remember(importRevision, persistentImportRunning, reviewState.isImportingArchive) { reviewModel.savedImportSummary() }
    val archivePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) reviewModel.importPersistentArchives(uris) }
    var reconnectIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    val reconnectPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        val index = reconnectIndex
        reconnectIndex = null
        if (uri != null && index != null) reviewModel.reselectImportSource(index, uri)
    }
    val recoverySource = remember(importRevision, persistentImportRunning) { reviewModel.recoveryImportSource() }
    val skippableSource = remember(importRevision, persistentImportRunning) { reviewModel.skippableImportSource() }
    val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()
    ) { uri -> if (uri != null) reviewModel.importFromFolder(uri) }
    val revision by ModDownloadJournal.revision.collectAsState()
    val records = remember(revision) { journal.list() }
    val reviewQueue = remember(context) { ModReviewQueue(context.filesDir) }
    val queueRevision by ModReviewQueue.revision.collectAsState()
    val reviewCount = remember(revision,queueRevision) { reviewQueue.pendingCount() }
    val reviewHead = remember(revision,queueRevision) { reviewQueue.receipt() }
    val previewMatchesCurrentArchive = reviewState.matchesReceipt(reviewHead)
    var reviewOpen by remember { mutableStateOf(false) }
    var healthOpen by remember { mutableStateOf(false) }
    var healthArchive by remember { mutableStateOf<ModArchivePreview?>(null) }
    var healthTab by remember { mutableStateOf(0) }
    LaunchedEffect(openDependencyQueue) {
        if (openDependencyQueue) {
            healthArchive = null
            healthTab = 2
            healthOpen = true
            onDependencyQueueOpened()
        }
    }
    if (healthOpen) ModHealthDialog(reviewModel, healthTab, healthArchive) {
        healthOpen = false; healthArchive = null
    }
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
                            installation.requireLocation(InstallationLocation.MODS, InstallationCapability.MANAGE_MODS),
                            System.currentTimeMillis())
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
    // Clicking Install authorizes just the currently displayed queue head.
    val showReview = {
        if (reviewHead.importKey != null) {
            reviewOpen = true
            reviewModel.openPendingReview()
        } else reviewModel.installPendingArchive(reviewHead)
    }
    var approvalRequired by remember(context) { mutableStateOf(ModDownloadPreferences.requiresApproval(context)) }
    val approvalRevision by ModDownloadPreferences.revision.collectAsState()
    LaunchedEffect(approvalRevision) {
        approvalRequired = ModDownloadPreferences.requiresApproval(context)
    }
    var filter by rememberSaveable { mutableStateOf("All") }
    var query by rememberSaveable { mutableStateOf("") }
    var showUpdates by rememberSaveable { mutableStateOf(false) }
    val browserAdmission by NxmAdmissionRuntime.state.collectAsState()
    val browserRecovery by NxmAdmissionRuntime.recoveryState.collectAsState()
    val browserAttention = browserRecovery.rows.count {
        it.phase in setOf(NxmRecoveryPolicy.Phase.REAUTH_REQUIRED, NxmRecoveryPolicy.Phase.REFUSED, NxmRecoveryPolicy.Phase.VERIFY_REQUIRED)
    }
    var menuOpen by remember { mutableStateOf(false) }
    var clearHistoryOpen by remember { mutableStateOf(false) }
    var historyBusy by remember { mutableStateOf(false) }
    val actionScope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    androidx.lifecycle.compose.LifecycleResumeEffect(reviewModel, showUpdates) {
        // Only the explicit Updates tab needs a local inventory walk.
        reviewModel.setLocalInventoryVisible(showUpdates)
        onPauseOrDispose { reviewModel.setLocalInventoryVisible(false) }
    }
    LaunchedEffect(selectedJobId) {
        if (selectedJobId != null) { showUpdates = false; filter = "All"; query = ""; toolsOpen = false; listState.scrollToItem(0) }
    }
    var preferenceError by remember { mutableStateOf(false) }
    var historyError by remember { mutableStateOf(false) }

    val attention = records.count { it.status in setOf("REVIEW_REQUIRED", "BLOCKED", "FAILED", "INTERRUPTED", "VERIFY_REQUIRED") }
    val pausedCount = records.count { it.status == "PAUSED" }
    val current = records.count { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING") }
    val visible = remember(records, filter, query, selectedJobId, reviewHead.jobId) {
        records.filter { record ->
            val matchesStatus = when (filter) {
                "Active" -> record.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING", "PAUSED")
                "Attention" -> record.status in setOf("REVIEW_REQUIRED", "BLOCKED", "FAILED", "INTERRUPTED", "VERIFY_REQUIRED")
                "Finished" -> record.status in setOf("INSTALLED", "COMPLETED", "CANCELLED", "DISCARDED")
                else -> true
            }
            matchesStatus && (query.isBlank() || listOf(record.name, record.modId, record.fileId).any { it.contains(query.trim(), true) })
        }.sortedBy { record ->
            when {
                record.id == selectedJobId -> 0
                record.status in setOf("DOWNLOADING", "VALIDATING", "INSTALLING") -> 1
                record.id == reviewHead.jobId -> 2
                record.status == "QUEUED" -> 3
                record.status == "PAUSED" -> 4
                record.status in setOf("REVIEW_REQUIRED", "BLOCKED", "FAILED", "INTERRUPTED", "VERIFY_REQUIRED") -> 5
                else -> 6
            }
        }
    }
    val queueIds = remember(records) { records.filter { it.status == "QUEUED" }.map { it.id } }
    if (clearHistoryOpen) AlertDialog(onDismissRequest = { clearHistoryOpen = false },
        title = { Text("Clear finished history?") },
        text = { Text("Active transfers, pending reviews and unresolved installation outcomes are retained.") },
        confirmButton = { TextButton(onClick = {
            clearHistoryOpen = false; historyBusy = true
            actionScope.launch {
                historyError = withContext(Dispatchers.IO) { runCatching { journal.clearHistory() }.isFailure }
                historyBusy = false
            }
        }) { Text("Clear history") } },
        dismissButton = { TextButton(onClick = { clearHistoryOpen = false }) { Text("Cancel") } })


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

    LaunchedEffect(reviewCount) { if (reviewCount == 0) reviewOpen = false }
    LaunchedEffect(queueRevision, reviewOpen) { if (reviewOpen) reviewModel.refreshSafetyState() }
    if (reviewOpen && !healthOpen) {
        ModArchiveReviewDialog(
            state = reviewState, matchesHead = previewMatchesCurrentArchive && reviewCount > 0,
            onClose = { reviewOpen = false }, onRefresh = { reviewModel.refreshSafetyState() },
            onInstall = { reviewOpen = false; reviewModel.confirmPendingReview(reviewState, it) },
            onDiscard = { reviewOpen = false; reviewModel.discardPendingReview(reviewState) },
            onMode = reviewModel::chooseReplacementMode, onCategory = reviewModel::chooseInstallCategory,
            onBatchPolicy = reviewModel::chooseBatchPolicy,
            onAdvanced = { reviewOpen = false; onReview() },
            onHealth = { healthTab = 0; healthOpen = true },
            onDependencies = { healthArchive = reviewState.pendingPreview; healthTab = 2; healthOpen = true }
        )
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().background(Dark.Background)
        .padding(horizontal = 14.dp).testTag("cinderbox.screen.download-queue-v2")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, "Back") }
            Text("Downloads", style = MaterialTheme.typography.headlineSmall, color = Dark.Ink, modifier = Modifier.weight(1f))
            IconButton(onClick = { healthArchive = null; healthTab = 2; healthOpen = true },
                modifier = Modifier.testTag("cbmod09.downloads-queue")) { Icon(Icons.Outlined.Extension, "Dependency queue") }
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.testTag("cbfinal09.downloads.options")) { Icon(Icons.Outlined.MoreVert, "Download options") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text(if (toolsOpen) "Hide browser and batch tools" else "Browser requests and batch tools") },
                        onClick = { menuOpen = false; toolsOpen = !toolsOpen; showUpdates = false; actionScope.launch { listState.scrollToItem(0) } })
                    DropdownMenuItem(text = { Text("Operation center") }, onClick = { menuOpen = false; onOpenOperations() },
                        modifier = Modifier.testTag("cbfinal09.downloads.operations"))
                    DropdownMenuItem(text = { Text("Clear finished history") }, enabled = !historyBusy &&
                        records.any { it.status in setOf("INSTALLED", "COMPLETED", "CANCELLED", "FAILED", "DISCARDED") },
                        onClick = { menuOpen = false; clearHistoryOpen = true })
                }
            }
        }
        if (!BuildConfig.CBNX_LAB && !showUpdates) {
            com.sdvsync.notifications.OperationNotificationSettings()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { archivePicker.launch(arrayOf("application/zip",
                    "application/x-zip-compressed", "application/x-7z-compressed", "application/vnd.rar",
                    "application/x-rar-compressed", "application/octet-stream")) },
                    enabled = savedImport == null && !persistentImportRunning && !reviewState.isImportingArchive && !reviewState.isApplyingReview,
                    modifier = Modifier.weight(1f)) { Text("Import archives") }
                OutlinedButton(onClick = { folderPicker.launch(null) },
                    enabled = savedImport == null && !persistentImportRunning && !reviewState.isImportingArchive && !reviewState.isApplyingReview,
                    modifier = Modifier.weight(1f)) { Text("Import folder") }
            }
            if (persistentImportRunning || reviewState.isImportingArchive) LinearProgressIndicator(Modifier.fillMaxWidth())
            savedImport?.let { summary ->
                Text("Saved import · $summary", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (persistentImportRunning) TextButton(onClick = reviewModel::pauseArchiveImport) { Text("Pause import") }
                    else {
                        TextButton(onClick = reviewModel::resumeSavedImport) { Text("Resume import") }
                        TextButton(onClick = reviewModel::discardSavedImport) { Text("Discard remainder") }
                    }
                }
                if (!persistentImportRunning) skippableSource?.let { index ->
                    TextButton(onClick = { reviewModel.skipImportSource(index) }) { Text("Skip source ${index + 1}") }
                }
                if (!persistentImportRunning && recoverySource != null) {
                    TextButton(onClick = {
                        reconnectIndex = recoverySource
                        reconnectPicker.launch(arrayOf("application/zip", "application/octet-stream",
                            "application/x-zip-compressed", "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed"))
                    }) { Text("Select source ${recoverySource + 1} again") }
                }
            }
            reviewState.importMessage?.let { Text(it, color = Dark.Muted, style = MaterialTheme.typography.bodySmall) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).heightIn(min = 48.dp).testTag("cbnx04d.download-tab")
                .selectable(selected = !showUpdates, role = Role.Tab) { showUpdates = false; actionScope.launch { listState.scrollToItem(0) } }, contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.FileDownload, "Download queue", tint = if (!showUpdates) Dark.Forest else Dark.Muted)
            }
            Box(Modifier.weight(1f).heightIn(min = 48.dp).testTag("cbnx04d.updates-tab")
                .selectable(selected = showUpdates, role = Role.Tab) { showUpdates = true; actionScope.launch { listState.scrollToItem(0) } }, contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.SystemUpdate, "Updates", tint = if (showUpdates) Dark.Forest else Dark.Muted)
            }
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showUpdates) {
                item(key = "updates") {
                    Cbnx04UpdatesDashboard(reviewState,
                        onCheckNow = { reviewModel.checkForUpdates() },
                        onIgnoreVersion = { reviewModel.ignoreUpdate(it) },
                        onRestoreVersion = { reviewModel.unignoreUpdate(it) }, onOpenNexusMod = onOpenMod)
                }
            } else {
                item(key = "queue-header") {
                    Text("$current active · $pausedCount paused · $attention need attention", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    if (reviewCount > 0) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("$reviewCount staged archive(s)", color = Dark.Warn, modifier = Modifier.weight(1f))
                            Button(onClick = showReview, enabled = !reviewState.isPreparingReview && !reviewState.isApplyingReview, modifier = Modifier.testTag("cbnx02.downloads.review")) { Text(if (reviewHead.importKey != null) "Review next" else "Install next") }
                        }
                    }
                    if (reviewCount > 1 && reviewHead.autoScope == null)
                        TextButton(enabled = !reviewState.isApplyingReview && !reviewState.isPreparingReview,
                            onClick = { reviewOpen = false; reviewModel.deferPendingReview(reviewHead) }) { Text("Move current review to end") }
                    if (reviewState.isPreparingReview || reviewState.isApplyingReview) LinearProgressIndicator(Modifier.fillMaxWidth())
                    reviewState.importMessage?.let { Text(it, color = Dark.Ink) }
                    if (reviewCount > 0 && previewMatchesCurrentArchive && (!reviewState.canInstallReviewed || reviewState.importMessage != null) &&
                        !reviewState.isPreparingReview && !reviewState.isApplyingReview)
                        TextButton(onClick = { reviewOpen = true }) { Text("Resolve archive issue") }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Hold downloads for manual installation", color = Dark.Ink)
                            Text(if (approvalRequired) "Archives wait for an Install action" else "Explicit downloads install when safe; conflicts stay queued",
                                color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = approvalRequired, onCheckedChange = { checked ->
                            val result = runCatching { ModDownloadPreferences.setRequiresApproval(context, checked) }
                            if (result.isSuccess) { approvalRequired = checked; preferenceError = false } else preferenceError = true
                        }, modifier = Modifier.testTag("cbnx02.downloads.approval-toggle"))
                    }
                    if (preferenceError) Text("Could not save this setting", color = Dark.Danger)
                    if (!BuildConfig.CBNX_LAB && (!browserRecovery.available || browserAttention > 0 ||
                        browserAdmission.waiting.isNotEmpty() || browserAdmission.resolving != null)) {
                        TextButton(onClick = { toolsOpen = true }, modifier = Modifier.testTag("cbfinal09.browser-attention")) {
                            Text(if (!browserRecovery.available) "Browser tracking unavailable"
                                else "Browser requests: ${browserAdmission.waiting.size} waiting · $browserAttention need attention")
                        }
                    }
                    if (historyError) Text("History retained: could not preserve exact batch outcome evidence.", color = Dark.Danger)
                }
                if (toolsOpen) item(key = "browser-tools") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!BuildConfig.CBNX_LAB) {
            var batchOpen by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().testTag("cbusf07.dashboard")) {
                Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
            Column(Modifier.fillMaxWidth().testTag("cbus02.downloads.admission")) {
                Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        if (showLegacy) Column(Modifier.fillMaxWidth().testTag("cbnx05b.downloads.companion")) {
            Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

                    }
                }
                item(key = "queue-filter") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextField(query, { query = it.take(120) }, singleLine = true, placeholder = { Text("Find download") },
                            leadingIcon = { Icon(Icons.Outlined.Search, null) },
                            trailingIcon = if (query.isNotBlank()) { { IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear search") } } } else null,
                            modifier = Modifier.weight(1f).testTag("cbfinal09.downloads.search"),
                            colors = com.sdvsync.ui.components.flatFieldColors())
                        Box {
                            var filterOpen by remember { mutableStateOf(false) }
                            IconButton(onClick = { filterOpen = true }) {
                                Icon(Icons.Outlined.FilterList, "Filter downloads: $filter", tint = if (filter == "All") Dark.Muted else Dark.Forest)
                            }
                            DropdownMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                                listOf("All", "Active", "Attention", "Finished").forEach { option ->
                                    DropdownMenuItem(text = { Text(option) }, onClick = { filter = option; filterOpen = false },
                                        trailingIcon = if (filter == option) { { Icon(Icons.Outlined.Check, "Selected") } } else null)
                                }
                            }
                        }
                    }
                }
                if (visible.isEmpty()) item(key = "empty") {
                    Text("No downloads in this view. New Nexus downloads appear here automatically.", color = Dark.Muted,
                        modifier = Modifier.padding(vertical = 14.dp))
                }
                items(visible, key = { it.id }) { record ->
                    val queueIndex = queueIds.indexOf(record.id)
                    DownloadRecordCard(record, showReview, onOpenMod,
                        onCancel = { manager.cancelDownload() },
                        isReviewHead = record.id == reviewHead.jobId,
                        fromNotification = record.id == selectedJobId,
                        canMoveUp = ModQueueControlPolicy.validMove(queueIndex, queueIds.size, -1),
                        canMoveDown = ModQueueControlPolicy.validMove(queueIndex, queueIds.size, 1),
                        onPause = { manager.pause(record.id) }, onResume = { manager.resume(record.id) },
                        onCancelOne = { manager.cancelOne(record.id) },
                        onMoveUp = { manager.move(record.id, -1) }, onMoveDown = { manager.move(record.id, 1) },
                        onInspectEvidence = { inspectEvidence(record) },
                        onOpenExactFile = onOpenExactFile,
                        onRetryExact = {
                            NexusBrowserHandoff.createUrl(record.modId, record.fileId)?.let { url -> NexusBrowserLauncher.open(context, url) }
                        })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadRecordCard(record: ModDownloadRecord,
    onReview: () -> Unit, onOpenMod: (String) -> Unit, onCancel: () -> Unit,
    isReviewHead: Boolean = true, fromNotification: Boolean = false,
    onPause: () -> Unit = {}, onResume: () -> Unit = {},
    onCancelOne: () -> Unit = {}, onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {}, onRetryExact: () -> Unit = {},
    onInspectEvidence: () -> Unit = {}, canMoveUp: Boolean = true, canMoveDown: Boolean = true,
    onOpenExactFile: ((String, String) -> Unit)? = null) {
    val needsReview = record.status in setOf("REVIEW_REQUIRED", "BLOCKED")
    val fraction = if (record.total > 0) (record.received.toFloat() / record.total).coerceIn(0f, 1f) else null
    var more by remember(record.id) { mutableStateOf(false) }
    var cancelAllOpen by remember(record.id) { mutableStateOf(false) }
    val statusIcon = when (record.status) {
        "QUEUED" -> Icons.Outlined.Schedule
        "DOWNLOADING" -> Icons.Outlined.FileDownload
        "PAUSED" -> Icons.Outlined.PauseCircle
        "VALIDATING", "INSTALLING" -> Icons.Outlined.Sync
        "REVIEW_REQUIRED", "BLOCKED", "VERIFY_REQUIRED", "FAILED", "INTERRUPTED" -> Icons.Outlined.Warning
        "INSTALLED", "COMPLETED" -> Icons.Outlined.CheckCircle
        else -> Icons.Outlined.Info
    }
    val statusColor = when (record.status) {
        "REVIEW_REQUIRED", "BLOCKED", "VERIFY_REQUIRED", "FAILED", "INTERRUPTED" -> Dark.Warn
        "DOWNLOADING", "VALIDATING", "INSTALLING", "INSTALLED", "COMPLETED" -> Dark.Forest
        else -> Dark.Muted
    }
    if (cancelAllOpen) AlertDialog(onDismissRequest = { cancelAllOpen = false },
        title = { Text("Cancel all transfers?") },
        text = { Text("This affects the complete transfer queue, not just this file. Pending archive reviews are retained.") },
        confirmButton = { TextButton(onClick = { cancelAllOpen = false; onCancel() }, modifier = Modifier.testTag("cbfinal09.cancel-all-confirm")) { Text("Cancel all transfers") } },
        dismissButton = { TextButton(onClick = { cancelAllOpen = false }) { Text("Keep transfers") } })
    Column(Modifier.fillMaxWidth().testTag("cbnx02.downloads.job").padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (fromNotification) Text("Opened from notification", color = Dark.Forest, style = MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(statusIcon, record.status.lowercase().replace('_', ' '), tint = statusColor, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text(record.name, color = Dark.Ink, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(buildString {
                    append(record.source.ifBlank { "Mod" })
                    if (record.modId.isNotBlank()) append(" · Mod ${record.modId}")
                    if (record.fileId.isNotBlank()) append(" · File ${record.fileId}")
                }, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (record.source == "nexus" && NexusIdJumpPolicy.parse(record.modId) != null ||
                record.status in setOf("QUEUED", "DOWNLOADING")) Box {
                IconButton(onClick = { more = true }, modifier = Modifier.testTag("cbfinal09.downloads.job-menu")) {
                    Icon(Icons.Outlined.MoreVert, "Actions for ${record.name}")
                }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    if (record.source == "nexus" && NexusIdJumpPolicy.parse(record.modId) != null) {
                        val exact = NexusIdJumpPolicy.parse(record.modId, record.fileId)?.fileId
                        DropdownMenuItem(text = { Text(if (exact != null && onOpenExactFile != null) "Open exact Nexus file" else "Mod details") },
                            onClick = {
                                more = false
                                if (exact != null && onOpenExactFile != null) onOpenExactFile(record.modId, exact)
                                else onOpenMod(record.modId)
                            }, modifier = Modifier.testTag("cbfinal09.downloads.open-file"))
                    }
                    if (record.source == "nexus" && NexusIdJumpPolicy.parse(record.modId, record.fileId)?.fileId != null)
                        DropdownMenuItem(text = { Text("Evidence details") }, onClick = { more = false; onInspectEvidence() },
                            modifier = Modifier.testTag("cbnx05.evidence.open"))
                    if (record.status == "DOWNLOADING")
                        DropdownMenuItem(text = { Text("Cancel all transfers") }, onClick = { more = false; cancelAllOpen = true })
                    if (record.status == "QUEUED") {
                        DropdownMenuItem(text = { Text("Move up") }, enabled = canMoveUp, onClick = { more = false; onMoveUp() },
                            modifier = Modifier.testTag("cbnx02b.queue.up"))
                        DropdownMenuItem(text = { Text("Move down") }, enabled = canMoveDown, onClick = { more = false; onMoveDown() },
                            modifier = Modifier.testTag("cbnx02b.queue.down"))
                    }
                }
            }
        }
        Text(record.status.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }, color = statusColor,
            style = MaterialTheme.typography.labelMedium)
        if (record.detail.isNotBlank()) Text(record.detail, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        if (record.status == "PAUSED") Text("Resume restarts from zero and may require fresh authorization.", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        if (record.status == "INTERRUPTED") Text("Reopen the exact file in Firefox; authorization is not retained after a restart.", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        if (record.status == "VERIFY_REQUIRED") Text("Inspect installed Mods and operations before retrying an uncertain outcome.", color = Dark.Danger, style = MaterialTheme.typography.bodySmall)
        if (record.status == "DOWNLOADING") {
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(if (record.total > 0) "${record.received / 1024} / ${record.total / 1024} KiB" else "${record.received / 1024} KiB received",
                color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
            if (needsReview && isReviewHead) Button(onClick = onReview, modifier = Modifier.testTag("cbnx02.downloads.review-item")) { Text("Install") }
            if (needsReview && !isReviewHead) Text("Waiting for earlier archives", color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
            if (ModQueueControlPolicy.canPause(record.status))
                IconButton(onClick = onPause, modifier = Modifier.testTag("cbnx02b.queue.pause")) { Icon(Icons.Outlined.Pause, "Pause this transfer") }
            if (ModQueueControlPolicy.canResumeInSession(record.status))
                IconButton(onClick = onResume, modifier = Modifier.testTag("cbnx02b.queue.resume")) { Icon(Icons.Outlined.PlayArrow, "Resume from start") }
            if (ModQueueControlPolicy.canCancel(record.status))
                IconButton(onClick = onCancelOne, modifier = Modifier.testTag("cbnx02b.queue.cancel-one")) { Icon(Icons.Outlined.Close, "Cancel this transfer", tint = Dark.Danger) }
            if (ModQueueControlPolicy.freshLinkAllowed(record.source, record.modId, record.fileId, record.status))
                TextButton(onClick = onRetryExact, modifier = Modifier.testTag("cbnx02b.queue.retry-exact")) {
                    Icon(Icons.Outlined.OpenInNew, null); Spacer(Modifier.width(6.dp)); Text("Fresh Nexus link")
                }
        }
    }
}
