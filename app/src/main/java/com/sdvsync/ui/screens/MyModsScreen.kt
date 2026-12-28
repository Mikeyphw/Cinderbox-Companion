package com.sdvsync.ui.screens

import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import org.koin.androidx.compose.koinViewModel

/** Offline-first primary Mods destination. Discover is a separate navigation action. */
private enum class ModsPane(val label: String) {
    INSTALLED("Installed"), UPDATES("Updates"), PROFILES("Profiles")
}

@Composable
fun ApprovedModsScreen(
    onOpenDiscover: () -> Unit,
    onOpenInstalledMod: (String) -> Unit,
    onOpenAdvancedMods: () -> Unit,
    onOpenQueue: () -> Unit = {},
    onOpenProfileDetail: (String) -> Unit = {},
    viewModel: ModManagerViewModel = koinViewModel(),
    onOpenOperationCenter: () -> Unit = {},
    workspaceTab: WorkspaceTab? = null
) {
    val state by viewModel.state.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) {
        viewModel.setLocalInventoryVisible(true)
        onPauseOrDispose { viewModel.setLocalInventoryVisible(false) }
    }
    var advancedLoadouts by rememberSaveable { mutableStateOf(false) }
    if (advancedLoadouts) AdvancedLoadoutsDialog(viewModel, { advancedLoadouts = false }, onOpenAdvancedMods)
    var advancedUpdates by rememberSaveable { mutableStateOf(false) }
    if (advancedUpdates) AdvancedUpdatesDialog(viewModel, { advancedUpdates = false }, onOpenAdvancedMods)
    var legacyPane by rememberSaveable { mutableStateOf(ModsPane.INSTALLED) }
    val pane = when (workspaceTab) {
        WorkspaceTab.PROFILES -> ModsPane.PROFILES
        WorkspaceTab.UPDATES -> ModsPane.UPDATES
        WorkspaceTab.LIBRARY -> ModsPane.INSTALLED
        else -> legacyPane
    }
    var installedOrder by rememberSaveable { mutableStateOf(0) }
    var installedQuery by rememberSaveable { mutableStateOf("") }
    val installedMods = remember(state.installedMods, installedOrder, installedQuery) {
        val filtered = state.installedMods.filter { mod ->
            installedQuery.isBlank() || listOf(mod.manifest.name, mod.manifest.author,
                mod.manifest.uniqueID, mod.folderName).any { it.contains(installedQuery.trim(), true) }
        }
        when (installedOrder) {
            1 -> filtered.sortedBy { it.manifest.author.lowercase(java.util.Locale.ROOT) }
            2 -> filtered.sortedBy { if (it.enabled) 0 else 1 }
            else -> filtered.sortedBy { it.manifest.name.lowercase(java.util.Locale.ROOT) }
        }
    }
    // Independent scroll position for the local screen; no browse ViewModel is acquired.
    val localScroll = rememberLazyListState()
    LazyColumn(state = localScroll, modifier = Modifier.fillMaxSize().background(Dark.Background)
        .testTag("cinderbox.screen.mods"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (workspaceTab == null)
            item { CinderboxBrandTopBar(subtitle = "YOUR MOD LIBRARY", onOpenOperationCenter = onOpenOperationCenter) }
        item {
            Text("My Mods", color = Dark.Ink, style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.testTag("cbmod11.local.title").semantics { heading() })
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenAdvancedMods, modifier = Modifier.weight(1f)
                    .heightIn(min = 48.dp).testTag("cinderbox.mods.advanced")) { Text("Manage local mods") }
                OutlinedButton(onClick = onOpenDiscover, modifier = Modifier.weight(1f)
                    .heightIn(min = 48.dp).testTag("cinderbox.mods.section.discover")) {
                    Text("Discover", modifier = Modifier.testTag("cinderbox.mods.discover"))
                }
            }
        }
        item { ModQueueActivity(onOpenQueue) }
        if (workspaceTab == null) item { ModsPaneSelector(pane) { legacyPane = it } }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModsSummary("INSTALLED", state.installedMods.size.toString(), Modifier.weight(1f))
                ModsSummary("CACHED UPDATES", state.updates.size.toString(), Modifier.weight(1f))
                ModsSummary("PROFILES", state.profiles.size.toString(), Modifier.weight(1f))
            }
        }
        when (pane) {
            ModsPane.INSTALLED -> {
                item {
                    ModsSectionHeading("Installed mods", "Detected from your local mod library.")
                    OutlinedTextField(value = installedQuery, onValueChange = { installedQuery = it },
                        singleLine = true, label = { Text("Search installed mods") },
                        modifier = Modifier.fillMaxWidth().testTag("cbmod11.local.search"))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Name", "Author", "Status").forEachIndexed { index, label ->
                            ModsSmallChip(label, installedOrder == index) { installedOrder = index }
                        }
                    }
                }
                if (state.isLoading) {
                    item { ModsPanel("Loading installed mods", "Checking local inventory; no files are changed.") }
                } else if (state.error != null) {
                    item { ModsPanel("Mods could not be loaded", "The local mod inventory is unavailable.") {
                        TextButton(onClick = viewModel::loadInstalledMods) { Text("Retry local inventory") }
                    } }
                } else if (state.installedMods.isEmpty()) {
                    item { ModsPanel("No installed mods found", "Import a local ZIP or open Discover when you want to browse online.") }
                } else if (installedMods.isEmpty()) {
                    item { ModsPanel("No matching installed mods", "Try another local search.") }
                } else {
                    items(installedMods, key = { it.folderName }) { mod ->
                        ModsEntry(title = mod.manifest.name,
                            detail = "${mod.manifest.author.ifBlank { "Unknown author" }} · ${mod.manifest.version}",
                            status = if (mod.enabled) "Enabled" else "Disabled",
                            onClick = { onOpenInstalledMod(mod.manifest.uniqueID) })
                    }
                }
                item {
                    OutlinedButton(onClick = viewModel::loadInstalledMods,
                        modifier = Modifier.fillMaxWidth()) { Text("Refresh installed mods") }
                }
            }
            ModsPane.UPDATES -> {
                item { ModsSectionHeading("Mod updates", "Cached update information is advisory. An online check runs only when requested.") }
                item {
                    Button(onClick = { advancedUpdates = true }, modifier = Modifier.fillMaxWidth()
                        .testTag("cbmod12.open-planner")) { Text("Plan updates and versions") }
                }
                if (state.isCheckingUpdates) {
                    item { ModsPanel("Checking for updates", "The update metadata check is in progress.") }
                }
                if (state.updateError != null) {
                    item { ModsPanel("Update information unavailable", "Cached results may be stale.") }
                }
                if (state.updates.isEmpty()) {
                    item { ModsPanel("No actionable updates listed", "This does not guarantee every mod is current.") }
                } else {
                    items(state.updates.values.sortedBy { it.uniqueID.lowercase(java.util.Locale.ROOT) },
                        key = { it.uniqueID }) { update ->
                        ModsEntry(title = update.uniqueID,
                            detail = "${update.installedVersion} → ${update.latestVersion}",
                            status = "Review in manager", onClick = onOpenAdvancedMods)
                    }
                }
                item {
                    OutlinedButton(onClick = viewModel::checkForUpdates,
                        enabled = !state.isCheckingUpdates && state.installedMods.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()) { Text("Check update metadata") }
                }
            }
            ModsPane.PROFILES -> {
                item { ModsSectionHeading("Mod profiles", "Saved loadouts are shown without being applied.") }
                item {
                    Button(onClick = { advancedLoadouts = true }, modifier = Modifier.fillMaxWidth()
                        .testTag("cbmod14.open-loadouts")) { Text("Advanced loadouts") }
                }
                if (state.profiles.isEmpty()) {
                    item { ModsPanel("No profiles saved", "Create and review loadouts through advanced management.") }
                } else {
                    items(state.profiles, key = { it.id }) { profile ->
                        ModsEntry(title = profile.name,
                            detail = "${profile.enabledModIds.size} selected mods${if (profile.isProtected) " · Protected" else ""}",
                            status = if (profile.name == state.activeProfileName) "Current" else "Saved",
                            onClick = { onOpenProfileDetail(profile.id) })
                    }
                }
                item {
                    OutlinedButton(onClick = onOpenAdvancedMods,
                        modifier = Modifier.fillMaxWidth()) { Text("Manage profiles") }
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

