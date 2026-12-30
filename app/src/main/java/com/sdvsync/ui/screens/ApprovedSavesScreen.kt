package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.remember
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.sdvsync.ui.policy.WorkspaceTab
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sdvsync.ui.components.CinderboxBrandTopBar
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.DashboardViewModel
import com.sdvsync.ui.viewmodels.SaveEntry
import org.koin.androidx.compose.koinViewModel

/**
 * UX-04: local-first Saves. Displays only data supplied by DashboardViewModel.
 * No filesystem path, write authorization, automatic sync or fake farm inventory.
 * The existing Dashboard and detail/backup/sync workflows remain available.
 */
@Composable
fun ApprovedSavesScreen(
    isSteamConnected: Boolean,
    onConnectSteam: () -> Unit,
    onOpenSave: (String) -> Unit,
    onOpenBackups: (String) -> Unit,
    onOpenSyncDetail: (String, Boolean, Boolean) -> Unit,
    onOpenSyncHistory: () -> Unit,
    onOpenAdvancedSaves: () -> Unit,
    onOpenSaveReview: (String) -> Unit = {},
    viewModel: DashboardViewModel = koinViewModel(),
    onOpenOperationCenter: () -> Unit = {},
    workspaceTab: WorkspaceTab? = null,
    onOpenCloud: () -> Unit = {},
    onOpenBackupsWorkspace: () -> Unit = {},
    onFixAccess: () -> Unit = {}
) {
    val state by viewModel.state.collectAsState()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::importSelectedBundle)
    }
    var legacyCloudSelected by rememberSaveable { mutableStateOf(false) }
    val cloudSelected = workspaceTab == WorkspaceTab.CLOUD || (workspaceTab == null && legacyCloudSelected)
    var search by rememberSaveable { mutableStateOf("") }
    var cloudFilter by rememberSaveable { mutableStateOf("All") }
    if (workspaceTab == null) LaunchedEffect(viewModel) { viewModel.refresh() }
    else {
        LifecycleResumeEffect(viewModel, workspaceTab) {
            viewModel.configureNativeWorkspace(if (cloudSelected) "cloud" else "local")
            if (cloudSelected) viewModel.validateCloudObservation()
            else viewModel.refreshWorkspaceSaves(includeCloud = false)
            onPauseOrDispose { viewModel.cancelWorkspaceRead() }
        }
        LaunchedEffect(isSteamConnected, cloudSelected) {
            if (cloudSelected && !isSteamConnected) viewModel.clearCloudObservation()
        }
    }
    fun refresh() {
        if (workspaceTab == null) viewModel.refresh(isUserRefresh = true)
        else viewModel.refreshWorkspaceSaves(includeCloud = cloudSelected)
    }
    val visible = state.saves.distinctBy { it.folderName }.filter { save ->
        val inPane = if (cloudSelected && workspaceTab != null) when (cloudFilter) {
            "Cloud" -> save.hasCloud
            "Local" -> save.hasLocal && !save.hasCloud
            "Both" -> save.hasCloud && save.hasLocal
            else -> true
        } else if (cloudSelected) save.hasCloud else save.hasLocal
        inPane && listOf(save.folderName, save.localMeta?.farmName.orEmpty(), save.localMeta?.farmerName.orEmpty(),
            save.cloudMeta?.farmName.orEmpty(), save.cloudMeta?.farmerName.orEmpty()).any { it.contains(search.trim(), true) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(Dark.Background)
            .testTag("cinderbox.screen.saves"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 18.dp, end = 18.dp, top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.isImporting || state.importResult != null) item {
            if (state.isImporting) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.importResult?.let { message ->
                Text(message, color = Dark.Ink)
                TextButton(onClick = viewModel::clearImportResult) { Text("Dismiss") }
            }
        }
        if (workspaceTab == null) item {
            CinderboxBrandTopBar(
                subtitle = "LOCAL & CLOUD",
                onOpenOperationCenter = onOpenOperationCenter
            )
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (workspaceTab == WorkspaceTab.CLOUD) "Steam Cloud" else "My saves", color = Dark.Ink,
                    style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f).semantics { heading() })
                IconButton(onClick = { refresh() }, enabled = !state.isLoading && (!cloudSelected || isSteamConnected),
                    modifier = Modifier.testTag("cbwork06.saves.refresh")) { Icon(Icons.Outlined.Refresh, if (cloudSelected) "Check cloud" else "Scan saves") }
                IconButton(onClick = if (cloudSelected) onOpenSyncHistory else onOpenBackupsWorkspace) {
                    Icon(if (cloudSelected) Icons.Outlined.History else Icons.Outlined.Backup,
                        if (cloudSelected) "Sync history" else "Backups")
                }
                if (!cloudSelected) {
                    IconButton(enabled = !state.isImporting, onClick = {
                        importer.launch(arrayOf("application/zip", "application/octet-stream"))
                    }) { Icon(Icons.Outlined.FileUpload, "Import save bundle") }
                    IconButton(onClick = onOpenAdvancedSaves) { Icon(Icons.Outlined.MoreVert, "Advanced saves") }
                }
            }
        }
        if (workspaceTab == null) item {
            Row(Modifier.fillMaxWidth().testTag("cinderbox.saves.cloud-pane"), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SavePaneButton("Local saves", !cloudSelected, Modifier.weight(1f).testTag("cinderbox.saves.local-tab")) { legacyCloudSelected = false }
                SavePaneButton(if (isSteamConnected) "Cloud saves" else "Cloud · Locked", cloudSelected, Modifier.weight(1f).testTag("cinderbox.saves.cloud-tab")) { legacyCloudSelected = true }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(search, { search = it.take(120) }, singleLine = true,
                    placeholder = { Text("Find save") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    modifier = Modifier.weight(1f).testTag("cbwork06.saves.search"), colors = com.sdvsync.ui.components.flatFieldColors())
                if (cloudSelected && state.cloudInventoryKnown && state.localInventoryKnown) {
                    var filterOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { filterOpen = true }) { Icon(Icons.Outlined.FilterList, "Filter: $cloudFilter") }
                        DropdownMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                            listOf("All", "Cloud", "Local", "Both").forEach { value ->
                                DropdownMenuItem(text = { Text(value) }, onClick = { cloudFilter = value; filterOpen = false },
                                    trailingIcon = if (cloudFilter == value) { { Icon(Icons.Outlined.Check, "Selected") } } else null)
                            }
                        }
                    }
                }
                if (!cloudSelected && workspaceTab != null) IconButton(onClick = onOpenCloud, modifier = Modifier.testTag("cinderbox.saves.cloud-tab")) { Icon(Icons.Outlined.Cloud, "Steam Cloud") }
            }
            if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.workspaceWarning?.let { Text(it, color = Dark.Warn) }
            state.error?.let { Text(it, color = Dark.Warn) }
            if (state.isStagingMode) Text("Save access points to a staging folder.", color = Dark.Warn)
            if (!cloudSelected && workspaceTab != null && !state.isLoading && !state.localInventoryKnown)
                TextButton(onClick = onFixAccess) { Text("Manage file access") }
        }
        if (!cloudSelected && workspaceTab == null) {
            item {
                SavesNotice(
                    title = "Local saves are always available",
                    detail = "No Steam account needed to view, back up or inspect your farms.")
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${visible.size} local ${if (visible.size == 1) "farm" else "farms"}",
                        color = Dark.Ink, style = MaterialTheme.typography.titleSmall)
                    OutlinedButton(onClick = onOpenSyncHistory,
                        modifier = Modifier.testTag("cinderbox.saves.history"), border = null) {
                        Text("Sync history", color = Dark.Ink)
                    }
                }
            }
        }
        if (cloudSelected && !isSteamConnected) {
            item {
                SavesEmptyCard(
                    title = "Cloud saves are optional",
                    detail = "Connect Steam when you want to sync or view cloud saves. Your local farms are available without signing in.",
                    buttonLabel = "Connect Steam", buttonAction = onConnectSteam)
            }
        } else if (cloudSelected && workspaceTab != null && !state.workspaceLoaded && !state.isLoading) {
            item { SavesEmptyCard("Check Steam Cloud", "List saves and local counterparts on request. No save contents will be downloaded.", "Check cloud", { refresh() }) }
        } else if (cloudSelected && state.offlineMode && !state.isLoading) {
            item {
                SavesEmptyCard("Steam Cloud unavailable",
                    "Local saves remain accessible. Signing in alone does not guarantee cloud access.",
                    "Retry cloud check", { refresh() })
            }
        } else if (state.isLoading && state.saves.isEmpty()) {
            item { SavesEmptyCard("Loading your saves", "Checking available save metadata. No sync has started.") }
        } else if (state.error != null && state.saves.isEmpty()) {
            item {
                SavesEmptyCard("Could not load saves",
                    "Local save information is currently unavailable. Existing files were not changed.",
                    "Retry scan", { refresh() })
            }
        } else if (visible.isEmpty() && (search.isNotBlank() || cloudFilter != "All") && state.saves.isNotEmpty()) {
            item { SavesEmptyCard("No matching saves", "Clear the search or filter.", "Clear filters", { search = ""; cloudFilter = "All" }) }
        } else if (visible.isEmpty()) {
            item {
                SavesEmptyCard(if (cloudSelected) "No cloud saves loaded" else "No local saves found",
                    if (cloudSelected) "No Steam Cloud saves were returned. No sync has been started."
                    else "Check local file access in Settings. No Steam account is required.",
                    if (!cloudSelected) "Manage file access" else null, if (!cloudSelected) onFixAccess else null)
            }
        } else {
            items(visible, key = { it.folderName }) { save ->
                ApprovedSaveRow(
                    save = save,
                    isCloud = cloudSelected,
                    isSteamConnected = isSteamConnected,
                    nativeCloud = workspaceTab == WorkspaceTab.CLOUD,
                    syncReady = workspaceTab == null || (cloudSelected && state.cloudInventoryKnown && state.localInventoryKnown),
                    onOpenSave = { onOpenSave(save.folderName) },
                    onOpenBackups = { onOpenBackups(save.folderName) },
                    onReviewSync = { onOpenSyncDetail(save.folderName, save.hasCloud, save.hasLocal) },
                    onOpenSaveReview = { onOpenSaveReview(save.folderName) }
                )
            }
        }
        if (workspaceTab == null) item {
            OutlinedButton(
                onClick = { if (cloudSelected) onOpenSyncHistory() else viewModel.refresh(isUserRefresh = true) },
                modifier = Modifier.fillMaxWidth().testTag("cinderbox.saves.scan"), border = null) {
                Text(if (cloudSelected) "Sync history" else "Scan local saves", color = Dark.Ink)
            }
        }
        if (workspaceTab == null) item {
            OutlinedButton(onClick = onOpenAdvancedSaves, modifier = Modifier.fillMaxWidth(), border = null) {
                Text("Import & manage saves", color = Dark.Muted)
            }
        }
    }
}

@Composable
private fun SavePaneButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.selectable(selected = selected, role = Role.Tab, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(if (label.startsWith("Cloud")) Icons.Outlined.Cloud else Icons.Outlined.Save,
            label, tint = if (selected) Dark.Forest else Dark.Muted)
    }
}

@Composable
private fun SavesNotice(title: String, detail: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleSmall)
        Text(detail, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SavesEmptyCard(title: String, detail: String, buttonLabel: String? = null,
                           buttonAction: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.FolderOpen, null, tint = Dark.Muted, modifier = Modifier.size(32.dp))
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
        Text(detail, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        if (buttonLabel != null && buttonAction != null) TextButton(onClick = buttonAction) { Text(buttonLabel) }
    }
}

@Composable
private fun ApprovedSaveRow(save: SaveEntry, isCloud: Boolean, isSteamConnected: Boolean,
                            nativeCloud: Boolean = false, syncReady: Boolean = true,
                            onOpenSave: () -> Unit, onOpenBackups: () -> Unit,
                            onReviewSync: () -> Unit, onOpenSaveReview: () -> Unit) {
    val meta = if (isCloud) save.cloudMeta ?: save.localMeta else save.localMeta
    val farmName = meta?.farmName?.takeIf { it.isNotBlank() } ?: save.folderName
    val farmer = meta?.farmerName?.takeIf { it.isNotBlank() } ?: "Farmer details unavailable"
    val season = when (meta?.season) {
        0 -> "Spring"
        1 -> "Summer"
        2 -> "Fall"
        3 -> "Winter"
        else -> "Season unknown"
    }
    val canSync = isSteamConnected && syncReady && (save.hasCloud || (nativeCloud && save.hasLocal))
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().testTag("cinderbox.saves.farm-card").padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f).testTag("cinderbox.saves.review-detail").clickable(role = Role.Button, onClick = onOpenSaveReview),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Yard, null, modifier = Modifier.size(38.dp), tint = Dark.Forest)
            Column(Modifier.weight(1f)) {
                Text(farmName, color = Dark.Ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("$farmer · ${if (meta == null) "Metadata not available" else "Year ${meta.year}, $season ${meta.dayOfMonth}"}",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                if (nativeCloud) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (save.hasLocal) Icon(Icons.Outlined.Save, "Local listed", modifier = Modifier.size(16.dp), tint = Dark.Muted)
                    if (save.hasCloud) Icon(Icons.Outlined.Cloud, "Cloud listed, not verified", modifier = Modifier.size(16.dp), tint = Dark.Muted)
                }
            }
        }
        if (save.hasLocal && !canSync) IconButton(onClick = onOpenBackups) { Icon(Icons.Outlined.Backup, "Backups for $farmName") }
        if (canSync) IconButton(onClick = onReviewSync) { Icon(Icons.Outlined.Sync, "Sync $farmName") }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Options for $farmName") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Save details") }, onClick = { menu = false; onOpenSaveReview() })
                if (save.hasLocal) {
                    DropdownMenuItem(text = { Text("View farm") }, onClick = { menu = false; onOpenSave() })
                    DropdownMenuItem(text = { Text("Backups") }, onClick = { menu = false; onOpenBackups() })
                }
                if (canSync) DropdownMenuItem(text = { Text("Sync options") }, onClick = { menu = false; onReviewSync() })
            }
        }
    }
}
