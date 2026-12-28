package com.sdvsync.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sdvsync.ui.policy.Workspace
import com.sdvsync.ui.policy.WorkspaceNavigationPolicy
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark

/** One switcher for the whole app; no workspace-specific service is acquired here. */
@Composable
fun WorkspaceTopBar(active: Workspace?, globalTitle: String,
                    onSelect: (Workspace) -> Unit, onQueue: () -> Unit,
                    onSettings: () -> Unit, onOverview: () -> Unit,
                    onOperations: () -> Unit, onInstallations: () -> Unit, onCheckUpdates: () -> Unit = {}) {
    var expanded by remember { mutableStateOf(false) }
    Surface(color = Dark.Paper, modifier = Modifier.fillMaxWidth().testTag("cbwork01.shell.top")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { expanded = true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("cbwork01.switcher")) {
                    Text((active?.title ?: globalTitle) + " ▾", color = Dark.Ink,
                        style = MaterialTheme.typography.titleSmall)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    Workspace.entries.forEach { workspace ->
                        DropdownMenuItem(text = { Text(workspace.title) },
                            modifier = Modifier.testTag("cbwork01.workspace.${workspace.key}"),
                            onClick = { expanded = false; onSelect(workspace) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Overview") },
                        modifier = Modifier.testTag("cbwork01.global.overview"),
                        onClick = { expanded = false; onOverview() })
                    DropdownMenuItem(text = { Text("Game installations") },
                        modifier = Modifier.testTag("cbwork01.global.installations"),
                        onClick = { expanded = false; onInstallations() })
                    DropdownMenuItem(text = { Text("Check app updates") },
                        onClick = { expanded = false; onCheckUpdates() })
                    DropdownMenuItem(text = { Text("Operation center") },
                        modifier = Modifier.testTag("cbwork01.global.operations"),
                        onClick = { expanded = false; onOperations() })
                }
            }
            TextButton(onClick = onQueue,
                modifier = Modifier.heightIn(min = 48.dp).testTag("cbwork01.global.downloads")) {
                Text("Queue", color = Dark.Forest)
            }
            TextButton(onClick = onOperations, contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.heightIn(min = 48.dp).testTag("cbwork07.global.activity")) {
                Text("Activity", color = Dark.Forest)
            }
            TextButton(onClick = onSettings,
                modifier = Modifier.heightIn(min = 48.dp).testTag("cbwork01.global.settings")) {
                Text("More", color = Dark.Forest)
            }
        }
    }
}

/** Only the active workplace's five tabs are rendered; stable accessible semantics. */
@Composable
fun WorkspaceBottomBar(selected: WorkspaceTab, onSelect: (WorkspaceTab) -> Unit) {
    Surface(color = Dark.Paper, modifier = Modifier.fillMaxWidth().testTag("cinderbox.shell.bottomnav")) {
        Column {
            HorizontalDivider(color = Dark.Line)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup()
                .padding(horizontal = 4.dp, vertical = 4.dp)) {
                WorkspaceNavigationPolicy.tabs(selected.workspace).forEach { tab ->
                    val active = tab == selected
                    Surface(color = if (active) Dark.Mint else Dark.Paper,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp)
                            .testTag(tab.testTag)
                            .selectable(selected = active, role = Role.Tab) { onSelect(tab) }) {
                        Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 2.dp),
                            contentAlignment = Alignment.Center) {
                            Text(tab.title, color = if (active) Dark.Forest else Dark.Muted,
                                textAlign = TextAlign.Center, maxLines = 2,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}
