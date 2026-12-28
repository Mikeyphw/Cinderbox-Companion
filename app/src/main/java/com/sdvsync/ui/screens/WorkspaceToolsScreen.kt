package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sdvsync.mods.ModSnapshot
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import org.koin.androidx.compose.koinViewModel
import kotlinx.coroutines.launch

internal data class WorkspaceAction(val title: String, val onClick: () -> Unit)

/** Transitional native routes: expose existing, explicitly initiated workflows without
 * pretending future collections/Steam interfaces are already implemented. */
@Composable
internal fun WorkspaceToolsScreen(tab: WorkspaceTab, description: String, actions: List<WorkspaceAction>,
                                  content: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxSize().background(Dark.Background).verticalScroll(rememberScrollState())
        .padding(18.dp).testTag("cbwork01.content.${tab.name.lowercase(java.util.Locale.ROOT)}"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tab.title, style = MaterialTheme.typography.headlineMedium, color = Dark.Ink)
        Text(description, color = Dark.Muted, style = MaterialTheme.typography.bodyMedium)
        actions.forEach { action ->
            OutlinedButton(onClick = action.onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), border = null) {
                Text(action.title)
            }
        }
        content()
    }
}

/** Shared presentation host. The same guarded tools can be native tab content or a legacy dialog. */
@Composable
internal fun WorkspacePanelHost(embedded: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    if (embedded) content()
    else Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        content()
    }
}

@Composable
internal fun WorkspaceHealthScreen(model: ModManagerViewModel = koinViewModel()) {
    LocalProfilePage(model) { ModHealthDialog(model, embedded = true, onClose = {}) }
}

@Composable
internal fun WorkspaceModBackupsScreen(model: ModManagerViewModel = koinViewModel()) {
    LocalProfilePage(model) { WorkspaceModBackupsContent(model) }
}

@Composable
private fun LocalProfilePage(model: ModManagerViewModel, content: @Composable () -> Unit) {
    var advanced by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Dark.Background)) {
        LocalProfileControls(model, onAdvanced = { advanced = true })
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
    if (advanced) AdvancedLoadoutsDialog(model, onClose = { advanced = false }, onManage = {})
}

@Composable
private fun WorkspaceModBackupsContent(model: ModManagerViewModel) {
    val state by model.state.collectAsState()
    var showConfigs by remember { mutableStateOf(false) }
    if (showConfigs) {
        AdvancedLoadoutsDialog(model, onClose = { showConfigs = false }, onManage = {},
            embedded = true, initialTab = 2)
        return
    }
    var confirm by remember { mutableStateOf<ModSnapshot?>(null) }
    val scope = rememberCoroutineScope()
    var recovery by remember { mutableStateOf<List<String>>(emptyList()) }
    var recoveryMessage by remember { mutableStateOf<String?>(null) }
    var recoveryReview by remember { mutableStateOf(false) }
    var recoveryBusy by remember { mutableStateOf(false) }
    LaunchedEffect(model, state.isRestoringSnapshot, state.isLoadingSnapshots) {
        if (!state.isLoadingSnapshots && !state.isRestoringSnapshot) recovery = model.pendingStorageRecovery()
    }
    LaunchedEffect(model) { model.refreshRetainedSnapshots() }
    if (recoveryReview) {
        var stopped by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { if (!recoveryBusy) recoveryReview = false },
            title = { Text("Recover interrupted storage operations?") },
            text = { Column {
                Text(recovery.joinToString("\n"))
                Text("Recovery uses the original provider and checks the exact original bytes. Conflicts are preserved.")
                Row { Checkbox(stopped, { stopped = it }); Text("The game is fully closed", Modifier.padding(top = 12.dp)) }
            } },
            confirmButton = { TextButton(enabled = stopped && !recoveryBusy, onClick = {
                recoveryBusy = true
                scope.launch {
                    try {
                        runCatching { model.recoverReviewedStorage(stopped) }
                            .onSuccess { recoveryMessage = "Recovery completed" }
                            .onFailure { recoveryMessage = it.message ?: "Recovery failed" }
                        recovery = model.pendingStorageRecovery()
                    } finally { recoveryBusy = false; recoveryReview = false }
                }
            }) { Text(if (recoveryBusy) "Recovering…" else "Recover") } },
            dismissButton = { TextButton(enabled = !recoveryBusy, onClick = { recoveryReview = false }) { Text("Cancel") } })
    }
    confirm?.let { snapshot ->
        ReviewedModSnapshotDialog(model, snapshot, onClose = { confirm = null },
            onConfirm = { review, stopped ->
                confirm = null
                model.restoreRetainedSnapshot(review, stopped)
            })
    }
    LazyColumn(Modifier.fillMaxSize().background(Dark.Background)
        .testTag("cbwork04.backups"), contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Mod backups", style = MaterialTheme.typography.headlineSmall, color = Dark.Ink)
            if (recovery.isNotEmpty()) {
                Text("Interrupted storage operations: ${recovery.joinToString()}", color = MaterialTheme.colorScheme.error)
                TextButton(enabled = !recoveryBusy && !state.isRestoringSnapshot, onClick = { recoveryReview = true }) { Text("Review recovery") }
            }
            recoveryMessage?.let { Text(it, color = Dark.Ink) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = model::refreshRetainedSnapshots,
                    enabled = !state.isLoadingSnapshots && !state.isRestoringSnapshot,
                    modifier = Modifier.weight(1f), border = null) { Text("Refresh") }
                OutlinedButton(onClick = { showConfigs = true }, modifier = Modifier.weight(1f), border = null) { Text("Config backups") }
            }
            if (state.isLoadingSnapshots || state.isRestoringSnapshot) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.snapshotError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            state.importMessage?.let { Text(it, color = Dark.Ink) }
        }
        if (state.snapshots.isEmpty() && !state.isLoadingSnapshots && state.snapshotError == null)
            item { ModsPanel("No retained mod snapshots", "Backups appear when a mod is replaced, removed or restored.") }
        items(state.snapshots.sortedByDescending { it.createdAt }, key = { it.id }) { snapshot ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(snapshot.folder, style = MaterialTheme.typography.titleMedium)
                    Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(snapshot.createdAt)),
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !state.isRestoringSnapshot && !state.isLoadingSnapshots, onClick = { confirm = snapshot }) {
                        Text("Review restore")
                    }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceCollectionsScreen(model: com.sdvsync.ui.viewmodels.ModBrowseViewModel,
                                        onConfigure: () -> Unit) {
    val context = LocalContext.current
    val state by model.state.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(model) {
        model.configureWorkspace(com.sdvsync.ui.viewmodels.CatalogSurface.COLLECTIONS)
        model.setCatalogVisible(true)
        onPauseOrDispose { model.setCatalogVisible(false) }
    }
    fun openCollection(url: String) {
        try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(context, "No browser available", android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            android.widget.Toast.makeText(context, "Browser launch blocked", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    LazyColumn(Modifier.fillMaxSize().background(Dark.Background).testTag("cbwork05.collections"),
        contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Collections", color = Dark.Ink, style = MaterialTheme.typography.headlineSmall)
            Text("Browse published Stardew Valley collections. Collection deployment is not supported; review each mod separately.", color = Dark.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!state.hasApiKey) Button(onClick = onConfigure) { Text("Configure Nexus") }
                else Button(enabled = !state.collectionLoading, onClick = { model.loadCollections() },
                    modifier = Modifier.testTag("cbwork05.collections.load")) { Text(if (state.collections.isEmpty()) "Load collections" else "Refresh") }
                OutlinedButton(onClick = { openCollection("https://www.nexusmods.com/games/stardewvalley/collections") }, border = null) { Text("Nexus website") }
            }
            if (state.collectionLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.collectionError?.let { Text(androidx.compose.ui.res.stringResource(it.messageRes), color = MaterialTheme.colorScheme.error) }
            if (state.collections.isNotEmpty()) Text("${state.collections.size} shown · ${state.collectionTotal} reported", color = Dark.Muted)
            else if (state.collectionLoaded)
                Text(if (state.collectionTotal == 0) "No published collections reported." else "No verified public collections in this page.", color = Dark.Muted)
        }
        items(state.collections, key = { it.slug }) { collection ->
            val url = com.sdvsync.mods.api.nexusCollectionUrl(collection.slug)
            if (url != null) ModsPanel(collection.name, collection.summary.ifBlank { "Published Nexus collection" }) {
                Text(listOfNotNull(collection.modCount?.let { "$it mods" },
                    "${collection.downloads} downloads").joinToString(" · "), color = Dark.Muted)
                TextButton(onClick = { openCollection(url) }) { Text("View on Nexus") }
            }
        }
        if (state.collectionHasMore) item {
            OutlinedButton(enabled = !state.collectionLoading, onClick = { model.loadCollections(append = true) },
                modifier = Modifier.fillMaxWidth(), border = null) { Text("Load more collections") }
        }
    }
}
