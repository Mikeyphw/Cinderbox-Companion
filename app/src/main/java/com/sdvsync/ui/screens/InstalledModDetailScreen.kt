package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModDependencyPolicy
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.mods.ModUpdateInsight
import com.sdvsync.mods.ProfileWorkspacePolicy
import com.sdvsync.ui.formatBytes
import com.sdvsync.ui.theme.CinderboxColors as Dark
import com.sdvsync.ui.viewmodels.InstalledModDetailViewModel
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import org.koin.androidx.compose.koinViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun InstalledModDetailScreen(
    viewModel: InstalledModDetailViewModel,
    onBack: () -> Unit,
    onOpenNexusMod: (String) -> Unit,
    profileModel: ModManagerViewModel = koinViewModel()
) {
    val state by viewModel.state.collectAsState()
    val profileState by profileModel.state.collectAsState()
    var request by remember { mutableStateOf<ProfileMembershipRequest?>(null) }
    var profileBusy by remember { mutableStateOf(false) }
    var technical by rememberSaveable { mutableStateOf(false) }
    var changelog by rememberSaveable { mutableStateOf(false) }
    val dateFormat = remember { SimpleDateFormat("MMM d, yyyy", Locale.getDefault()) }
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(state.removed) { if (state.removed) onBack() }
    androidx.lifecycle.compose.LifecycleResumeEffect(profileModel) {
        profileModel.setLocalInventoryVisible(true)
        onPauseOrDispose { profileModel.setLocalInventoryVisible(false) }
    }
    LaunchedEffect(profileState.activeProfileId, profileState.deployment?.token, profileState.membershipApplying) {
        if (!profileState.membershipApplying && profileState.deployment == null) viewModel.refreshAfterMembership()
    }
    val mod = state.mod

    Column(Modifier.fillMaxSize().background(Dark.Background).padding(horizontal = 14.dp)
        .testTag("cbfinal08.detail")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = !profileBusy && !state.removalBusy) {
                Icon(Icons.Outlined.ArrowBack, "Back", tint = Dark.Ink)
            }
            Text("Installed mod", color = Dark.Muted, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f))
            IconButton(onClick = viewModel::refresh, enabled = !state.isLoading && !profileBusy && !state.removalBusy) {
                Icon(Icons.Outlined.Refresh, "Refresh installed mod", tint = Dark.Ink)
            }
        }
        // Exactly the same preview/apply dialog and provider-bound profile transaction as the library.
        LocalProfileControls(profileModel, onAdvanced = {}, request = request,
            onRequestConsumed = { request = null }, onBusyChanged = { profileBusy = it },
            showSelector = false, onApplied = viewModel::refreshAfterMembership)
        if (state.isLoading || profileBusy && !profileState.membershipApplying) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (mod == null) {
            if (!state.isLoading) {
                Text(state.loadError ?: "Mod not found", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = viewModel::refresh) { Text("Retry") }
            }
            return@Column
        }
        val canAct = !state.isLoading && state.loadError == null && !profileBusy && request == null &&
            !profileState.profileRecoveryPending && !profileState.profileTransitionActive && profileState.deployment == null && !state.removalBusy && !state.showRemoveDialog
        val canToggle = !profileState.rootOperationBusy && !state.isLoading && state.loadError == null && !profileState.profileRecoveryPending &&
            !state.removalBusy && !state.showRemoveDialog && (canAct || profileState.deployment != null || profileState.membershipApplying)
        val membershipId = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
        val nexusId = ProfileWorkspacePolicy.nexusId(mod)
            ?: state.metadata?.installedFrom?.let { Regex("(?i)^nexus:([1-9][0-9]{0,11})$").matchEntire(it)?.groupValues?.get(1) }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.loadError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(mod.manifest.name, color = Dark.Ink, style = MaterialTheme.typography.headlineSmall)
                    Text("${mod.manifest.author.ifBlank { "Unknown author" }} · ${mod.manifest.version}",
                        color = Dark.Muted, style = MaterialTheme.typography.bodyMedium)
                    Text(profileState.effectiveProfileName, color = Dark.Muted,
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = profileState.effectiveEnabled(mod), enabled = canToggle,
                    onCheckedChange = { profileModel.changeWorkspaceMembership(setOf(membershipId), it, viewModel::refreshAfterMembership) },
                    modifier = Modifier.testTag("cbfinal08.detail.toggle").semantics {
                        contentDescription = "Enable ${mod.manifest.name} in active profile"
                    })
            }
            if (!profileState.rootWorkspace.enabled && membershipId in profileState.pendingMembership)
                Text(if (profileState.membershipApplying) "Applying…" else "Pending deployment", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            profileState.membershipErrors[membershipId]?.let { (requested, message) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(message, color = Dark.Danger, modifier = Modifier.weight(1f))
                    TextButton(enabled = canToggle, onClick = {
                        profileModel.changeWorkspaceMembership(setOf(membershipId), requested, viewModel::refreshAfterMembership)
                    }) { Text("Retry") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                nexusId?.let { id -> IconButton(onClick = { onOpenNexusMod(id) }) {
                    Icon(Icons.Outlined.OpenInNew, "Open Nexus listing", tint = Dark.Ink)
                } }
                IconButton(onClick = viewModel::checkForUpdate, enabled = canAct && !state.isCheckingUpdate) {
                    Icon(Icons.Outlined.SystemUpdate, "Check for updates", tint = Dark.Ink)
                }
                IconButton(onClick = viewModel::showBackupDialog, enabled = canAct) {
                    Icon(Icons.Outlined.Inventory2, "Back up mod", tint = Dark.Ink)
                }
                IconButton(onClick = viewModel::showRemoveDialog, enabled = canAct) {
                    Icon(Icons.Outlined.DeleteOutline, "Remove mod", tint = MaterialTheme.colorScheme.error)
                }
            }
            state.backupMessage?.let { Text(it, color = Dark.Ink) }
            state.removalError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.removalBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (mod.manifest.description.isNotBlank()) Text(mod.manifest.description, color = Dark.Ink,
                style = MaterialTheme.typography.bodyMedium)
            state.offlineMetadata?.let { info ->
                Text("Imported Nexus catalog · offline", color = Dark.Muted, style = MaterialTheme.typography.labelMedium)
                info.picture?.let { picture ->
                    coil3.compose.AsyncImage(model = picture, contentDescription = "Imported mod picture",
                        modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp))
                }
                if (info.category.isNotBlank()) Text(info.category, color = Dark.Muted)
                if (info.summary.isNotBlank()) Text(info.summary, color = Dark.Ink)
                if (info.description.isNotBlank()) Text(info.description, color = Dark.Ink,
                    style = MaterialTheme.typography.bodySmall)
                Text("Nexus listing ${info.modId} · file ${info.fileId} (catalog, not verified download)",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (mod.hasConfig == true) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Settings, null, tint = Dark.Muted, modifier = Modifier.size(18.dp))
                Text("Configuration file present", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            }

            if (state.compatibilityIssues.isNotEmpty()) {
                DetailHeading("Compatibility")
                state.compatibilityIssues.forEach { issue ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (issue.blocking) Icons.Outlined.Warning else Icons.Outlined.Info, null,
                            tint = if (issue.blocking) Dark.Danger else Dark.Warn, modifier = Modifier.size(18.dp))
                        Text(issue.message, color = Dark.Ink, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            DetailHeading("Updates")
            if (state.isCheckingUpdate) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.updateInfo?.let { update ->
                Text("${update.installedVersion} → ${update.latestVersion}", color = Dark.Forest)
                ModUpdateInsight.safeUpdateUrl(update.updateUrl)?.let { url ->
                    TextButton(onClick = { uriHandler.openUri(url) }) { Text("View update") }
                }
                if (update.changelogHtml != null) {
                    DetailDisclosure("Changelog", changelog) { changelog = !changelog }
                    if (changelog) Text(ModUpdateInsight.plainChangelog(update.changelogHtml)
                        ?: "No readable changelog available", color = Dark.Muted)
                }
            }
            state.observation?.let { Text(ModUpdateInsight.label(it.status), color = Dark.Muted) }
            Text(ModUpdateInsight.freshness(state.lastCheckMs, System.currentTimeMillis()),
                color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            state.updateCheckError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (ModDependencyPolicy.requirements(mod.manifest).isNotEmpty()) {
                DetailHeading("Requirements")
                ModDependencyPolicy.contentPackFor(mod.manifest)?.let {
                    DetailFact(it.uniqueID, listOfNotNull("Content pack host", it.minimumVersion?.let { v -> "≥ $v" }).joinToString(" · "))
                }
                ModDependencyPolicy.dependencies(mod.manifest).forEach { dep ->
                    DetailFact(dep.uniqueID, listOfNotNull(if (dep.isRequired) "Required" else "Optional",
                        dep.minimumVersion?.let { "≥ $it" }).joinToString(" · "))
                }
            }
            DetailDisclosure("Technical details", technical) { technical = !technical }
            if (technical) {
                DetailFact("Unique ID", mod.manifest.uniqueID)
                DetailFact("Folder", mod.folderPath)
                DetailFact("Size", if (mod.fileSize > 0) formatBytes(mod.fileSize) else "Not measured")
                if (mod.installedAt > 0) DetailFact("Installed", dateFormat.format(Date(mod.installedAt)))
                mod.manifest.entryDll?.let { DetailFact("Entry DLL", it) }
                mod.manifest.minimumApiVersion?.let { DetailFact("Declared SMAPI version (not evaluated)", it) }
                if (mod.manifest.updateKeys.isNotEmpty()) DetailFact("Update keys", mod.manifest.updateKeys.joinToString())
            }
        }
        if (state.showRemoveDialog) {
            AlertDialog(
                onDismissRequest = viewModel::dismissRemoveDialog,
                title = { Text("Remove ${mod.manifest.name}?") },
                text = { Text("Remove ${mod.folderName} from Mods. A verified backup will be retained.") },
                confirmButton = { TextButton(onClick = { viewModel.confirmRemove(true) }) { Text("Remove") } },
                dismissButton = { TextButton(onClick = viewModel::dismissRemoveDialog) { Text("Cancel") } }
            )
        }
    }
}

@Composable
private fun DetailHeading(title: String) {
    Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun DetailFact(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, color = Dark.Ink, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun DetailDisclosure(title: String, expanded: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            if (expanded) "Collapse $title" else "Expand $title", tint = Dark.Muted)
    }
}
