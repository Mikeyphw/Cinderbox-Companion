package com.sdvsync.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdvsync.ui.components.CinderboxBrandTopBar
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.mods.ModArchivePreview
import com.sdvsync.mods.ModGroupMode
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.mods.ModUpdateInsight
import com.sdvsync.ui.viewmodels.ModFilter
import com.sdvsync.ui.viewmodels.ModSortOrder
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import org.koin.androidx.compose.koinViewModel

/** Offline-first primary Mods destination. Discover is a separate navigation action. */
private enum class ModsPane(val label: String) {
    INSTALLED("Installed"), UPDATES("Updates"), PROFILES("Profiles")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApprovedModsScreen(
    onOpenDiscover: () -> Unit,
    onOpenInstalledMod: (String) -> Unit,
    onOpenAdvancedMods: () -> Unit,
    onOpenQueue: () -> Unit = {},
    onOpenProfileDetail: (String) -> Unit = {},
    viewModel: ModManagerViewModel = koinViewModel(),
    onOpenOperationCenter: () -> Unit = {},
    workspaceTab: WorkspaceTab? = null,
    onOpenBackups: () -> Unit = onOpenAdvancedMods,
    onFixAccess: () -> Unit = onOpenAdvancedMods
) {
    val state by viewModel.state.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) {
        viewModel.setLocalInventoryVisible(true)
        onPauseOrDispose { viewModel.setLocalInventoryVisible(false) }
    }
    var legacyPane by rememberSaveable { mutableStateOf(ModsPane.INSTALLED) }
    val pane = when (workspaceTab) {
        WorkspaceTab.PROFILES -> ModsPane.PROFILES
        WorkspaceTab.UPDATES -> ModsPane.UPDATES
        WorkspaceTab.LIBRARY -> ModsPane.INSTALLED
        else -> legacyPane
    }
    var advancedLoadouts by rememberSaveable { mutableStateOf(false) }
    var initialProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var advancedUpdates by rememberSaveable { mutableStateOf(false) }
    var initialUpdateId by rememberSaveable { mutableStateOf<String?>(null) }
    if (advancedLoadouts && pane == ModsPane.PROFILES) {
        AdvancedLoadoutsDialog(viewModel, { advancedLoadouts = false }, onOpenAdvancedMods,
            embedded = workspaceTab != null, initialProfileId = initialProfileId)
        if (workspaceTab != null) return
    }
    if (advancedUpdates && pane == ModsPane.UPDATES) {
        AdvancedUpdatesDialog(viewModel, { advancedUpdates = false }, onOpenBackups,
            embedded = workspaceTab != null, initialUniqueId = initialUpdateId)
        if (workspaceTab != null) return
    }

    var reviewOpen by rememberSaveable { mutableStateOf(false) }
    var healthTab by rememberSaveable { mutableStateOf<Int?>(null) }
    var healthArchive by remember { mutableStateOf<ModArchivePreview?>(null) }
    var showOrganization by rememberSaveable { mutableStateOf(false) }
    var organizationSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var groupMenuExpanded by remember { mutableStateOf(false) }
    val importArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            reviewOpen = true
            viewModel.importFromUri(uri)
        }
    }
    if (pane == ModsPane.INSTALLED) {
        if (showOrganization) ModOrganizationDialog(viewModel, organizationSelection) { showOrganization = false }
        healthTab?.let { tab ->
            ModHealthDialog(viewModel, tab, healthArchive) { healthTab = null; healthArchive = null }
        }
        if (reviewOpen && !state.isImportingArchive && healthTab == null && !showOrganization &&
            (state.hasPendingReview || state.isPreparingReview)) {
            ModArchiveReviewDialog(
                state = state, matchesHead = state.pendingReceiptReady,
                onClose = { reviewOpen = false }, onRefresh = viewModel::refreshSafetyState,
                onInstall = { viewModel.confirmPendingReview(state, it) },
                onDiscard = { viewModel.discardPendingReview(state) },
                onMode = viewModel::chooseReplacementMode, onCategory = viewModel::chooseInstallCategory,
                onBatchPolicy = viewModel::chooseBatchPolicy,
                onHealth = { healthTab = 0 },
                onDependencies = { healthArchive = state.pendingPreview; healthTab = 2 }
            )
        }
        if (!showOrganization && !reviewOpen) state.bulkPreview?.let { preview ->
            ReviewedBulkDialog(preview, viewModel, state.gameStatusForBulk,
                state.isCheckingGameStatus, state.isApplyingBulkSelection)
        }
    }
    // Do not keep an empty review session open after a completed/discarded final archive.
    LaunchedEffect(state.hasPendingReview, state.isPreparingReview, state.isImportingArchive) {
        if (!state.hasPendingReview && !state.isPreparingReview && !state.isImportingArchive)
            reviewOpen = false
    }

    val localScroll = rememberLazyListState()
    val inventoryBusy = state.isLoading || state.isPreparingBulkPreview || state.isApplyingBulkSelection
    val installedMods = state.displayedMods
    val groupStart = remember(installedMods, state.groupMode) {
        if (state.groupMode == ModGroupMode.BY_AUTHOR)
            installedMods.groupBy { ModSelectionPolicy.section(it, state.groupMode) }
                .values.mapNotNull { it.firstOrNull()?.folderName }.toSet()
        else emptySet()
    }
    val duplicateIds = remember(state.installedMods) {
        state.installedMods.groupingBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .eachCount().filterValues { it > 1 }.keys
    }
    LazyColumn(state = localScroll, modifier = Modifier.fillMaxSize().background(Dark.Background)
        .testTag("cinderbox.screen.mods"),
        contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (workspaceTab == null)
            item { CinderboxBrandTopBar(subtitle = "YOUR MOD LIBRARY", onOpenOperationCenter = onOpenOperationCenter) }
        item {
            if (pane == ModsPane.INSTALLED) Text("My Mods", color = Dark.Ink, style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag("cbmod11.local.title").semantics { heading() })
            else Text(pane.label, color = Dark.Ink, style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() })
        }
        if (workspaceTab == null) item { ModsPaneSelector(pane) { legacyPane = it } }
        if (workspaceTab == null) item { ModQueueActivity(onOpenQueue) }
        when (pane) {
            ModsPane.INSTALLED -> {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = onOpenAdvancedMods, modifier = Modifier.weight(1f)
                            .testTag("cinderbox.mods.advanced")) { Text("Manage local mods") }
                        TextButton(onClick = onOpenDiscover, modifier = Modifier.weight(1f)
                            .testTag("cinderbox.mods.section.discover")) {
                            Text("Discover", modifier = Modifier.testTag("cinderbox.mods.discover"))
                        }
                    }
                }
                if (state.error == null && !state.isLoading) item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { importArchive.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                            enabled = !state.isImportingArchive && !state.isApplyingReview && !state.isPreparingReview &&
                                !state.isApplyingBulkSelection,
                            modifier = Modifier.weight(1f).testTag("cbwork04.library.import")) { Text("Import ZIP") }
                        OutlinedButton(onClick = {
                            organizationSelection = emptySet(); showOrganization = true
                        }, enabled = !state.isApplyingBulkSelection && !state.isApplyingReview,
                            modifier = Modifier.weight(1f).testTag("cbwork04.library.organize"), border = null) { Text("Organize") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { reviewOpen = true; viewModel.openPendingReview() },
                            enabled = !state.isImportingArchive && !state.isApplyingReview && !state.isApplyingBulkSelection,
                            modifier = Modifier.weight(1f).testTag("cbwork04.library.review"), border = null) { Text("Review archive") }
                        OutlinedButton(onClick = viewModel::loadInstalledMods, enabled = !inventoryBusy,
                            modifier = Modifier.weight(1f), border = null) { Text("Refresh mods") }
                    }
                    if (state.isImportingArchive) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Staging archive…", color = Dark.Muted)
                    }
                    state.importMessage?.let { message ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(message, color = Dark.Ink, modifier = Modifier.weight(1f))
                            TextButton(onClick = viewModel::clearImportMessage) { Text("Dismiss") }
                        }
                    }
                    state.profileMessage?.let { message ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(message, color = Dark.Ink, modifier = Modifier.weight(1f))
                            TextButton(onClick = viewModel::clearProfileMessage) { Text("Dismiss") }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ModsSummary("INSTALLED", if (state.isLoading) "…" else state.installedMods.size.toString(), Modifier.weight(1f))
                        ModsSummary("ENABLED", if (state.isLoading) "…" else state.installedMods.count { it.enabled }.toString(), Modifier.weight(1f))
                        ModsSummary("UPDATES", if (state.isLoading) "…" else state.updates.size.toString(), Modifier.weight(1f))
                    }
                    TextField(value = state.searchQuery, onValueChange = viewModel::setSearchQuery,
                        enabled = !state.isApplyingBulkSelection, singleLine = true, label = { Text("Search installed mods") },
                        modifier = Modifier.fillMaxWidth().testTag("cbmod11.local.search"), colors = com.sdvsync.ui.components.flatFieldColors())
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(ModSortOrder.NAME to "Name", ModSortOrder.AUTHOR to "Author", ModSortOrder.STATUS to "Status")
                            .forEach { (order, label) ->
                                ModsSmallChip(label, state.sortOrder == order) {
                                    if (!state.isApplyingBulkSelection) viewModel.setSortOrder(order)
                                }
                            }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(ModFilter.ALL to "All", ModFilter.ENABLED to "Enabled", ModFilter.DISABLED to "Disabled",
                            ModFilter.HAS_UPDATE to "Updates").forEach { (filter, label) ->
                            FilterChip(state.filter == filter, { viewModel.setFilter(filter) },
                                enabled = !state.isApplyingBulkSelection, label = { Text(label) }, border = null)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            TextButton(onClick = { groupMenuExpanded = true }, enabled = !state.isApplyingBulkSelection) {
                                Text("Group: ${state.groupMode.label}")
                            }
                            DropdownMenu(expanded = groupMenuExpanded, onDismissRequest = { groupMenuExpanded = false }) {
                                ModGroupMode.entries.forEach { mode ->
                                    DropdownMenuItem(text = { Text(mode.label) }, onClick = {
                                        viewModel.setGroupMode(mode); groupMenuExpanded = false
                                    })
                                }
                            }
                        }
                        TextButton(onClick = { viewModel.setSelectionMode(!state.selectionMode) },
                            enabled = !inventoryBusy && state.error == null,
                            modifier = Modifier.testTag("cbwork04.library.selection")) {
                            Text(if (state.selectionMode) "Exit selection" else "Select mods")
                        }
                    }
                    if (state.selectionMode) {
                        Text("${state.selectedModIds.size} selected · ${installedMods.size} visible",
                            color = Dark.Ink, style = MaterialTheme.typography.bodySmall)
                        if (state.isPreparingBulkPreview) LinearProgressIndicator(Modifier.fillMaxWidth())
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !inventoryBusy && installedMods.size in 1..ModSelectionPolicy.MAX_SELECTION,
                                onClick = viewModel::selectVisibleMods) { Text("Select visible") }
                            TextButton(enabled = !inventoryBusy, onClick = viewModel::clearModSelection) { Text("Clear") }
                            TextButton(enabled = !inventoryBusy && state.selectedModIds.isNotEmpty(),
                                onClick = { viewModel.previewSelectedMods(true) }) { Text("Enable selected") }
                            TextButton(enabled = !inventoryBusy && state.selectedModIds.isNotEmpty(),
                                onClick = { viewModel.previewSelectedMods(false) }) { Text("Disable selected") }
                            TextButton(enabled = !inventoryBusy && state.selectedModIds.isNotEmpty(), onClick = {
                                organizationSelection = state.selectedModIds.toSet(); showOrganization = true
                            }) { Text("Move selected") }
                        }
                    }
                    if (state.compatibilityIssues.isNotEmpty()) TextButton(onClick = { healthTab = 0 }) {
                        Text("${state.compatibilityIssues.size} compatibility findings · Inspect health")
                    }
                }
                when {
                    state.isLoading -> item { ModsPanel("Loading installed mods", "Reading local inventory.") }
                    state.error != null -> item {
                        ModsPanel("Mods could not be loaded", state.error.orEmpty()) {
                            com.sdvsync.ui.components.LocalFolderAccessPanel(
                                destination = com.sdvsync.local.LocalFolderReadPolicy.Destination.MODS,
                                onFixAccess = onFixAccess,
                                onRetryDirect = viewModel::loadInstalledMods,
                                showModPreview = true)
                            TextButton(onClick = { organizationSelection = emptySet(); showOrganization = true }) {
                                Text("Manage mods with configured provider")
                            }
                            TextButton(onClick = { healthTab = 0 }) { Text("Inspect mod health and recovery") }
                        }
                    }
                    state.installedMods.isEmpty() -> item { ModsPanel("No installed mods found", "Import a local ZIP or use Discover Mods.") {
                        com.sdvsync.ui.components.LocalFolderAccessPanel(
                            destination = com.sdvsync.local.LocalFolderReadPolicy.Destination.MODS,
                            onFixAccess = onFixAccess,
                            onRetryDirect = viewModel::loadInstalledMods, showModPreview = true)
                        TextButton(onClick = { organizationSelection = emptySet(); showOrganization = true }) {
                            Text("Manage mods with configured provider")
                        }
                    } }
                    installedMods.isEmpty() -> item { ModsPanel("No matching installed mods", "Change the search or filter.") }
                    else -> {
                        // Every selectable row comes from the same ViewModel projection as Select visible.
                        items(installedMods, key = { it.folderName }) { mod ->
                            val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
                            val duplicate = id in duplicateIds
                            val groupTitle = ModSelectionPolicy.section(mod, state.groupMode)
                            if (state.groupMode == ModGroupMode.BY_AUTHOR && mod.folderName in groupStart)
                                Text(groupTitle, color = Dark.Muted, style = MaterialTheme.typography.titleSmall)
                            Surface(color = Dark.Paper, shape = RoundedCornerShape(12.dp)) {
                                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (state.selectionMode) Checkbox(checked = id in state.selectedModIds, enabled = !inventoryBusy,
                                        onCheckedChange = { viewModel.toggleSelectedMod(mod.manifest.uniqueID) })
                                    Box(Modifier.weight(1f)) {
                                        ModsEntry(title = mod.manifest.name,
                                            detail = "${mod.manifest.author.ifBlank { "Unknown author" }} · ${mod.manifest.version}",
                                            status = if (duplicate) "Duplicate UniqueID — review Health" else if (mod.enabled) "Enabled" else "Disabled",
                                            onClick = {
                                                if (state.selectionMode) {
                                                    if (!inventoryBusy) viewModel.toggleSelectedMod(mod.manifest.uniqueID)
                                                } else if (duplicate) healthTab = 0
                                                else onOpenInstalledMod(mod.manifest.uniqueID)
                                            })
                                    }
                                }
                            }
                        }
                    }
                }

            }
            ModsPane.UPDATES -> {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { initialUpdateId = null; advancedUpdates = true }, modifier = Modifier.weight(1f)
                            .testTag("cbmod12.open-planner")) { Text("Plan updates") }
                        OutlinedButton(onClick = viewModel::checkForUpdates,
                            enabled = !state.isCheckingUpdates && !state.isLoading && state.installedMods.isNotEmpty(),
                            modifier = Modifier.weight(1f), border = null) { Text("Check update metadata") }
                    }
                    Text(ModUpdateInsight.freshness(state.lastUpdateCheckMs, System.currentTimeMillis()),
                        color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    if (state.isCheckingUpdates) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.updateError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = viewModel::toggleIgnoredUpdates) {
                        Text(if (state.showIgnoredUpdates) "Hide ignored versions" else "Show ignored versions (${state.ignoredUpdates.size})")
                    }
                }
                val shown = if (state.showIgnoredUpdates) state.updates + state.ignoredUpdates else state.updates
                if (state.isLoading) item { ModsPanel("Loading local inventory", "Update metadata is cached.") }
                else if (state.error != null) item { ModsPanel("Local inventory unavailable", "Refresh Library before planning updates.") {
                    TextButton(onClick = viewModel::loadInstalledMods) { Text("Retry") }
                } }
                else if (shown.isEmpty()) item { ModsPanel("No actionable updates listed", "Cached metadata is not proof that every mod is current.") }
                else items(shown.values.sortedBy { it.uniqueID.lowercase(java.util.Locale.ROOT) }, key = { it.uniqueID }) { update ->
                    val installed = state.installedMods.singleOrNull { it.manifest.uniqueID.equals(update.uniqueID, true) }
                    ModsEntry(title = installed?.manifest?.name ?: update.uniqueID,
                        detail = "${update.installedVersion} → ${update.latestVersion}",
                        status = if (state.ignoredUpdates.values.any { it.uniqueID == update.uniqueID }) "Ignored version" else "Review exact file",
                        onClick = { initialUpdateId = update.uniqueID; advancedUpdates = true })
                }
            }
            ModsPane.PROFILES -> {
                item {
                    Button(onClick = { initialProfileId = null; advancedLoadouts = true }, modifier = Modifier.fillMaxWidth()
                        .testTag("cbmod14.open-loadouts")) { Text("Manage profiles") }
                    Text("Create, compare, import or review a loadout without applying it automatically.",
                        color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                }
                if (state.profiles.isEmpty()) item { ModsPanel("No profiles saved", "Save the current enabled mods from Manage profiles.") }
                else items(state.profiles, key = { it.id }) { profile ->
                    ModsEntry(title = profile.name,
                        detail = "${profile.enabledModIds.size} selected mods${if (profile.isProtected) " · Protected" else ""}",
                        status = if (profile.name == state.activeProfileName) "Current" else "Saved",
                        onClick = {
                            if (workspaceTab == null) onOpenProfileDetail(profile.id)
                            else { initialProfileId = profile.id; advancedLoadouts = true }
                        })
                }
            }
        }
    }
}

@Composable
private fun ModsPaneSelector(selected: ModsPane, onSelect: (ModsPane) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Dark.Paper, RoundedCornerShape(14.dp))
        .padding(4.dp).testTag("cinderbox.mods.sections")) {
        ModsPane.entries.forEach { pane ->
            val isSelected = pane == selected
            Surface(color = if (isSelected) Dark.Mint else Dark.Paper,
                contentColor = if (isSelected) Dark.Forest else Dark.Muted,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .testTag("cinderbox.mods.section.${pane.name.lowercase(java.util.Locale.ROOT)}")
                    .selectable(selected = isSelected, role = Role.Tab) { onSelect(pane) }) {
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 2.dp)
                    .testTag(when (pane) {
                        ModsPane.INSTALLED -> "cinderbox.mods.installed"
                        ModsPane.UPDATES -> "cinderbox.mods.updates"
                        ModsPane.PROFILES -> "cinderbox.mods.profiles"
                    }), contentAlignment = Alignment.Center) {
                    Text(pane.label, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold))
                }
            }
        }
    }
}

