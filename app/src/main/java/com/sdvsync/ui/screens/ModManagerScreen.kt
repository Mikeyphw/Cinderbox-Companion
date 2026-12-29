package com.sdvsync.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.sdvsync.mods.ModSelectionPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.sdvsync.R
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.mods.ModGroupMode
import com.sdvsync.mods.ModSnapshot
import com.sdvsync.mods.ModArchivePreview
import com.sdvsync.ui.components.EmptyState
import com.sdvsync.ui.components.FolderData
import com.sdvsync.ui.components.PixelIconButton
import com.sdvsync.ui.components.PixelLoadingSpinner
import com.sdvsync.ui.components.RefreshData
import com.sdvsync.ui.components.SearchData
import com.sdvsync.ui.components.StardewButton
import com.sdvsync.ui.components.StardewButtonVariant
import com.sdvsync.ui.components.StardewCard
import com.sdvsync.ui.components.StardewDialog
import com.sdvsync.ui.components.StardewOutlinedButton
import com.sdvsync.ui.components.StardewTopAppBar
import com.sdvsync.ui.components.R45SectionIntro
import com.sdvsync.ui.components.R46ErrorPanel
import com.sdvsync.ui.components.R45AreaGuide
import com.sdvsync.ui.components.R44BStatePanel
import com.sdvsync.ui.policy.R44BStateKind
import com.sdvsync.ui.policy.R45GuideArea
import com.sdvsync.ui.theme.SdvSyncThemeExtras
import com.sdvsync.ui.policy.R46UiErrorArea
import com.sdvsync.ui.components.UpdateBanner
import com.sdvsync.ui.components.M25UpdateStatusSummary
import com.sdvsync.ui.components.pixelBorder
import com.sdvsync.ui.viewmodels.ModFilter
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import org.koin.androidx.compose.koinViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModManagerScreen(
    onBrowseClick: () -> Unit = {},
    onModClick: (String) -> Unit = {},
    viewModel: ModManagerViewModel = koinViewModel(),
    onBack: () -> Unit = {},
    onOpenNexusMod: (String) -> Unit = { onBrowseClick() }
) {
    val state by viewModel.state.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) {
        viewModel.setLocalInventoryVisible(true)
        viewModel.refreshSafetyState()
        onPauseOrDispose { viewModel.setLocalInventoryVisible(false) }
    }
    var expandedModKey by rememberSaveable { mutableStateOf<String?>(null) }
    var membershipRequest by remember { mutableStateOf<ProfileMembershipRequest?>(null) }
    var membershipBusy by remember { mutableStateOf(false) }
    val membershipBlocked = state.isApplyingBulkSelection || state.projectionPending || state.profileRecoveryPending || state.profileTransitionActive || membershipBusy || membershipRequest != null || state.localModAction != null || state.isLoading
    val duplicateIds = remember(state.installedMods) {
        state.installedMods.groupingBy { com.sdvsync.mods.ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .eachCount().filterValues { it > 1 }.keys
    }
    val updatesById = remember(state.updates) { state.updates.values.associateBy { ModSelectionPolicy.normalized(it.uniqueID) } }
    val hostNames = remember(state.installedMods) {
        state.installedMods.groupBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .mapValues { (_, mods) -> mods.singleOrNull()?.manifest?.name }
    }
    val issuesById = remember(state.compatibilityIssues) {
        state.compatibilityIssues.groupBy { it.uniqueId?.let(ModSelectionPolicy::normalized) }
    }
    LocalModActionDialog(state, viewModel)
    val context = LocalContext.current

    // File picker for zip import
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importFromUri(uri)
        }
    }

    // Show import result toast
    LaunchedEffect(state.importMessage) {
        state.importMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            viewModel.clearImportMessage()
        }
    }

    // Show profile message toast
    LaunchedEffect(state.profileMessage) {
        state.profileMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearProfileMessage()
        }
    }

    // M25: SAF metadata exchange; no automatic installation or profile application.
    var profileForExport by remember { mutableStateOf<ModProfile?>(null) }
    val exportProfile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val selected = profileForExport
        if (uri != null && selected != null) viewModel.exportPortableProfile(selected, uri)
        profileForExport = null
    }
    val importProfile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.previewPortableImport(uri)
    }
    var profileForNotes by remember { mutableStateOf<ModProfile?>(null) }

    // Profile dialogs state
    var showSaveProfileDialog by remember { mutableStateOf(false) }
    var showApplyProfileConfirm by remember { mutableStateOf<ModProfile?>(null) }
    var showDeleteProfileConfirm by remember { mutableStateOf<String?>(null) }
    var restoreConfirm by remember { mutableStateOf<ModSnapshot?>(null) }
    var showSnapshots by remember { mutableStateOf(false) }
    var groupMenuExpanded by remember { mutableStateOf(false) }

    var showOrganization by remember { mutableStateOf(false) }
    var organizationSelection by remember { mutableStateOf<Set<String>>(emptySet()) }
    if (showOrganization) ModOrganizationDialog(viewModel, organizationSelection) { showOrganization = false }
    var showHealth by remember { mutableStateOf(false) }
    var healthArchive by remember { mutableStateOf<ModArchivePreview?>(null) }
    if (showHealth) ModHealthDialog(viewModel, if (healthArchive == null) 0 else 2, healthArchive) {
        showHealth = false; healthArchive = null
    }

    var dismissedReview by remember { mutableStateOf<String?>(null) }
    val reviewKey = "${state.pendingJobId}:${state.pendingDigest}"
    LaunchedEffect(state.hasPendingReview) { if (!state.hasPendingReview) dismissedReview = null }
    if (state.hasPendingReview && dismissedReview != reviewKey && !showHealth && !showOrganization) {
        ModArchiveReviewDialog(
            state = state, matchesHead = state.pendingReceiptReady,
            onClose = { dismissedReview = reviewKey }, onRefresh = { viewModel.refreshSafetyState() },
            onInstall = { viewModel.confirmPendingReview(state, it) }, onDiscard = { viewModel.discardPendingReview(state) },
            onMode = viewModel::chooseReplacementMode, onCategory = viewModel::chooseInstallCategory,
            onBatchPolicy = viewModel::chooseBatchPolicy,
            onHealth = { showHealth = true },
            onDependencies = { healthArchive = state.pendingPreview; showHealth = true }
        )
    }
    if (showSnapshots) {
        AlertDialog(onDismissRequest = { showSnapshots = false },
            title = { Text("Retained mod snapshots") }, text = {
                Column {
                    if (state.snapshots.isEmpty()) Text("No retained mod snapshots")
                    state.snapshots.take(15).forEach { snapshot ->
                        TextButton(onClick = { showSnapshots = false; restoreConfirm = snapshot }) {
                            Text("Restore ${snapshot.folder} (${snapshot.id.take(8)})")
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { showSnapshots = false }) { Text("Close") } })
    }
    restoreConfirm?.let { snapshot ->
        ReviewedModSnapshotDialog(viewModel, snapshot, onClose = { restoreConfirm = null },
            onConfirm = { review, stopped ->
                viewModel.restoreRetainedSnapshot(review, stopped)
                restoreConfirm = null
            })
    }

    // CB-MOD10: same exact byte witness, now explicitly reviewed for production.
    state.bulkPreview?.takeIf { !showOrganization }?.let { preview ->
        ReviewedBulkDialog(preview, viewModel, state.gameStatusForBulk, state.isCheckingGameStatus, state.isApplyingBulkSelection)
    }

    Scaffold(
        modifier = Modifier.testTag("cinderbox.screen.advanced-mods"),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (state.hasPendingReview && dismissedReview == reviewKey) {
                Surface(Modifier.fillMaxWidth()) {
                    TextButton(onClick = { dismissedReview = null; viewModel.refreshSafetyState() },
                        modifier = Modifier.navigationBarsPadding()) { Text("Open pending archive review") }
                }
            }
        },
        topBar = {
            Column {
            CinderboxAdvancedModsHeader(
                onBack = onBack,
                onBackups = { viewModel.refreshSafetyState(); showSnapshots = true },
                onUpdates = { viewModel.checkForUpdates() },
                onBrowse = onBrowseClick,
                onImport = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                onHealth = { showHealth = true },
                onOrganize = { organizationSelection = emptySet(); showOrganization = true }
            )
            LocalProfileControls(viewModel, onAdvanced = {}, request = membershipRequest,
                onRequestConsumed = { membershipRequest = null }, onBusyChanged = { membershipBusy = it }, showSelector = false)
            if (state.projectionPending) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = false,
            onRefresh = { viewModel.loadInstalledMods() },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (SdvSyncThemeExtras.isEarthy) {
                            R44BStatePanel(
                                kind = R44BStateKind.LOADING,
                                title = "Loading installed mods",
                                description = "Reading the current mod inventory. No mod changes were requested."
                            )
                        } else {
                            PixelLoadingSpinner(modifier = Modifier.align(Alignment.Center))
                        }
                    }
                }

                state.error != null -> {
                    Box(modifier = Modifier.fillMaxSize().padding(16.dp),
                        contentAlignment = Alignment.Center) {
                        R46ErrorPanel(
                            area = R46UiErrorArea.MODS,
                            onRetry = { viewModel.loadInstalledMods() }
                        )
                    }
                }

                state.installedMods.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CinderboxAdvancedModsEmpty(
                            onBrowse = onBrowseClick,
                            onImportZip = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) },
                            onImportProfile = { importProfile.launch(arrayOf("application/json", "text/plain")) }
                        )
                            if (state.profiles.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                ProfileSection(
                                    profiles = state.profiles,
                                    activeProfileName = state.activeProfileName,
                                    isApplying = state.isApplyingProfile,
                                    onSaveCurrent = { showSaveProfileDialog = true },
                                    onApply = { showApplyProfileConfirm = it },
                                    onDelete = { showDeleteProfileConfirm = it },
                                    onImport = { importProfile.launch(arrayOf("application/json", "text/plain")) },
                                    onExport = { profile ->
                                        profileForExport = profile
                                        val safe = profile.name.replace(Regex("[^A-Za-z0-9_-]"), "_")
                                        exportProfile.launch("cinderbox-" + safe + ".json")
                                    },
                                    onNote = { profileForNotes = it }
                                )
                            }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            R45SectionIntro(
                                "Mods",
                                "Review installed mods, profiles and compatibility before making changes."
                            )
                        }
                        item {
                            R45AreaGuide(R45GuideArea.MODS)
                        }
                        // M7: local manifest checks; never silently enable dependencies.
                        if (state.compatibilityIssues.isNotEmpty()) {
                            item {
                                StardewCard {
                                    Column(Modifier.padding(12.dp)) {
                                        Text("Mod compatibility audit", style = MaterialTheme.typography.titleMedium)
                                        state.compatibilityIssues.take(8).forEach { issue ->
                                            Text("${if (issue.blocking) "Action needed" else "Check"}: ${issue.mod} — ${issue.message}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (issue.blocking) MaterialTheme.colorScheme.error
                                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                            }
                        }

                        // Profiles section
                        if (state.profiles.isNotEmpty() || state.installedMods.isNotEmpty()) {
                            item {
                                ProfileSection(
                                    profiles = state.profiles,
                                    activeProfileName = state.activeProfileName,
                                    isApplying = state.isApplyingProfile,
                                    onSaveCurrent = { showSaveProfileDialog = true },
                                    onApply = { showApplyProfileConfirm = it },
                                    onDelete = { showDeleteProfileConfirm = it },
                                    onImport = { importProfile.launch(arrayOf("application/json", "text/plain")) },
                                    onExport = { profile ->
                                        profileForExport = profile
                                        val safe = profile.name.replace(Regex("[^A-Za-z0-9_-]"), "_")
                                        exportProfile.launch("cinderbox-" + safe + ".json")
                                    },
                                    onNote = { profileForNotes = it }
                                )
                            }
                        }

                        // Search bar
                        item {
                            OutlinedTextField(
                                value = state.searchQuery,
                                onValueChange = { viewModel.setSearchQuery(it) },
                                placeholder = { Text(stringResource(R.string.mods_search_installed_hint)) },
                                singleLine = true,
                                shape = RectangleShape,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // M25-03: compact grouping and explicit visible-only selection.
                        item {
                            Row(Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box {
                                    TextButton(onClick = { groupMenuExpanded = true }) {
                                        Text("Group mods: ${state.groupMode.label}")
                                    }
                                    DropdownMenu(expanded = groupMenuExpanded,
                                        onDismissRequest = { groupMenuExpanded = false }) {
                                        ModGroupMode.entries.filterNot { it == ModGroupMode.BY_AUTHOR }.forEach { mode ->
                                            DropdownMenuItem(text = { Text(mode.label) },
                                                onClick = {
                                                    viewModel.setGroupMode(mode)
                                                    groupMenuExpanded = false
                                                })
                                        }
                                    }
                                }
                                TextButton(onClick = { viewModel.setSelectionMode(!state.selectionMode) }) {
                                    Text(if (state.selectionMode) "Exit selection" else "Select mods")
                                }
                            }
                            if (state.selectionMode) {
                                Text("${state.selectedModIds.size} selected · ${state.displayedMods.size} visible",
                                    style = MaterialTheme.typography.bodySmall)
                                if (state.isPreparingBulkPreview) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    Text("Verifying mod folders…", style = MaterialTheme.typography.bodySmall)
                                }
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { viewModel.selectVisibleMods() },
                                        enabled = !membershipBlocked && state.displayedMods.size <= com.sdvsync.mods.ModSelectionPolicy.MAX_SELECTION) { Text("Select visible") }
                                    TextButton(onClick = { viewModel.clearModSelection() }) {
                                        Text("Clear selection")
                                    }
                                    TextButton(onClick = { viewModel.changeWorkspaceMembership(state.selectedModIds, true) },
                                        enabled = state.selectedModIds.isNotEmpty() && !membershipBlocked) {
                                        Text("Enable selected")
                                    }
                                    TextButton(onClick = { organizationSelection = state.selectedModIds; showOrganization = true },
                                        enabled = state.selectedModIds.isNotEmpty() && !membershipBlocked) {
                                        Text("Move selected")
                                    }
                                    TextButton(onClick = { viewModel.changeWorkspaceMembership(state.selectedModIds, false) },
                                        enabled = state.selectedModIds.isNotEmpty() && !membershipBlocked) {
                                        Text("Disable selected")
                                    }
                                }
                            }
                        }

                        // Filter chips
                        item {
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                val filterChipColors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                FilterChip(
                                    selected = state.filter == ModFilter.ALL,
                                    onClick = { viewModel.setFilter(ModFilter.ALL) },
                                    label = { Text(stringResource(R.string.mods_filter_all)) },
                                    colors = filterChipColors, border = null
                                )
                                FilterChip(
                                    selected = state.filter == ModFilter.ENABLED,
                                    onClick = { viewModel.setFilter(ModFilter.ENABLED) },
                                    label = { Text(stringResource(R.string.mods_filter_enabled)) },
                                    colors = filterChipColors, border = null
                                )
                                FilterChip(
                                    selected = state.filter == ModFilter.DISABLED,
                                    onClick = { viewModel.setFilter(ModFilter.DISABLED) },
                                    label = { Text(stringResource(R.string.mods_filter_disabled)) },
                                    colors = filterChipColors, border = null
                                )
                                if (state.updates.isNotEmpty()) {
                                    FilterChip(
                                        selected = state.filter == ModFilter.HAS_UPDATE,
                                        onClick = { viewModel.setFilter(ModFilter.HAS_UPDATE) },
                                        label = { Text(stringResource(R.string.mods_filter_has_update)) },
                                        colors = filterChipColors, border = null
                                    )
                                }
                            }
                        }

                        item { LocalModSortControls(state, viewModel) }

                        // Update checking indicator
                        if (state.isCheckingUpdates) {
                            item {
                                StardewCard {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Text(
                                            stringResource(R.string.mods_checking_updates),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        // Source-bound, read-only per-mod update status and freshness.
                        if (state.installedMods.isNotEmpty()) {
                            item {
                                M25UpdateStatusSummary(
                                    installed = state.installedMods,
                                    observations = state.updateObservations,
                                    checkedAtMs = state.lastUpdateCheckMs,
                                    refreshFailed = state.updateError != null
                                )
                            }
                        }

                        // Update banner
                        val updateCount = state.updates.size
                        if (updateCount > 0 && state.filter != ModFilter.HAS_UPDATE) {
                            item {
                                UpdateBanner(
                                    updateCount = updateCount,
                                    onClick = { viewModel.setFilter(ModFilter.HAS_UPDATE) }
                                )
                            }
                        }

                        // M25-02 R1: actionable updates and reversible exact-version ignores.
                        // This is metadata UI; no download or mod installation occurs here.
                        if (state.ignoredUpdates.isNotEmpty()) {
                            item {
                                TextButton(onClick = { viewModel.toggleIgnoredUpdates() }) {
                                    Text(if (state.showIgnoredUpdates)
                                        "Hide ignored updates" else
                                        "Show ignored updates (${state.ignoredUpdates.size})")
                                }
                            }
                        }
                        if (state.updateError != null) {
                            item {
                                Text(state.updateError!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        val visibleUpdates = (state.updates.values +
                            if (state.showIgnoredUpdates) state.ignoredUpdates.values else emptyList())
                            .sortedBy { it.uniqueID.lowercase(java.util.Locale.ROOT) }
                        itemsIndexed(visibleUpdates, key = { _, update ->
                            "update:" + update.uniqueID.lowercase(java.util.Locale.ROOT)
                        }) { _, update ->
                            val ignored = state.ignoredUpdates.values.any {
                                it.uniqueID.equals(update.uniqueID, ignoreCase = true)
                            }
                            StardewCard(modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(update.uniqueID, style = MaterialTheme.typography.titleSmall)
                                    Text("${update.installedVersion} → ${update.latestVersion}",
                                        style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = {
                                        if (ignored) viewModel.unignoreUpdate(update.uniqueID)
                                        else viewModel.ignoreUpdate(update.uniqueID)
                                    }) {
                                        Text(if (ignored) "Stop ignoring this version" else
                                            "Ignore this version")
                                    }
                                }
                            }
                        }

                        if (state.displayedMods.isEmpty()) {
                            item {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 32.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        stringResource(R.string.mods_no_matching),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        itemsIndexed(state.displayedMods, key = { _, mod -> localModRowKey(mod, ModSelectionPolicy.normalized(mod.manifest.uniqueID) in duplicateIds) }) { _, mod ->
                            Column {
                                state.sectionStarts[mod.folderName]?.let { title ->
                                    Text(title, style = MaterialTheme.typography.titleSmall)
                                }
                                val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
                                val key = localModRowKey(mod, id in duplicateIds)
                                LocalModInlineRow(mod, state, issuesById[id].orEmpty(),
                                    updatesById[id]?.takeIf { it.installedVersion == mod.manifest.version },
                                    id in duplicateIds, expandedModKey == key, membershipBlocked,
                                    onExpand = { expandedModKey = if (expandedModKey == key) null else key },
                                    onSelect = { viewModel.toggleSelectedMod(mod.manifest.uniqueID) },
                                onLongSelect = { viewModel.startModSelection(mod.manifest.uniqueID) },
                                    onToggle = { enabled -> membershipRequest = ProfileMembershipRequest(setOf(id), enabled) },
                                    onOpenNexus = onOpenNexusMod,
                                    onCheckUpdates = viewModel::checkForUpdates,
                                    onBackup = { viewModel.reviewLocalModAction(mod, true) },
                                    onRemove = { viewModel.reviewLocalModAction(mod, false) },
                                    onAdvanced = { onModClick(mod.manifest.uniqueID) },
                                    contentPackHostName = mod.manifest.contentPackFor?.uniqueID?.let { hostNames[ModSelectionPolicy.normalized(it)] })

                            }
                        }

                        // Browse mods button at bottom
                        item {
                            Spacer(Modifier.height(8.dp))
                            StardewButton(
                                onClick = onBrowseClick,
                                variant = StardewButtonVariant.Gold,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.mods_browse_button))
                            }
                        }
                    }
                }
            }
        }
    }

    // Save profile dialog
    if (showSaveProfileDialog) {
        SaveProfileDialog(
            onDismiss = { showSaveProfileDialog = false },
            onSave = { name ->
                showSaveProfileDialog = false
                viewModel.saveCurrentAsProfile(name)
            }
        )
    }

    // M7: show exact requested renames and dependency blockers before confirmation.
    showApplyProfileConfirm?.let { profile ->
        var plan by remember(profile) { mutableStateOf<com.sdvsync.mods.LoadoutPlan?>(null) }
        var error by remember(profile) { mutableStateOf<String?>(null) }
        LaunchedEffect(profile) {
            runCatching { viewModel.previewAdvancedLoadout(profile, false, false) }
                .onSuccess { plan = it }.onFailure { error = it.message ?: "Profile review failed" }
        }
        val reviewed = plan
        if (reviewed != null) LoadoutReviewDialog(reviewed, false,
            onClose = { showApplyProfileConfirm = null }, onCopy = null, onApply = { stopped ->
                showApplyProfileConfirm = null
                viewModel.applyProfile(profile, reviewed, stopped)
            })
        else AlertDialog(onDismissRequest = { showApplyProfileConfirm = null },
            title = { Text("Review profile") },
            text = { if (error == null) CircularProgressIndicator() else Text(error.orEmpty()) },
            confirmButton = { TextButton(onClick = { showApplyProfileConfirm = null }) { Text("Close") } })
    }

    state.pendingPortableProfile?.let { preview ->
        var importedName by remember(preview.profile.id) { mutableStateOf(preview.profile.name) }
        AlertDialog(
            onDismissRequest = viewModel::dismissPortableImport,
            title = { Text("Import profile metadata") },
            text = {
                Column(modifier = Modifier.heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())) {
                    Text("This will save a profile only. No mods will be installed or changed.")
                    Spacer(Modifier.height(8.dp))
                    Text("Enabled mod IDs: " + preview.profile.enabledModIds.size)
                    Text("Missing mods: " + preview.missingMods.size)
                    Text("Potential toggles if later applied: " + preview.proposedChanges)
                    preview.missingMods.take(6).forEach { Text("Missing: " + it) }
                    preview.blockers.take(5).forEach { Text("Review: " + it) }
                    if (preview.nameTaken) Text("This name already exists. Choose a new name.")
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = importedName, onValueChange = { importedName = it },
                        label = { Text("Profile name") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.savePortableImport(importedName) },
                    enabled = importedName.isNotBlank()) { Text("Save profile only") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPortableImport) { Text("Cancel") }
            }
        )
    }

    profileForNotes?.let { profile ->
        var modId by remember(profile.id) { mutableStateOf("") }
        var note by remember(profile.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { profileForNotes = null },
            title = { Text("Profile mod note") },
            text = {
                Column(modifier = Modifier.heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())) {
                    Text("Notes are saved only in this profile. Empty text removes a note.")
                    OutlinedTextField(value = modId, onValueChange = { input ->
                        modId = input
                        note = profile.notes[input.trim().lowercase(java.util.Locale.ROOT)].orEmpty()
                    }, label = { Text("SMAPI UniqueID") }, singleLine = true)
                    OutlinedTextField(value = note, onValueChange = { note = it },
                        label = { Text("Note") }, maxLines = 5)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.saveProfileNote(profile, modId, note)
                    profileForNotes = null
                }, enabled = modId.isNotBlank() && note.length <= 1200) { Text("Save note") }
            },
            dismissButton = {
                TextButton(onClick = { profileForNotes = null }) { Text("Cancel") }
            }
        )
    }

    // Delete profile confirmation
    showDeleteProfileConfirm?.let { name ->
        StardewDialog(
            onDismissRequest = { showDeleteProfileConfirm = null },
            title = stringResource(R.string.profiles_delete_title),
            text = stringResource(R.string.profiles_delete_message, name),
            confirmButton = {
                StardewButton(
                    onClick = {
                        showDeleteProfileConfirm = null
                        viewModel.deleteProfile(name)
                    },
                    variant = StardewButtonVariant.Danger
                ) {
                    Text(stringResource(R.string.profiles_delete_button))
                }
            },
            dismissButton = {
                StardewOutlinedButton(onClick = { showDeleteProfileConfirm = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun ProfileSection(
    profiles: List<ModProfile>,
    activeProfileName: String?,
    isApplying: Boolean,
    onSaveCurrent: () -> Unit,
    onApply: (ModProfile) -> Unit,
    onDelete: (String) -> Unit,
    onImport: () -> Unit,
    onExport: (ModProfile) -> Unit,
    onNote: (ModProfile) -> Unit
) {
    StardewCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.profiles_title),
                    style = MaterialTheme.typography.titleSmall
                )
                StardewOutlinedButton(onClick = onSaveCurrent) {
                    Text(stringResource(R.string.profiles_save_current))
                }
            }

            Spacer(Modifier.height(8.dp))
            StardewOutlinedButton(onClick = onImport) { Text("Import profile JSON") }
            if (activeProfileName != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Matches current enabled mods: " + activeProfileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (profiles.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    profiles.forEach { profile ->
                        FilterChip(
                            selected = profile.name == activeProfileName,
                            onClick = {
                                if (profile.name != activeProfileName) {
                                    onApply(profile)
                                }
                            },
                            label = { Text(profile.name) },
                            enabled = !isApplying,
                            modifier = Modifier.combinedClickable(
                                onClick = {
                                    if (profile.name != activeProfileName) {
                                        onApply(profile)
                                    }
                                },
                                onLongClick = { onDelete(profile.name) }
                            ),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ), border = null
                        )
                        TextButton(onClick = { onExport(profile) }) { Text("Export") }
                        TextButton(onClick = { onNote(profile) }, enabled = !profile.isProtected) {
                            Text("Notes")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SaveProfileDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profiles_save_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.profiles_save_message),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = { Text(stringResource(R.string.profiles_save_hint)) },
                    singleLine = true,
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            StardewButton(
                onClick = { onSave(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(stringResource(R.string.profiles_save_button))
            }
        },
        dismissButton = {
            StardewOutlinedButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.pixelBorder()
    )
}
