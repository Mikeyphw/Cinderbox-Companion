package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModSortOrder
import com.sdvsync.ui.viewmodels.ModManagerState
import com.sdvsync.ui.viewmodels.ModManagerViewModel

/** Shared by the Local Mods filter dialog and the legacy manager's filter area. */
@Composable
internal fun LocalModSortControls(state: ModManagerState, model: ModManagerViewModel) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Sort by", style = MaterialTheme.typography.titleSmall)
        Box {
            OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth().testTag("local.mods.sort")) {
                Text(state.sortOrder.label)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                ModSortOrder.entries.forEach { order ->
                    DropdownMenuItem(text = { Text(order.label) }, onClick = {
                        menu = false
                        model.setSortOrder(order)
                    }, modifier = Modifier.testTag("local.mods.sort." + order.name))
                }
            }
        }
        OutlinedButton(onClick = { model.setSortReversed(!state.sortReversed) },
            modifier = Modifier.fillMaxWidth().testTag("local.mods.sort.direction")) {
            Text(if (state.sortReversed) state.sortOrder.reverse else state.sortOrder.first)
        }
        if (state.sortOrder.canGroup) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state.groupBySort, model::setGroupBySort, modifier = Modifier.testTag("local.mods.sort.group"))
                Text("Group by " + state.sortOrder.label.lowercase(java.util.Locale.ROOT))
            }
        }
        if (state.sortOrder in setOf(ModSortOrder.INSTALLED, ModSortOrder.MODIFIED, ModSortOrder.SIZE)) {
            val hasKnown = remember(state.installedMods, state.recordedInstallDates, state.sortOrder) {
                when (state.sortOrder) {
                    ModSortOrder.INSTALLED -> state.installedMods.any {
                        state.recordedInstallDates.containsKey(it.manifest.uniqueID.lowercase(java.util.Locale.ROOT))
                    }
                    ModSortOrder.MODIFIED -> state.installedMods.any { it.installedAt > 0 }
                    ModSortOrder.SIZE -> state.installedMods.any { it.fileSize > 0 }
                    else -> true
                }
            }
            Text(if (hasKnown) "Unknown values appear last. No disk scan."
                else "No recorded values in this catalog yet; showing name order.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
