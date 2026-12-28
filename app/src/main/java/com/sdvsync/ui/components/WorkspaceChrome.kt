package com.sdvsync.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sdvsync.ui.policy.Workspace
import com.sdvsync.ui.policy.WorkspaceNavigationPolicy
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.policy.WorkspaceLayoutPolicy
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark

/** One switcher for the whole app; no workspace-specific service is acquired here. */
@Composable
fun WorkspaceTopBar(active: Workspace?, globalTitle: String,
                    onSelect: (Workspace) -> Unit, onQueue: () -> Unit,
                    onSettings: () -> Unit, onOverview: () -> Unit,
                    onOperations: () -> Unit, onInstallations: () -> Unit, onCheckUpdates: () -> Unit = {}, onConsole: () -> Unit = {}) {
    var expanded by remember { mutableStateOf(false) }
    val switcher: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
                TextButton(onClick = { expanded = true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("cbwork01.switcher"),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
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
    }
    val globalActions: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onQueue,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("cbwork01.global.downloads")) {
                Icon(Icons.Outlined.Download, contentDescription = "Queue", tint = Dark.Ink)
            }
            IconButton(onClick = onOperations,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("cbwork07.global.activity")) {
                Icon(Icons.Outlined.History, contentDescription = "Activity", tint = Dark.Ink)
            }
            IconButton(onClick = onConsole,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("cbfinal.console")) {
                Icon(Icons.Outlined.Terminal, contentDescription = "SMAPI console", tint = Dark.Ink)
            }
            IconButton(onClick = onSettings,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("cbwork01.global.settings")) {
                Icon(Icons.Outlined.Settings, contentDescription = "More", tint = Dark.Ink)
            }
        }
    }
    Surface(color = Dark.Paper, modifier = Modifier.fillMaxWidth().testTag("cbwork01.shell.top")) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            val stacked = WorkspaceLayoutPolicy.stackTopBar(maxWidth.value, LocalDensity.current.fontScale)
            if (stacked) Column(Modifier.fillMaxWidth().testTag("cbwork08.shell.stacked")) {
                switcher(Modifier.fillMaxWidth())
                globalActions(Modifier.fillMaxWidth())
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                switcher(Modifier.weight(1f))
                globalActions(Modifier.weight(1f))
            }
        }
    }
}

/** Only the active workplace's five tabs are rendered; stable accessible semantics. */
@Composable
fun WorkspaceBottomBar(selected: WorkspaceTab, onSelect: (WorkspaceTab) -> Unit) {
    Surface(color = Dark.Paper, modifier = Modifier.fillMaxWidth().testTag("cinderbox.shell.bottomnav")) {
        Column {
            BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding()
                .selectableGroup().padding(horizontal = 4.dp, vertical = 4.dp)) {
                val columns = WorkspaceLayoutPolicy.tabColumns(maxWidth.value, LocalDensity.current.fontScale)
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WorkspaceNavigationPolicy.tabs(selected.workspace).chunked(columns).forEach { tabs ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            tabs.forEach { tab ->
                                val active = tab == selected
                                Surface(color = if (active) Dark.Mint else Dark.Paper,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                        .testTag(tab.testTag)
                                        .selectable(selected = active, role = Role.Tab) { onSelect(tab) }) {
                                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 3.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.Center) {
                                        Icon(workspaceIcon(tab), contentDescription = tab.title,
                                            tint = if (active) Dark.Forest else Dark.Muted,
                                            modifier = Modifier.size(24.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Stable per-destination icon mapping; the semantic label stays available to TalkBack. */
private fun workspaceIcon(tab: WorkspaceTab): ImageVector = when (tab) {
    WorkspaceTab.LIBRARY -> Icons.Outlined.Folder
    WorkspaceTab.PROFILES -> Icons.Outlined.Layers
    WorkspaceTab.UPDATES -> Icons.Outlined.SystemUpdate
    WorkspaceTab.HEALTH -> Icons.Outlined.HealthAndSafety
    WorkspaceTab.MOD_BACKUPS -> Icons.Outlined.Inventory2
    WorkspaceTab.EXPLORE -> Icons.Outlined.Explore
    WorkspaceTab.SEARCH -> Icons.Outlined.Search
    WorkspaceTab.CATEGORIES -> Icons.Outlined.Category
    WorkspaceTab.COLLECTIONS -> Icons.Outlined.CollectionsBookmark
    WorkspaceTab.SAVED -> Icons.Outlined.BookmarkBorder
    WorkspaceTab.SAVES -> Icons.Outlined.Save
    WorkspaceTab.CLOUD -> Icons.Outlined.Cloud
    WorkspaceTab.SAVE_BACKUPS -> Icons.Outlined.Inventory2
    WorkspaceTab.GAME_FILES -> Icons.Outlined.SportsEsports
    WorkspaceTab.ACCOUNT -> Icons.Outlined.AccountCircle
}
