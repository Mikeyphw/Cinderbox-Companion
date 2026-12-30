package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.LocalSelectionIdentity
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.ui.viewmodels.ModManagerState
import com.sdvsync.ui.viewmodels.ModManagerViewModel

/** Outside the lazy content: actions remain reachable even for a long, scrolled library. */
@Composable
internal fun LocalSelectionBar(state: ModManagerState, model: ModManagerViewModel,
    membershipBlocked: Boolean, selectionBlocked: Boolean,
    onMove: (Set<String>, Map<String, String>) -> Unit) {
    if (!state.selectionMode) return
    var menu by remember { mutableStateOf(false) }
    val eligible = remember(state.installedMods) { LocalSelectionIdentity.eligible(state.installedMods) }
    val selected = state.selectedModIds
    val expected = remember(eligible, selected) { eligible.filterKeys { it in selected } }
    val visible = remember(state.folderProjection, eligible) {
        state.folderProjection.visibleMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .filter { it in eligible }.toSet()
    }
    val hidden = selected.count { it !in visible }
    val canAct = !membershipBlocked && state.folderScope != null && selected.isNotEmpty() &&
        expected.keys == selected
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().testTag("cbux06.selection.bar")) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text("${selected.size} selected", style = MaterialTheme.typography.titleSmall)
                if (hidden > 0) Text("$hidden hidden · actions include them", style = MaterialTheme.typography.labelSmall)
            }
            Box {
                InlineAction(Icons.Outlined.MoreVert, "Selected mod actions", true, { menu = true })
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Select visible") },
                        enabled = !selectionBlocked && visible.isNotEmpty() &&
                            (selected + visible).size <= ModSelectionPolicy.MAX_SELECTION,
                        onClick = { menu = false; model.selectVisibleMods() })
                    DropdownMenuItem(text = { Text("Clear selection") }, enabled = selected.isNotEmpty(),
                        onClick = { menu = false; model.clearModSelection() })
                    DropdownMenuItem(text = { Text("Enable selected") }, enabled = canAct,
                        onClick = { menu = false; model.changeSelectedWorkspaceMembership(true, state.folderScope, expected) })
                    DropdownMenuItem(text = { Text("Disable selected") }, enabled = canAct,
                        onClick = { menu = false; model.changeSelectedWorkspaceMembership(false, state.folderScope, expected) })
                    DropdownMenuItem(text = { Text("Move selected") }, enabled = canAct,
                        onClick = { menu = false; onMove(selected, expected) })
                }
            }
            InlineAction(Icons.Outlined.Close, "Exit selection", true, { model.setSelectionMode(false) })
        }
    }
}
