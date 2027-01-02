package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import kotlinx.coroutines.launch

/** One persisted profile selector shared by all local workspace pages. */
@Composable
internal fun LocalProfileControls(model: ModManagerViewModel, onAdvanced: () -> Unit,
    request: ProfileMembershipRequest? = null, onRequestConsumed: () -> Unit = {}, onBusyChanged: (Boolean) -> Unit = {},
    showSelector: Boolean = true, onApplied: () -> Unit = {}) {
    val state by model.state.collectAsState()
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf<ProfileNameAction?>(null) }
    var deleting by remember { mutableStateOf<ModProfile?>(null) }
    fun act(action: suspend () -> Unit) {
        if (busy || state.rootOperationBusy || state.isApplyingBulkSelection || state.profileTransitionActive || state.inventoryReconciling) return
        busy = true; error = null
        scope.launch {
            try { action() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { error = e.message ?: "Profile operation refused" }
            finally { busy = false }
        }
    }
    androidx.activity.compose.BackHandler(enabled = busy) { /* Keep the reviewed transaction attached until completion. */ }
    LaunchedEffect(busy, state.rootOperationBusy, state.isApplyingBulkSelection, state.profileTransitionActive) {
        onBusyChanged(busy || state.rootOperationBusy || state.isApplyingBulkSelection || state.profileTransitionActive)
    }
    LaunchedEffect(request, busy, state.rootOperationBusy, state.isApplyingBulkSelection, state.profileTransitionActive, state.inventoryReconciling) {
        if (request != null && !state.rootOperationBusy && !busy && !state.isApplyingBulkSelection && !state.profileTransitionActive && !state.inventoryReconciling) {
            onRequestConsumed()
            model.changeWorkspaceMembership(request.ids, request.enable, onComplete = onApplied)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (showSelector) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { menu = true }, enabled = !busy && !state.rootOperationBusy && !state.inventoryReconciling && (!state.isApplyingBulkSelection || state.membershipApplying) && !state.profileRecoveryPending && (!state.profileTransitionActive || state.membershipApplying),
                    modifier = Modifier.testTag("cbfinal08.profile.switcher")) {
                    Icon(Icons.Outlined.Layers, "Active profile")
                    Spacer(Modifier.width(8.dp))
                    Text(state.effectiveProfileName, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Icon(Icons.Outlined.ArrowDropDown, contentDescription = "Switch profile")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    state.profiles.forEach { profile ->
                        DropdownMenuItem(text = { Text(profile.name + if (profile.id == (if (state.rootWorkspace.enabled) state.rootWorkspace.selectedId else state.selectedProfileId)) " (selected)" else "") },
                            onClick = { menu = false; model.selectWorkspaceProfile(profile, onApplied) })
                    }
                    DropdownMenuItem(text = { Text("Manage profiles") }, onClick = { menu = false; manage = true })
                }
            }
            IconButton(onClick = { manage = true }, enabled = !busy && !state.rootOperationBusy && !state.isApplyingBulkSelection, modifier = Modifier.testTag("cbfinal08.profile.manage")) { Icon(Icons.Outlined.Settings, "Manage profiles") }
        }
        if (showSelector) RootEngineControls(model, state)
        if (!state.rootWorkspace.enabled && (showSelector || state.deployment != null)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.deploymentAutomatic) "Automatic deployment" else "Manual deployment",
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Switch(checked = state.deploymentAutomatic, onCheckedChange = model::setAutomaticDeployment,
                    enabled = !busy && !state.profileRecoveryPending && !state.membershipApplying,
                    modifier = Modifier.testTag("cbux04.deployment.mode"))
            }
            val draft = state.deployment
            if (draft != null) {
                Text("Selected: ${state.selectedProfileName} · Last fully deployed: ${state.activeProfileName}",
                    style = MaterialTheme.typography.bodySmall)
                Text(draft.error ?: if (state.membershipApplying) "Deploying…" else if (draft.applyRequested) "Deployment pending" else "Changes pending Apply",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (draft.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    TextButton(onClick = model::applyPendingDeployment, enabled = !state.membershipApplying && !state.profileRecoveryPending) {
                        Text(if (draft.error == null) "Apply" else "Retry")
                    }
                    TextButton(onClick = model::discardPendingDeployment, enabled = !state.membershipApplying && !state.profileRecoveryPending) { Text("Discard") }
                    TextButton(onClick = model::undoDesiredDeployment, enabled = !state.membershipApplying && !state.profileRecoveryPending) { Text("Undo") }
                }
            } else if (state.deploymentUndoAvailable) {
                TextButton(onClick = model::undoDesiredDeployment, enabled = !state.membershipApplying && !state.profileRecoveryPending) { Text("Undo last change") }
            }
        }
        if (state.inventoryReconciling && !state.isLoading)
            Text("Checking local inventory…", style = MaterialTheme.typography.bodySmall)
        if ((busy || state.isApplyingBulkSelection || state.profileTransitionActive) && !state.membershipApplying && state.pendingMembership.isEmpty())
            LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.profileRecoveryPending && !state.profileTransitionActive) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Profile recovery required", color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f))
                TextButton(enabled = !busy && !state.isApplyingBulkSelection, onClick = { act { model.recoverReviewedStorage(true); onApplied() } }) {
                    Text("Recover")
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        state.profileMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    if (manage && edit == null && deleting == null) AlertDialog(onDismissRequest = { if (!busy) manage = false },
        title = { Text("Manage profiles") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(state.profiles, key = { it.id }) { profile ->
                        Text(profile.name + if (profile.id == state.activeProfileId) " · Current" else "",
                            style = MaterialTheme.typography.titleSmall)
                        Text("${(if (state.rootWorkspace.enabled) state.rootWorkspace.membership[profile.id] ?: profile.enabledModIds else profile.enabledModIds).size} enabled mods", style = MaterialTheme.typography.bodySmall)
                        Row {
                            IconButton(enabled = !busy && !state.isApplyingBulkSelection && state.deployment == null, onClick = { edit = ProfileNameAction("Duplicate", profile.name.take(70) + " copy", profile, false) }) { Icon(Icons.Outlined.ContentCopy, "Copy ${profile.name}") }
                            IconButton(enabled = !busy && !state.isApplyingBulkSelection && state.deployment == null && !profile.isProtected, onClick = { edit = ProfileNameAction("Rename", profile.name, profile, true) }) { Icon(Icons.Outlined.Edit, "Rename ${profile.name}") }
                            IconButton(enabled = !busy && !state.isApplyingBulkSelection && state.deployment == null && !profile.isProtected && (!state.rootWorkspace.enabled || profile.id != state.activeProfileId),
                                onClick = { deleting = profile }) { Icon(Icons.Outlined.DeleteOutline, "Delete ${profile.name}") }
                        }
                    }
                }
                Row {
                    TextButton(enabled = !busy && !state.isApplyingBulkSelection && state.deployment == null, onClick = { edit = ProfileNameAction("New profile", "", null, false) }) { Text("New profile") }
                    TextButton(enabled = !busy && !state.rootOperationBusy && !state.rootWorkspace.enabled && !state.isApplyingBulkSelection, onClick = { manage = false; onAdvanced() }) { Text("Import / export") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state.autoEnableNewMods, { value -> act { model.setAutoEnableNewMods(value) } }, enabled = !busy && !state.isApplyingBulkSelection)
                    Text(if (state.rootWorkspace.enabled) "Automatically enable new stock mods" else "Automatically enable newly installed mods")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(onClick = { manage = false }, enabled = !busy && !state.isApplyingBulkSelection) { Text("Done") } })
    edit?.let { action ->
        var name by remember(action) { mutableStateOf(action.initial) }
        AlertDialog(onDismissRequest = { edit = null }, title = { Text(action.title) },
            text = { TextField(name, { name = it }, singleLine = true, label = { Text("Profile name") }) },
            confirmButton = { TextButton(enabled = name.isNotBlank() && !busy, onClick = {
                edit = null
                act {
                    if (action.rename) model.renameWorkspaceProfile(requireNotNull(action.profile), name)
                    else model.createWorkspaceProfile(name, action.profile)
                }
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { edit = null }) { Text("Cancel") } })
    }
    deleting?.let { profile ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete ${profile.name}?") },
            text = { Text(if (profile.id == state.activeProfileId) "Default will be deployed before this profile is deleted. Installed mods are not deleted." else "Installed mods are not deleted.") },
            confirmButton = { TextButton(onClick = { deleting = null; act { model.deleteWorkspaceProfile(profile) } }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    }

}

private data class ProfileNameAction(val title: String, val initial: String, val profile: ModProfile?, val rename: Boolean)
internal data class ProfileMembershipRequest(val ids: Set<String>, val enable: Boolean)
