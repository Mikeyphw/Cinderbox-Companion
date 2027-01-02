package com.sdvsync.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.key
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
import com.sdvsync.ui.theme.CinderboxColors as Dark
import com.sdvsync.mods.ModArchivePreview
import com.sdvsync.mods.LocalSearchField
import com.sdvsync.mods.LocalFolderRow
import com.sdvsync.mods.ProfileWorkspacePolicy
import com.sdvsync.mods.ModGroupMode
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.mods.ModUpdateInsight
import com.sdvsync.ui.viewmodels.ModFilter
import com.sdvsync.mods.ModSortOrder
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
    onFixAccess: () -> Unit = onOpenAdvancedMods,
    onOpenNexusMod: (String) -> Unit = { onOpenDiscover() }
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
    if (advancedLoadouts) {
        AdvancedLoadoutsDialog(viewModel, { advancedLoadouts = false }, onOpenAdvancedMods,
            embedded = false, initialProfileId = initialProfileId)
    }
    if (advancedUpdates && pane == ModsPane.UPDATES) {
        AdvancedUpdatesDialog(viewModel, { advancedUpdates = false }, onOpenBackups,
            embedded = workspaceTab != null, initialUniqueId = initialUpdateId)
        if (workspaceTab != null) return
    }

    var reviewOpen by rememberSaveable { mutableStateOf(false) }
    var healthTab by rememberSaveable { mutableStateOf<Int?>(null) }
    var healthArchive by remember { mutableStateOf<ModArchivePreview?>(null) }
    var showOrganization by remember { mutableStateOf(false) }
    var organizationSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    var organizationWitness by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var organizationCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var organizationScope by rememberSaveable { mutableStateOf<String?>(null) }
    var actionMenu by remember { mutableStateOf(false) }
    var filtersOpen by remember { mutableStateOf(false) }
    var membershipRequest by remember { mutableStateOf<ProfileMembershipRequest?>(null) }
    var profileBusy by remember { mutableStateOf(false) }
    val importArchive = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.size > 1) viewModel.importPersistentArchives(uris) else if (uris.isNotEmpty()) viewModel.importFromUris(uris)
    }
    val importLibraryFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.importFromFolder(uri)
    }
    if (pane == ModsPane.INSTALLED) {
        LocalModActionDialog(state, viewModel)
        if (showOrganization) ModOrganizationDialog(viewModel, organizationSelection, organizationCategory, organizationScope, organizationWitness) { showOrganization = false; organizationCategory = null; organizationScope = null; organizationWitness = emptyMap() }
        healthTab?.let { tab ->
            ModHealthDialog(viewModel, tab, healthArchive) { healthTab = null; healthArchive = null }
        }
        if (reviewOpen && !state.isImportingArchive && healthTab == null && !showOrganization &&
            (state.hasPendingReview || state.isPreparingReview)) {
            ModArchiveReviewDialog(
                state = state, matchesHead = state.pendingReceiptReady,
                onClose = { reviewOpen = false }, onRefresh = viewModel::refreshSafetyState,
                onInstall = { reviewOpen = false; viewModel.confirmPendingReview(state, it) },
                onDiscard = { reviewOpen = false; viewModel.discardPendingReview(state) },
                onMode = viewModel::chooseReplacementMode, onCategory = viewModel::chooseInstallCategory,
                onBatchPolicy = viewModel::chooseBatchPolicy,
                onHealth = { healthTab = 0 },
                onDependencies = { healthArchive = state.pendingPreview; healthTab = 2 }
            )
        }

    }
    // Do not keep an empty review session open after a completed/discarded final archive.
    LaunchedEffect(state.hasPendingReview, state.isPreparingReview, state.isImportingArchive) {
        if (!state.hasPendingReview && !state.isPreparingReview && !state.isImportingArchive)
            reviewOpen = false
    }

    val inventoryBusy = state.rootOperationBusy || state.inventoryReconciling || state.isLoading || state.projectionPending || state.isPreparingBulkPreview || state.isApplyingBulkSelection || profileBusy || membershipRequest != null || state.profileRecoveryPending || state.profileTransitionActive || state.localModAction != null
    val toggleBlocked = state.inventoryReconciling || state.profileRecoveryPending || state.localModAction != null || state.isLoading ||
        state.isApplyingReview || state.isImportingArchive ||
        (!state.membershipApplying && inventoryBusy)
    val installedMods = state.folderProjection.visibleMods
    val duplicateIds = remember(state.installedMods) {
        state.installedMods.groupingBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .eachCount().filterValues { it > 1 }.keys
    }
    val localScroll = if (pane == ModsPane.INSTALLED)
        rememberLocalLibraryScroll(viewModel, state, "my-mods", duplicateIds, trailingItems = 0)
    else key(pane) { rememberLazyListState() }
    val presentationScope = state.folderScope
    val anyInstalled = state.installedMods.isNotEmpty()
    val updatesById = remember(state.updates) { state.updates.values.associateBy { ModSelectionPolicy.normalized(it.uniqueID) } }
    val hostNames = remember(state.installedMods) {
        state.installedMods.groupBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .mapValues { (_, mods) -> mods.singleOrNull()?.manifest?.name }
    }
    val issuesById = remember(state.compatibilityIssues) {
        state.compatibilityIssues.groupBy { it.uniqueId?.let(ModSelectionPolicy::normalized) }
    }
    Column(Modifier.fillMaxSize().background(Dark.Background).padding(horizontal = 14.dp)) {
    LocalProfileControls(viewModel, { initialProfileId = state.activeProfileId; advancedLoadouts = true },
        request = membershipRequest, onRequestConsumed = { membershipRequest = null }, onBusyChanged = { profileBusy = it })
    if (pane == ModsPane.INSTALLED) LocalSelectionBar(state, viewModel, toggleBlocked, state.projectionPending || state.folderScope == null) { ids, witness ->
        organizationSelection = ids; organizationWitness = witness; organizationScope = presentationScope
        organizationCategory = null; showOrganization = true
    }
    LazyColumn(state = localScroll, modifier = Modifier.weight(1f).fillMaxWidth().background(Dark.Background)
        .testTag("cinderbox.screen.mods"),
        contentPadding = PaddingValues(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (workspaceTab == null)
            item { CinderboxBrandTopBar(subtitle = "YOUR MOD LIBRARY", onOpenOperationCenter = onOpenOperationCenter) }
        item {
            if (pane == ModsPane.INSTALLED) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("My Mods", color = Dark.Ink, style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f).testTag("cbmod11.local.title").semantics { heading() })
                IconButton(onClick = onOpenDiscover, modifier = Modifier.testTag("cinderbox.mods.section.discover")) {
                    Icon(Icons.Outlined.Explore, "Discover", modifier = Modifier.testTag("cinderbox.mods.discover"))
                }
            }
            else Text(pane.label, color = Dark.Ink, style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() })
        }
        if (workspaceTab == null) item { ModsPaneSelector(pane) { legacyPane = it } }
        if (workspaceTab == null) item { ModQueueActivity(onOpenQueue) }
        when (pane) {
            ModsPane.INSTALLED -> {
                if (state.error == null && (!state.isLoading || state.installedMods.isNotEmpty())) item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextField(value = state.searchQuery, onValueChange = viewModel::setSearchQuery,
                            enabled = !state.isLoading && (!profileBusy || state.membershipApplying), singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) }, placeholder = { Text("Search installed mods") },
                            modifier = Modifier.weight(1f).testTag("cbmod11.local.search"), colors = com.sdvsync.ui.components.flatFieldColors())
                        IconButton(onClick = { filtersOpen = true }, enabled = !profileBusy || state.membershipApplying) { Icon(Icons.Outlined.FilterList, "Search, filters and sort", tint = if (state.filter != ModFilter.ALL || state.updatableOnly || state.groupMode != ModGroupMode.ALL || state.sortOrder != ModSortOrder.NAME || state.sortReversed || state.groupBySort) Dark.Forest else Dark.Ink) }
                        Box {
                            IconButton(onClick = { actionMenu = true }) { Icon(Icons.Outlined.MoreVert, "Mod actions") }
                            DropdownMenu(expanded = actionMenu, onDismissRequest = { actionMenu = false }) {
                                DropdownMenuItem(text = { Text("Import archives / batch ZIPs") }, onClick = {
                                    actionMenu = false; importArchive.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/x-7z-compressed", "application/vnd.rar", "application/x-rar-compressed", "application/octet-stream"))
                                }, enabled = !inventoryBusy && !state.isImportingArchive && !state.isApplyingReview && !state.isPreparingReview,
                                    modifier = Modifier.testTag("cbwork04.library.import"))
                                DropdownMenuItem(text = { Text("Import downloaded library folder") }, onClick = {
                                    actionMenu = false; importLibraryFolder.launch(null)
                                }, enabled = !inventoryBusy && !state.isImportingArchive && !state.isApplyingReview)
                                DropdownMenuItem(text = { Text(if (state.pendingSource == "local") "Review pending archive" else "Install pending archive") }, onClick = {
                                    actionMenu = false
                                    if (state.pendingSource == "local") { reviewOpen = true; viewModel.openPendingReview() }
                                    else viewModel.installPendingArchive()
                                },
                                    enabled = !inventoryBusy && state.hasPendingReview && !state.isApplyingReview && !state.isPreparingReview, modifier = Modifier.testTag("cbwork04.library.review"))
                                if (state.hasPendingReview && !state.isPreparingReview && !state.isApplyingReview && !state.canInstallReviewed)
                                    DropdownMenuItem(text = { Text("Resolve archive issue") }, onClick = { actionMenu = false; reviewOpen = true; viewModel.openPendingReview() })
                                DropdownMenuItem(text = { Text("Organize") }, onClick = { actionMenu = false; organizationSelection = emptySet(); organizationScope = state.folderScope; showOrganization = true },
                                    enabled = !inventoryBusy, modifier = Modifier.testTag("cbwork04.library.organize"))
                                DropdownMenuItem(text = { Text("Refresh mods") }, onClick = { actionMenu = false; viewModel.loadInstalledMods() }, enabled = !inventoryBusy)
                                DropdownMenuItem(text = { Text("Rebuild inventory index") }, onClick = {
                                    actionMenu = false; viewModel.rebuildLocalInventory()
                                }, enabled = !inventoryBusy)
                                DropdownMenuItem(text = { Text("Enable visible mods") }, enabled = !inventoryBusy && installedMods.isNotEmpty(),
                                    onClick = { actionMenu = false; membershipRequest = ProfileMembershipRequest(installedMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filter(com.sdvsync.mods.AdvancedLoadoutPolicy::validId).toSet(), true) })
                                DropdownMenuItem(text = { Text("Disable visible mods") }, enabled = !inventoryBusy && installedMods.isNotEmpty(),
                                    onClick = { actionMenu = false; membershipRequest = ProfileMembershipRequest(installedMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filter(com.sdvsync.mods.AdvancedLoadoutPolicy::validId).toSet(), false) })
                                DropdownMenuItem(text = { Text("Enable all installed mods") }, enabled = !inventoryBusy && state.installedMods.isNotEmpty(),
                                    onClick = { actionMenu = false; membershipRequest = ProfileMembershipRequest(state.installedMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filter(com.sdvsync.mods.AdvancedLoadoutPolicy::validId).toSet(), true) })
                                DropdownMenuItem(text = { Text("Disable all installed mods") }, enabled = !inventoryBusy && state.installedMods.isNotEmpty(),
                                    onClick = { actionMenu = false; membershipRequest = ProfileMembershipRequest(state.installedMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filter(com.sdvsync.mods.AdvancedLoadoutPolicy::validId).toSet(), false) })
                                DropdownMenuItem(text = { Text(if (state.selectionMode) "Exit selection" else "Select mods") },
                                    onClick = { actionMenu = false; viewModel.setSelectionMode(!state.selectionMode) }, enabled = !inventoryBusy,
                                    modifier = Modifier.testTag("cbwork04.library.selection"))
                                DropdownMenuItem(text = { Text("Advanced tools") }, onClick = { actionMenu = false; onOpenAdvancedMods() },
                                    modifier = Modifier.testTag("cinderbox.mods.advanced"))
                            }
                        }
                    }
                    LocalFolderControls(state, viewModel)
                    Text("Close Stardew Valley before changing enabled mods.", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled = !inventoryBusy, onClick = { viewModel.setSelectionMode(!state.selectionMode) },
                            modifier = Modifier.testTag("localmods.selection")) { Text(if (state.selectionMode) "Done selecting" else "Select mods") }
                        TextButton(enabled = !inventoryBusy && state.installedMods.any { !it.enabled },
                            onClick = { membershipRequest = ProfileMembershipRequest(state.installedMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filter(com.sdvsync.mods.AdvancedLoadoutPolicy::validId).toSet(), true) },
                            modifier = Modifier.testTag("localmods.enableAll")) { Text("Enable all") }
                        TextButton(enabled = !inventoryBusy && state.installedMods.any { it.enabled },
                            onClick = { membershipRequest = ProfileMembershipRequest(state.installedMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filter(com.sdvsync.mods.AdvancedLoadoutPolicy::validId).toSet(), false) },
                            modifier = Modifier.testTag("localmods.disableAll")) { Text("Disable all") }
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
                    if (state.isLoading && state.installedMods.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("${installedMods.size} shown · ${state.installedMods.count { it.enabled }} enabled · ${state.updates.size} updates",
                        color = Dark.Muted, style = MaterialTheme.typography.bodySmall)

                    if (state.compatibilityIssues.isNotEmpty()) TextButton(onClick = { healthTab = 0 }) {
                        Text("${state.compatibilityIssues.size} compatibility findings · Inspect health")
                    }
                }
                when {
                    state.isLoading && state.installedMods.isEmpty() && state.physicalCategories.isEmpty() -> item { ModsPanel("Loading installed mods", "Reading local inventory.") }
                    state.error != null -> item {
                        ModsPanel("Mods could not be loaded", state.error.orEmpty()) {
                            com.sdvsync.ui.components.LocalFolderAccessPanel(
                                destination = com.sdvsync.local.LocalFolderReadPolicy.Destination.MODS,
                                onFixAccess = onFixAccess,
                                onRetryDirect = viewModel::loadInstalledMods,
                                showModPreview = true)
                            TextButton(onClick = { organizationSelection = emptySet(); organizationScope = state.folderScope; showOrganization = true }) {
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
                        TextButton(onClick = { organizationSelection = emptySet(); organizationScope = state.folderScope; showOrganization = true }) {
                            Text("Manage mods with configured provider")
                        }
                    } }
                    state.projectionPending && installedMods.isEmpty() -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    state.folderProjection.rows.isEmpty() -> item { ModsPanel("No matching installed mods", "Change the search or filter.") }
                    else -> {
                        // One lazy projection for groups and mod rows; Select visible uses its expanded leaves.
                        items(state.folderProjection.rows, key = { localFolderRowKey(it, duplicateIds) },
                            contentType = { if (it is LocalFolderRow.Header) "group" else "mod" }) { row ->
                            when (row) {
                                is LocalFolderRow.Header -> LocalFolderHeader(row.group, state, viewModel, toggleBlocked, inventoryBusy) { path, ids ->
                                    organizationCategory = path; organizationSelection = ids; organizationScope = state.folderScope; showOrganization = true
                                }
                                is LocalFolderRow.Mod -> {
                                    val mod = row.mod
                                    Column(Modifier.padding(start = (row.depth.coerceAtMost(6) * 12).dp)) {
                                        val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
                                        val duplicate = id in duplicateIds
                                        val key = localModRowKey(mod, id in duplicateIds)
                                        val update = updatesById[id]?.takeIf { it.installedVersion == mod.manifest.version }
                                        val expanded = key in state.expandedLocalRows
                                        LocalModInlineRow(mod, localModRowPresentation(mod, state, id in duplicateIds, update, expanded, inventoryBusy, anyInstalled), issuesById[id].orEmpty(),
                                            update,
                                            duplicate, expanded, inventoryBusy,
                                            onExpand = { viewModel.toggleLocalRowExpansion(key, presentationScope) },
                                            onSelect = { viewModel.toggleSelectedMod(mod.manifest.uniqueID, com.sdvsync.mods.LocalSelectionIdentity.witness(mod), presentationScope) },
                                            onLongSelect = { viewModel.startModSelection(mod.manifest.uniqueID, com.sdvsync.mods.LocalSelectionIdentity.witness(mod), presentationScope) },
                                            onToggle = { enabled -> viewModel.changeRowWorkspaceMembership(mod, enabled, presentationScope) },
                                            toggleBusy = toggleBlocked,
                                            onOpenNexus = onOpenNexusMod,
                                            onCheckUpdates = viewModel::checkForUpdates,
                                            onBackup = { viewModel.reviewLocalModAction(mod, true) },
                                            onRemove = { viewModel.reviewLocalModAction(mod, false) },
                                            onAdvanced = { onOpenInstalledMod(mod.manifest.uniqueID) },
                                            contentPackHostName = mod.manifest.contentPackFor?.uniqueID?.let { hostNames[ModSelectionPolicy.normalized(it)] })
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
    if (filtersOpen) AlertDialog(onDismissRequest = { filtersOpen = false },
        title = { Text("Filter & sort") },
        text = { Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            LocalModSortControls(state, viewModel)
            Text("Search in", style = MaterialTheme.typography.titleSmall)
            LocalSearchField.entries.forEach { field ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(field in state.searchFields, { checked ->
                        viewModel.setSearchFields(if (checked) state.searchFields + field else state.searchFields - field)
                    })
                    Text(field.title)
                }
            }
            Text("Show", style = MaterialTheme.typography.titleSmall)
            listOf(ModFilter.ALL to "All mods", ModFilter.HAS_CONFIG to "With configs",
                ModFilter.ENABLED to "Enabled", ModFilter.DISABLED to "Disabled").forEach { (filter, title) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(state.filter == filter, { viewModel.setFilter(filter) }); Text(title)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.updatableOnly, viewModel::setUpdatableOnly); Text("Only mods with updates")
            }
            Text("Type / attention", style = MaterialTheme.typography.titleSmall)
            ModGroupMode.entries.filterNot { it == ModGroupMode.BY_AUTHOR }.forEach { mode ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(state.groupMode == mode, { viewModel.setGroupMode(mode) }); Text(mode.label)
                }
            }
        } },
        confirmButton = { TextButton(onClick = { filtersOpen = false }) { Text("Done") } })
}

@Composable
private fun ModsPaneSelector(selected: ModsPane, onSelect: (ModsPane) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("cinderbox.mods.sections")) {
        ModsPane.entries.forEach { pane ->
            val isSelected = pane == selected
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .testTag("cinderbox.mods.section.${pane.name.lowercase(java.util.Locale.ROOT)}")
                .selectable(selected = isSelected, role = Role.Tab) { onSelect(pane) },
                contentAlignment = Alignment.Center) {
                Icon(when (pane) {
                    ModsPane.INSTALLED -> Icons.Outlined.Extension
                    ModsPane.UPDATES -> Icons.Outlined.SystemUpdate
                    ModsPane.PROFILES -> Icons.Outlined.Layers
                }, pane.label, tint = if (isSelected) Dark.Forest else Dark.Muted,
                    modifier = Modifier.testTag(when (pane) {
                        ModsPane.INSTALLED -> "cinderbox.mods.installed"
                        ModsPane.UPDATES -> "cinderbox.mods.updates"
                        ModsPane.PROFILES -> "cinderbox.mods.profiles"
                    }))
            }
        }
    }
}
