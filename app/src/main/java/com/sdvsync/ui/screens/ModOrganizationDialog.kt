package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sdvsync.BuildConfig
import com.sdvsync.mods.GameSessionObservation
import com.sdvsync.mods.ModBulkPreview
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.mods.OrganizationAction
import com.sdvsync.mods.OrganizationRequest
import com.sdvsync.ui.viewmodels.ModManagerViewModel

private fun categoryLabel(path: String) = path.ifEmpty { "Mods root" }
private fun visibleCategory(path: String) = path.split('/').none { it.startsWith(".") || it.endsWith(".disabled", true) }

@Composable
internal fun ModOrganizationDialog(model: ModManagerViewModel, initialSelection: Set<String>, onClose: () -> Unit) {
    val state by model.organization.collectAsState()
    var selected by remember { mutableStateOf(initialSelection.map(ModSelectionPolicy::normalized).toSet()) }
    var tab by remember { mutableStateOf(0) }
    var category by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var choosingCategory by remember { mutableStateOf(false) }
    var stopped by remember(state.preview, state.recoveryPending) { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.loadOrganization() }
    val inventory = state.inventory
    val categories = remember(inventory) { listOf("") + inventory?.categories.orEmpty().filter(::visibleCategory) }
    LaunchedEffect(categories) { if (category !in categories) category = "" }
    LaunchedEffect(inventory) {
        if (inventory != null) selected = selected.intersect(inventory.installed.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.toSet())
    }
    val busy = state.loading || state.committing
    val preview = state.preview
    Dialog(onDismissRequest = { if (!state.committing) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            dismissOnBackPress = !state.committing)) {
        Surface(Modifier.fillMaxSize().testTag("cbmod10.organize")) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (preview != null) "Review folder changes" else "Organize mods",
                        style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose, enabled = !state.committing) { Text("Close") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (state.recoveryPending) {
                    Text("Interrupted organization operation", style = MaterialTheme.typography.titleMedium)
                    Text("Normal Mods operations are blocked until the rollback can be verified. Do not manually delete transaction evidence.")
                    Spacer(Modifier.weight(1f))
                    StoppedGameConfirmation(stopped, { stopped = it }, !busy)
                    Button(onClick = { model.recoverOrganization(stopped) }, enabled = stopped && !busy && !BuildConfig.CBNX_LAB,
                        modifier = Modifier.fillMaxWidth().testTag("cbmod10.recover")) { Text("Review and recover original folders") }
                } else if (preview != null) {
                    Text("${preview.steps.size} folder changes · ${preview.affectedMods} affected mods",
                        style = MaterialTheme.typography.titleMedium)
                    Text("${preview.provider} · File witness: ${preview.filesystemWitness.take(12)}…", style = MaterialTheme.typography.bodySmall)
                    Text("Original paths and file bytes are rechecked before committing. No overwrite or recursive deletion.",
                        style = MaterialTheme.typography.bodySmall)
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(preview.steps) { step ->
                            Text(when {
                                step.from.isEmpty() -> "Create ${step.to}"
                                step.to.isEmpty() -> "Remove empty ${step.from}"
                                else -> "${step.from} → ${step.to}"
                            }, style = MaterialTheme.typography.bodyMedium)
                            HorizontalDivider()
                        }
                    }
                    StoppedGameConfirmation(stopped, { stopped = it }, !busy)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = model::dismissOrganizationPreview, enabled = !busy,
                            modifier = Modifier.weight(1f), border = null) { Text("Back") }
                        Button(onClick = { model.confirmOrganization(preview, stopped) },
                            enabled = stopped && !busy && !BuildConfig.CBNX_LAB,
                            modifier = Modifier.weight(1f).testTag("cbmod10.apply")) { Text("Apply changes") }
                    }
                } else if (inventory != null) {
                    Text("Storage provider: ${inventory.provider}", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (tab == 0) Button(onClick = { tab = 0 }, modifier = Modifier.weight(1f)) { Text("Move mods") }
                        else OutlinedButton(onClick = { tab = 0 }, modifier = Modifier.weight(1f), border = null) { Text("Move mods") }
                        if (tab == 1) Button(onClick = { tab = 1 }, modifier = Modifier.weight(1f)) { Text("Categories") }
                        else OutlinedButton(onClick = { tab = 1 }, modifier = Modifier.weight(1f), border = null) { Text("Categories") }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(categoryLabel(category), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { choosingCategory = true }, enabled = !busy) { Text(if (tab == 0) "Destination" else "Choose category") }
                    }
                    if (tab == 0) {
                        OutlinedTextField(value = search, onValueChange = { search = it }, singleLine = true,
                            label = { Text("Filter mods by name, ID or folder") }, modifier = Modifier.fillMaxWidth())
                        val filtered = remember(inventory, search) {
                            inventory.installed.filter { mod -> search.isBlank() ||
                                listOf(mod.manifest.name, mod.manifest.uniqueID, mod.folderName).any { it.contains(search, true) } }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${selected.size} selected", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                val ids = filtered.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.toSet()
                                if ((selected + ids).size <= ModSelectionPolicy.MAX_SELECTION) selected += ids
                            }, enabled = (selected + filtered.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }).size <= ModSelectionPolicy.MAX_SELECTION) { Text("Select visible") }
                            TextButton(onClick = { selected = emptySet() }) { Text("Clear") }
                        }
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(filtered) { mod ->
                                val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = id in selected, onCheckedChange = { enabled ->
                                        if (enabled && selected.size < ModSelectionPolicy.MAX_SELECTION) selected += id else if (!enabled) selected -= id
                                    }, enabled = !busy && (id in selected || selected.size < ModSelectionPolicy.MAX_SELECTION))
                                    Column(Modifier.weight(1f)) {
                                        Text(mod.manifest.name, style = MaterialTheme.typography.titleSmall)
                                        Text("${mod.folderName} · ${if (mod.enabled) "enabled" else "disabled"}", style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { model.previewOrganization(OrganizationRequest(OrganizationAction.ENABLE,
                                selectedIds = selected)) }, enabled = selected.isNotEmpty() && !busy, modifier = Modifier.weight(1f)) { Text("Enable") }
                            TextButton(onClick = { model.previewOrganization(OrganizationRequest(OrganizationAction.DISABLE,
                                selectedIds = selected)) }, enabled = selected.isNotEmpty() && !busy, modifier = Modifier.weight(1f)) { Text("Disable") }
                        }
                        Button(onClick = { model.previewOrganization(OrganizationRequest(OrganizationAction.MOVE,
                            selectedIds = selected, destinationCategory = category)) }, enabled = selected.isNotEmpty() && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod10.move-preview")) { Text("Review move (${selected.size})") }
                    } else {
                        Text("Create a child category, rename the selected category or remove it only when completely empty.",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, singleLine = true,
                            label = { Text("New folder name") }, modifier = Modifier.fillMaxWidth())
                        val validName = name.isNotBlank() && '/' !in name && '\\' !in name
                        Button(onClick = {
                            val path = if (category.isEmpty()) name else "$category/$name"
                            model.previewOrganization(OrganizationRequest(OrganizationAction.CREATE_CATEGORY, destinationCategory = path))
                        }, enabled = validName && !busy, modifier = Modifier.fillMaxWidth().testTag("cbmod10.create-preview")) {
                            Text("Review create category")
                        }
                        OutlinedButton(onClick = {
                            val parent = category.substringBeforeLast('/', "")
                            val path = if (parent.isEmpty()) name else "$parent/$name"
                            model.previewOrganization(OrganizationRequest(OrganizationAction.RENAME_CATEGORY,
                                sourceCategory = category, destinationCategory = path))
                        }, enabled = category.isNotEmpty() && validName && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod10.rename-preview"), border = null) { Text("Review rename category") }
                        OutlinedButton(onClick = { model.previewOrganization(OrganizationRequest(OrganizationAction.REMOVE_EMPTY_CATEGORY,
                            sourceCategory = category)) }, enabled = category.isNotEmpty() && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod10.remove-preview"), border = null) { Text("Review remove empty category") }
                        Spacer(Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = model::loadOrganization, enabled = !busy) { Text("Refresh folders") }
                        TextButton(onClick = { model.previewOrganization(OrganizationRequest(OrganizationAction.UNDO)) },
                            enabled = inventory.hasUndo && !busy, modifier = Modifier.testTag("cbmod10.undo")) { Text("Undo last operation") }
                    }
                    Text("Undo is available only while affected folder bytes remain unchanged.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(if (state.loading) "Reading Mods inventory…" else "Cannot inspect Mods. Resolve health or storage issues first.")
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = model::loadOrganization, enabled = !busy) { Text("Retry") }
                }
            }
        }
    }
    if (choosingCategory) CategoryPicker(categories, category, onClose = { choosingCategory = false }) {
        category = it; choosingCategory = false
    }
}

@Composable
private fun CategoryPicker(categories: List<String>, selected: String, onClose: () -> Unit, onSelect: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Choose category", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text("Search categories") })
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(categories.filter { categoryLabel(it).contains(query, true) }) { path ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected == path, onClick = { onSelect(path) })
                            TextButton(onClick = { onSelect(path) }, modifier = Modifier.weight(1f)) { Text(categoryLabel(path)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoppedGameConfirmation(stopped: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = stopped, onCheckedChange = onChange, enabled = enabled,
            modifier = Modifier.testTag("cbmod10.stopped-ack"))
        Text("I have fully closed Cinderbox and Stardew Valley and will keep them closed until this operation finishes.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ReviewedBulkDialog(preview: ModBulkPreview, model: ModManagerViewModel,
                                observation: GameSessionObservation?, checking: Boolean, applying: Boolean) {
    var stopped by remember(preview) { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!applying) model.dismissBulkPreview() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            dismissOnBackPress = !applying)) {
        Surface(Modifier.fillMaxSize().testTag("cbmod10.bulk-review")) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (preview.productionInventory) "Review bulk folder changes" else "Bulk preview only",
                    style = MaterialTheme.typography.titleLarge)
                Text("${preview.selectedIds.size} selected · ${preview.steps.size} changes")
                Text("No folders were changed during preview. " +
                    if (preview.filesystemWitness != null) "Folder bytes verified: ${preview.filesystemWitness.take(12)}…" else "No file witness available.",
                    style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(preview.blockers) { issue ->
                        Text("Blocked: ${issue.mod} — ${issue.message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    items(preview.steps) { step ->
                        Text("${step.name}: ${step.fromFolder} → ${step.toFolder}", style = MaterialTheme.typography.bodyMedium)
                        HorizontalDivider()
                    }
                }
                Text(when (observation) {
                    GameSessionObservation.RUNNING -> "Game process observed. Close it before proceeding."
                    GameSessionObservation.NOT_OBSERVED -> "No known process observed; this is not proof of safe idle."
                    else -> "No independent idle proof; explicit stopped-game confirmation is required."
                }, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = model::checkGameStatusForBulk, enabled = !checking && !applying && preview.filesystemWitness != null) {
                    Text("Check game status")
                }
                if (checking || applying) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (preview.productionInventory) StoppedGameConfirmation(stopped, { stopped = it }, !checking && !applying)
                else Text("Live bulk apply is not enabled in the isolated fixture/lab.", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = model::dismissBulkPreview, enabled = !applying, modifier = Modifier.weight(1f), border = null) { Text("Close preview") }
                    if (preview.productionInventory) Button(onClick = { model.confirmReviewedSelection(preview, stopped) },
                        enabled = stopped && !checking && !applying && observation != GameSessionObservation.RUNNING &&
                            preview.blockers.isEmpty() && preview.steps.isNotEmpty() && preview.filesystemWitness != null && !BuildConfig.CBNX_LAB,
                        modifier = Modifier.weight(1f).testTag("cbmod10.apply-bulk")) { Text("Apply changes") }
                }
            }
        }
    }
}
