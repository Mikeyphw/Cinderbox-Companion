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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdvsync.ui.policy.PrimaryDestination
import com.sdvsync.ui.policy.PrimaryNavigationPolicy
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark

/** One compact toolbar. Non-primary routes are contextual actions, never competing bottom tabs. */
@Composable
fun PrimaryTopBar(active: PrimaryDestination?, currentRoute: String?,
                  onTool: (WorkspaceTab) -> Unit, onQueue: () -> Unit,
                  onSettings: () -> Unit, onOverview: () -> Unit,
                  onOperations: () -> Unit, onInstallations: () -> Unit,
                  onCheckUpdates: () -> Unit) {
    // Close the menu on a destination change rather than showing tools for the preceding screen.
    var expanded by remember(currentRoute) { mutableStateOf(false) }
    Surface(color = Dark.Background, modifier = Modifier.fillMaxWidth().testTag("cbwork01.shell.top")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            .testTag("cbfinal.route.${currentRoute.orEmpty()}"),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Cinderbox", color = Dark.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onQueue,
                modifier = Modifier.size(48.dp).testTag("cbwork01.global.downloads")) {
                Icon(Icons.Outlined.Download, contentDescription = "Downloads", tint = Dark.Ink)
            }
            IconButton(onClick = onOperations,
                modifier = Modifier.size(48.dp).testTag("cbwork07.global.activity")) {
                Icon(Icons.Outlined.History, contentDescription = "Activity", tint = Dark.Ink)
            }
            IconButton(onClick = onSettings,
                modifier = Modifier.size(48.dp).testTag("cbwork01.global.settings")) {
                Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = Dark.Ink)
            }
            Box {
                IconButton(onClick = { expanded = true },
                    modifier = Modifier.size(48.dp).testTag("cbfinal.tools")) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = active?.let { "${it.title} tools" } ?: "More tools",
                        tint = Dark.Ink)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
                    modifier = Modifier.testTag("cbfinal.tools.menu")) {
                    active?.let { section ->
                        PrimaryNavigationPolicy.tools(section).forEach { tab ->
                            DropdownMenuItem(
                                text = { Text(if (tab == WorkspaceTab.ACCOUNT) "Steam account" else tab.title) },
                                leadingIcon = { Icon(toolIcon(tab), contentDescription = null) },
                                trailingIcon = if (currentRoute == tab.route) {
                                    { Icon(Icons.Outlined.Check, contentDescription = "Current") }
                                } else null,
                                modifier = Modifier.testTag(tab.testTag).semantics { selected = currentRoute == tab.route },
                                onClick = { expanded = false; onTool(tab) })
                        }
                    }
                    DropdownMenuItem(text = { Text("Overview") },
                        leadingIcon = { Icon(Icons.Outlined.Home, contentDescription = null) },
                        modifier = Modifier.testTag("cbwork01.global.overview"),
                        onClick = { expanded = false; onOverview() })
                    DropdownMenuItem(text = { Text("Game installations") },
                        leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                        modifier = Modifier.testTag("cbwork01.global.installations"),
                        onClick = { expanded = false; onInstallations() })
                    DropdownMenuItem(text = { Text("Check app updates") },
                        leadingIcon = { Icon(Icons.Outlined.SystemUpdate, contentDescription = null) },
                        onClick = { expanded = false; onCheckUpdates() })
                }
            }
        }
    }
}

/** The same five accessible icon-only targets remain visible on every main-shell page. */
@Composable
fun PrimaryBottomBar(selected: PrimaryDestination?, onSelect: (PrimaryDestination) -> Unit) {
    Surface(color = Dark.Background, modifier = Modifier.fillMaxWidth().testTag("cinderbox.shell.bottomnav")) {
        BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding()
            .selectableGroup().padding(vertical = 4.dp)) {
            val columns = PrimaryNavigationPolicy.columns(maxWidth.value)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PrimaryDestination.entries.chunked(columns).forEach { destinations ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        destinations.forEach { destination ->
                            val active = destination == selected
                            Box(Modifier.weight(1f).heightIn(min = 52.dp)
                                .testTag(destination.testTag)
                                .selectable(selected = active, role = Role.Tab) { onSelect(destination) },
                                contentAlignment = Alignment.Center) {
                                Surface(color = if (active) Dark.Mint else Dark.Background,
                                    shape = RoundedCornerShape(18.dp)) {
                                    Box(Modifier.size(width = 48.dp, height = 40.dp),
                                        contentAlignment = Alignment.Center) {
                                        Icon(primaryIcon(destination), contentDescription = destination.title,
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

private fun primaryIcon(destination: PrimaryDestination): ImageVector = when (destination) {
    PrimaryDestination.GAME -> Icons.Outlined.SportsEsports
    PrimaryDestination.MODS -> Icons.Outlined.Extension
    PrimaryDestination.DISCOVER -> Icons.Outlined.Explore
    PrimaryDestination.SAVES -> Icons.Outlined.Save
    PrimaryDestination.CONSOLE -> Icons.Outlined.Terminal
}

private fun toolIcon(tab: WorkspaceTab): ImageVector = when (tab) {
    WorkspaceTab.PROFILES -> Icons.Outlined.Layers
    WorkspaceTab.UPDATES -> Icons.Outlined.SystemUpdate
    WorkspaceTab.HEALTH -> Icons.Outlined.HealthAndSafety
    WorkspaceTab.MOD_BACKUPS, WorkspaceTab.SAVE_BACKUPS -> Icons.Outlined.Inventory2
    WorkspaceTab.SEARCH -> Icons.Outlined.Search
    WorkspaceTab.CATEGORIES -> Icons.Outlined.Category
    WorkspaceTab.COLLECTIONS -> Icons.Outlined.CollectionsBookmark
    WorkspaceTab.SAVED -> Icons.Outlined.BookmarkBorder
    WorkspaceTab.CLOUD -> Icons.Outlined.Cloud
    WorkspaceTab.ACCOUNT -> Icons.Outlined.AccountCircle
    WorkspaceTab.LIBRARY -> primaryIcon(PrimaryDestination.MODS)
    WorkspaceTab.EXPLORE -> primaryIcon(PrimaryDestination.DISCOVER)
    WorkspaceTab.SAVES -> primaryIcon(PrimaryDestination.SAVES)
    WorkspaceTab.GAME_FILES -> primaryIcon(PrimaryDestination.GAME)
}
