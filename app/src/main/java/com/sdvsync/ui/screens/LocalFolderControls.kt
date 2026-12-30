package com.sdvsync.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.LocalFolderGroup
import com.sdvsync.mods.LocalFolderGrouping
import com.sdvsync.mods.LocalFolderRow
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.ui.viewmodels.ModManagerState
import com.sdvsync.ui.viewmodels.ModManagerViewModel

internal fun localFolderRowKey(row: LocalFolderRow, duplicates: Set<String>): String = when (row) {
    is LocalFolderRow.Header -> "folder:${row.group.key}"
    is LocalFolderRow.Mod -> localModRowKey(row.mod, ModSelectionPolicy.normalized(row.mod.manifest.uniqueID) in duplicates)
}

@Composable
internal fun LocalFolderControls(state: ModManagerState, model: ModManagerViewModel) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { menu = true }, modifier = Modifier.testTag("cbux05.grouping")) {
                Text(state.folderGrouping.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ArrowDropDown, "Group mods")
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                LocalFolderGrouping.entries.filter { it != LocalFolderGrouping.SORT || state.sortOrder.canGroup }.forEach { grouping ->
                    DropdownMenuItem(text = { Text(grouping.label) }, onClick = { menu = false; model.setFolderGrouping(grouping) })
                }
            }
        }
        if (state.folderGrouping != LocalFolderGrouping.NONE) {
            val canExpand = state.searchQuery.isBlank() && state.folderScope != null
            IconButton(onClick = { model.expandAllFolders(true) }, enabled = canExpand,
                modifier = Modifier.testTag("cbux05.expandAll")) { Icon(Icons.Outlined.UnfoldMore, "Expand all folders") }
            IconButton(onClick = { model.expandAllFolders(false) }, enabled = canExpand,
                modifier = Modifier.testTag("cbux05.collapseAll")) { Icon(Icons.Outlined.UnfoldLess, "Collapse all folders") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocalFolderHeader(group: LocalFolderGroup, state: ModManagerState, model: ModManagerViewModel,
    toggleBusy: Boolean, organizationBusy: Boolean, onOrganize: (String, Set<String>) -> Unit) {
    var menu by remember(group.key) { mutableStateOf(false) }
    val selection = state.selectionMode
    val eligible = group.eligibleIds.size
    val selected = if (selection) group.eligibleIds.count { it in state.selectedModIds } else group.eligibleEnabled
    val checkState = when {
        selected == 0 -> ToggleableState.Off
        selected == eligible -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    val wholeLabel = if (group.physicalPath != null) "folder subtree" else "group"
    val canSelect = !state.projectionPending && eligible > 0 && state.folderScope != null
    val canAct = !toggleBusy && eligible > 0 && state.folderScope != null
    val path = group.physicalPath?.takeIf { p -> p.split('/').none { it.startsWith(".") || it.endsWith(".disabled", true) } }
    Row(Modifier.fillMaxWidth().padding(start = (group.depth.coerceAtMost(6) * 12).dp)
        .testTag("cbux05.folder.${group.key}"), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).combinedClickable(
            onClick = { model.toggleFolder(group.key) }, onLongClick = {
                if (canSelect) model.setFolderSelection(group, true, state.folderScope)
                menu = true
            }),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(if (group.expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                if (state.searchQuery.isNotBlank()) "Expanded to show search matches" else if (group.expanded) "Collapse" else "Expand")
            Icon(if (group.physicalPath != null) Icons.Outlined.Folder else Icons.Outlined.Layers, null,
                modifier = Modifier.padding(end = 6.dp))
            Column(Modifier.weight(1f)) {
                Text(group.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(buildString {
                    if (group.enabled != group.deployedEnabled) append("${group.enabled}/${group.total} desired · ${group.deployedEnabled} deployed")
                    else append("${group.enabled}/${group.total} enabled")
                    if (group.matching != group.total) append(" · ${group.matching} matching")
                    if (eligible != group.total) append(" · ${group.total - eligible} unavailable")
                }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        TriStateCheckbox(state = checkState, enabled = if (selection) canSelect else canAct, onClick = {
            val enable = checkState != ToggleableState.On
            if (selection) model.setFolderSelection(group, enable, state.folderScope) else model.changeFolderMembership(group, enable, state.folderScope)
        }, modifier = Modifier.semantics { contentDescription = if (selection) "Select entire $wholeLabel" else "Change membership of entire $wholeLabel" })
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Actions for ${group.label}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Enable entire $wholeLabel ($eligible)") }, enabled = canAct,
                    onClick = { menu = false; model.changeFolderMembership(group, true, state.folderScope) })
                DropdownMenuItem(text = { Text("Disable entire $wholeLabel ($eligible)") }, enabled = canAct,
                    onClick = { menu = false; model.changeFolderMembership(group, false, state.folderScope) })
                DropdownMenuItem(text = { Text("Select entire $wholeLabel ($eligible)") }, enabled = canSelect,
                    onClick = { menu = false; model.setFolderSelection(group, true, state.folderScope) })
                if (path != null) DropdownMenuItem(text = { Text("Folder actions") },
                    enabled = !organizationBusy && state.folderScope != null,
                    onClick = { menu = false; onOrganize(path, group.eligibleIds) })
            }
        }
    }
}
