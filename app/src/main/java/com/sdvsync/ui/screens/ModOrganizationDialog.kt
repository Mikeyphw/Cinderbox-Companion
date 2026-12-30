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
    val modsState by model.state.collectAsState()
    var selected by remember { mutableStateOf(initialSelection.map(ModSelectionPolicy::normalized).toSet()) }
    var tab by remember { mutableStateOf(0) }
    var category by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var choosingCategory by remember { mutableStateOf(false) }
    var deleteCategory by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { model.loadOrganization() }
    val inventory = state.inventory
    val categories = remember(inventory) { listOf("") + inventory?.categories.orEmpty().filter(::visibleCategory) }
    LaunchedEffect(categories) { if (category !in categories) category = "" }
    LaunchedEffect(inventory) {
        if (inventory != null) selected = selected.intersect(inventory.installed.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.toSet())
    }
    val busy = state.loading || state.committing || modsState.isApplyingBulkSelection || modsState.profileTransitionActive
    Dialog(onDismissRequest = { if (!state.committing) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            dismissOnBackPress = !state.committing)) {
        Surface(Modifier.fillMaxSize().testTag("cbmod10.organize")) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Organize mods",
                        style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose, enabled = !state.committing) { Text("Close") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                modsState.profileMessage?.let { Text(it, color = MaterialTheme.colorScheme.onSurface) }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (state.recoveryPending) {
                    Text("Interrupted organization operation", style = MaterialTheme.typography.titleMedium)
                    Text("Normal Mods operations are blocked until the rollback can be verified. Do not manually delete transaction evidence.")
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { model.recoverOrganization(true) }, enabled = !busy && !BuildConfig.CBNX_LAB,
                        modifier = Modifier.fillMaxWidth().testTag("cbmod10.recover")) { Text("Recover original folders") }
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
                            TextButton(onClick = { model.changeWorkspaceMembership(selected, true) { model.loadOrganization() } }, enabled = selected.isNotEmpty() && !busy, modifier = Modifier.weight(1f)) { Text("Enable") }
                            TextButton(onClick = { model.changeWorkspaceMembership(selected, false) { model.loadOrganization() } }, enabled = selected.isNotEmpty() && !busy, modifier = Modifier.weight(1f)) { Text("Disable") }
                        }
                        Button(onClick = { model.executeOrganization(OrganizationRequest(OrganizationAction.MOVE,
                            selectedIds = selected, destinationCategory = category)) }, enabled = selected.isNotEmpty() && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod10.move-preview")) { Text("Move (${selected.size})") }
                    } else {
                        Text("Create a child category, rename the selected category or remove it only when completely empty.",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = name, onValueChange = { name = it.take(200) }, singleLine = true,
                            label = { Text("New folder name") }, modifier = Modifier.fillMaxWidth())
                        val validName = name.isNotBlank() && '/' !in name && '\\' !in name
                        Button(onClick = {
                            val path = if (category.isEmpty()) name else "$category/$name"
                            model.executeOrganization(OrganizationRequest(OrganizationAction.CREATE_CATEGORY, destinationCategory = path))
                        }, enabled = validName && !busy, modifier = Modifier.fillMaxWidth().testTag("cbmod10.create-preview")) {
                            Text("Create category")
                        }
                        OutlinedButton(onClick = {
                            val parent = category.substringBeforeLast('/', "")
                            val path = if (parent.isEmpty()) name else "$parent/$name"
                            model.executeOrganization(OrganizationRequest(OrganizationAction.RENAME_CATEGORY,
                                sourceCategory = category, destinationCategory = path))
                        }, enabled = category.isNotEmpty() && validName && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod10.rename-preview"), border = null) { Text("Rename category") }
                        OutlinedButton(onClick = { deleteCategory = category }, enabled = category.isNotEmpty() && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod10.remove-preview"), border = null) { Text("Remove empty category") }
                        Spacer(Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = model::loadOrganization, enabled = !busy) { Text("Refresh folders") }
                        TextButton(onClick = { model.executeOrganization(OrganizationRequest(OrganizationAction.UNDO)) },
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
    deleteCategory?.let { path ->
        AlertDialog(onDismissRequest = { deleteCategory = null }, title = { Text("Remove $path?") },
            text = { Text("Only this empty folder will be removed. Nonempty folders are refused.") },
            confirmButton = { TextButton(onClick = {
                deleteCategory = null
                model.executeOrganization(OrganizationRequest(OrganizationAction.REMOVE_EMPTY_CATEGORY, sourceCategory = path))
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleteCategory = null }) { Text("Cancel") } })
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
