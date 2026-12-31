package com.sdvsync.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.sdvsync.ui.policy.WorkspaceLayoutPolicy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.diagnostics.OperationArea
import com.sdvsync.diagnostics.OperationDestination
import com.sdvsync.diagnostics.WorkspaceActivity
import com.sdvsync.diagnostics.WorkspaceOperationsPolicy
import com.sdvsync.diagnostics.CenterItem
import com.sdvsync.diagnostics.CenterStatus
import com.sdvsync.diagnostics.OperationCenterEvidence
import com.sdvsync.diagnostics.OperationCenterEvidenceReader
import com.sdvsync.diagnostics.OperationCenterPolicy
import com.sdvsync.diagnostics.SyncOperationDiagnostics
import com.sdvsync.download.GameDownloadManager
import com.sdvsync.mods.ModDownloadManager
import com.sdvsync.ui.components.StardewTopAppBar
import com.sdvsync.ui.components.R44BResponsiveColumn
import com.sdvsync.ui.components.R44BStatePanel
import com.sdvsync.ui.policy.R44BStateKind
import com.sdvsync.ui.theme.SdvSyncThemeExtras
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.koin.compose.koinInject

/** Read-only operation status; no automatic retries, downloads, cleanup or recovery. */
@Composable
fun OperationCenterScreen(
    onBack: () -> Unit,
    onOpenDestination: (OperationDestination) -> Unit
) {
    val context = LocalContext.current
    val game: GameDownloadManager = koinInject()
    val mods: ModDownloadManager = koinInject()
    val gameProgress by game.progress.collectAsState()
    val smapiProgress by game.smapiProgress.collectAsState()
    val cinderboxProgress by game.cinderboxProgress.collectAsState()
    val modProgress by mods.progress.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val evidence by produceState<OperationCenterEvidence?>(null, refresh, resumed, context) {
        while (resumed) {
            value = withContext(Dispatchers.IO) { OperationCenterEvidenceReader.read(context) }
            delay(2000L)
        }
    }
    val activity by WorkspaceActivity.active.collectAsState()
    val syncRevision by SyncOperationDiagnostics.revision.collectAsState()
    // Do not copy raw errors, file names, save names or paths into cards or exports.
    val outcomes = remember(syncRevision) { SyncOperationDiagnostics.snapshot().map { it.outcome.name } }
    val modFraction = if (modProgress.totalBytes > 0L)
        modProgress.downloadedBytes.toDouble() / modProgress.totalBytes.toDouble() else 0.0
    val legacyCards = OperationCenterPolicy.build(
        gameState = gameProgress.state.name,
        modState = modProgress.state.name,
        smapiActive = smapiProgress.isRunning || smapiProgress.isDownloading,
        smapiError = smapiProgress.errorMessage != null,
        appDownloadActive = cinderboxProgress.isDownloading,
        pendingReview = evidence?.pendingModReview == true,
        journals = evidence?.journals.orEmpty(),
        syncOutcomes = outcomes,
        gamePercent = OperationCenterPolicy.percent(gameProgress.overallPercent),
        modPercent = OperationCenterPolicy.percent(modFraction.toFloat())
    )
    val operations = WorkspaceOperationsPolicy.build(legacyCards, evidence, activity)
    val cards = operations.map { it.card }
    var areaFilter by rememberSaveable { mutableStateOf("ALL") }
    var statusFilter by rememberSaveable { mutableStateOf("ALL") }
    val visible = operations.filter {
        (areaFilter == "ALL" || it.area.name == areaFilter) &&
            (statusFilter == "ALL" || it.card.status.name == statusFilter)
    }
    val report = remember(cards) {
        val records = JSONArray()
        cards.forEach { card ->
            records.put(JSONObject().put("id", card.id).put("status", card.status.name)
                .put("progress_percent", card.percent ?: JSONObject.NULL))
        }
        JSONObject().put("schema_version", 1).put("producer", "cinderbox-operation-center")
            .put("privacy", "allowlisted-status-only").put("operations", records).toString(2)
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val result = runCatching {
                val stream = checkNotNull(context.contentResolver.openOutputStream(uri))
                stream.use { it.write(report.toByteArray(Charsets.UTF_8)) }
            }
            Toast.makeText(context, if (result.isSuccess) "Status report exported" else "Could not export report",
                Toast.LENGTH_LONG).show()
        }
    }
    Scaffold(modifier = Modifier.testTag("cinderbox.screen.operation-center"),
        topBar = { StardewTopAppBar("Operation center", navigationIcon = {
        TextButton(onClick = onBack,
            modifier = Modifier.testTag("cinderbox.operation-center.back")) { Text("Back") }
    }) }) { padding ->
        R44BResponsiveColumn(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Text("Activity across all workspaces", style = MaterialTheme.typography.titleMedium)
            Text("${cards.count { it.status == CenterStatus.ACTION_REQUIRED }} categories need attention · " +
                "${cards.count { it.status == CenterStatus.ACTIVE }} active", style = MaterialTheme.typography.bodyMedium)
            com.sdvsync.notifications.OperationNotificationSettings()
            if (evidence == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Read-only status. No automatic retries, installation or recovery.",
                style = MaterialTheme.typography.bodySmall)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val refreshAction: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedButton(onClick = { refresh++ }, modifier = modifier, border = null) { Text("Refresh checks") }
                }
                val exportAction: @Composable (Modifier) -> Unit = { modifier ->
                    OutlinedButton(onClick = { export.launch("cinderbox-operation-status.json") },
                        enabled = evidence != null, modifier = modifier, border = null) { Text("Export report") }
                }
                if (WorkspaceLayoutPolicy.stackActions(maxWidth.value, LocalDensity.current.fontScale)) {
                    Column(Modifier.fillMaxWidth()) {
                        refreshAction(Modifier.fillMaxWidth())
                        exportAction(Modifier.fillMaxWidth())
                    }
                } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    refreshAction(Modifier.weight(1f))
                    exportAction(Modifier.weight(1f))
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = areaFilter == "ALL", onClick = { areaFilter = "ALL" }, label = { Text("All workspaces") }, border = null)
                OperationArea.entries.forEach { area ->
                    FilterChip(selected = areaFilter == area.name, onClick = { areaFilter = area.name },
                        label = { Text(area.title) }, modifier = Modifier.testTag("cbwork07.area.${area.name}"), border = null)
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = statusFilter == "ALL", onClick = { statusFilter = "ALL" }, label = { Text("All statuses") }, border = null)
                listOf(CenterStatus.ACTION_REQUIRED to "Attention", CenterStatus.ACTIVE to "Active",
                    CenterStatus.COMPLETED to "History", CenterStatus.IDLE to "Idle").forEach { (status, label) ->
                    FilterChip(selected = statusFilter == status.name, onClick = { statusFilter = status.name },
                        label = { Text(label) }, modifier = Modifier.testTag("cbwork07.status.${status.name}"), border = null)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (visible.isEmpty()) Text(if (evidence == null) "Checking retained operation evidence…"
                else "No matching operation categories.")
            visible.forEach { operation ->
                Column(Modifier.testTag("cbwork07.card.${operation.card.id}")) {
                    Text(operation.area.title, style = MaterialTheme.typography.labelMedium)
                    CenterStatusCard(operation.card, onClick = { onOpenDestination(operation.destination) })
                }
                Spacer(Modifier.height(8.dp))
            }
            Text("Journal entries and retained reviews can overlap. Live activity is process-local; " +
                "no automatic retries, installation or recovery are performed here.",
                style = MaterialTheme.typography.bodySmall)
            Text("Recovery journals are indicators, not proof that rollback succeeded. Inspect the relevant screen before modifying files.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CenterStatusCard(card: CenterItem, onClick: () -> Unit) {
    if (SdvSyncThemeExtras.isEarthy) {
        R44BStatePanel(
            kind = R44BStateKind.fromOperationStatus(card.status.name),
            title = card.title,
            description = card.detail,
            supportingText = card.percent?.let { "$it% reported" },
            actionLabel = card.action,
            onAction = onClick
        )
    } else {
        // Retain Classic's original status card and actions.
        Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(card.title, style = MaterialTheme.typography.titleMedium)
            Text(when (card.status) {
                CenterStatus.ACTIVE -> "In progress"
                CenterStatus.ACTION_REQUIRED -> "Needs attention"
                CenterStatus.COMPLETED -> "Completed"
                CenterStatus.IDLE -> "Idle"
            }, style = MaterialTheme.typography.labelMedium)
            card.percent?.let { Text("$it% reported", style = MaterialTheme.typography.labelSmall) }
            Spacer(Modifier.height(4.dp))
            Text(card.detail, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onClick) { Text(card.action) }
        }
        }
    }
}
