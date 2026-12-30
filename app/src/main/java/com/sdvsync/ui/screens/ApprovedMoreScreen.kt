package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sdvsync.BuildConfig
import com.sdvsync.ui.components.CinderboxBrandTopBar
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.SettingsState
import com.sdvsync.ui.viewmodels.SettingsViewModel
import org.koin.androidx.compose.koinViewModel

/** UX-06 local-first settings landing. All sensitive actions live in explicit secondary routes. */
@Composable
fun ApprovedMoreScreen(
    onConnectSteam: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenOperationCenter: () -> Unit,
    onOpenInstallationHealth: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenFileAccess: () -> Unit = {},
    viewModel: SettingsViewModel = koinViewModel(),
    onOpenStorageSettings: () -> Unit = onOpenSettings,
    onOpenSaveSettings: () -> Unit = onOpenSettings,
    onOpenAppSettings: () -> Unit = onOpenSettings,
    onOpenNexus: () -> Unit = onOpenSettings,
    onOpenAccount: () -> Unit = onOpenSettings,
    onOpenModSettings: () -> Unit = onOpenSettings
) {
    val state by viewModel.state.collectAsState()
    // Read current settings and provider status. This UI never requests elevated permissions.
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) { viewModel.loadLocal(); onPauseOrDispose {} }
    ApprovedMoreContent(
        state = state,
        onConnectSteam = onConnectSteam,
        onOpenSettings = onOpenSettings,
        onOpenOperationCenter = onOpenOperationCenter,
        onOpenInstallationHealth = onOpenInstallationHealth,
        onOpenHelp = onOpenHelp,
        onOpenAbout = onOpenAbout,
        onOpenFileAccess = onOpenFileAccess, onOpenStorageSettings = onOpenStorageSettings,
        onOpenSaveSettings = onOpenSaveSettings, onOpenAppSettings = onOpenAppSettings,
        onOpenNexus = onOpenNexus, onOpenAccount = onOpenAccount, onOpenModSettings = onOpenModSettings
    )
}

@Composable
private fun MoreSection(name: String) {
    Text(name, color = Dark.Ink,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp).semantics { heading() })
}

@Composable
private fun MoreActionRow(icon: ImageVector, title: String, description: String, status: String? = null,
                          positive: Boolean = false, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(tag).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = Dark.Forest, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleSmall)
            Text(status ?: description, color = if (positive) Dark.Forest else Dark.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = Dark.Muted, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun ApprovedMoreContent(
    state: SettingsState,
    onConnectSteam: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenOperationCenter: () -> Unit,
    onOpenInstallationHealth: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenFileAccess: () -> Unit = {},
    onOpenStorageSettings: () -> Unit = onOpenSettings,
    onOpenSaveSettings: () -> Unit = onOpenSettings,
    onOpenAppSettings: () -> Unit = onOpenSettings,
    onOpenNexus: () -> Unit = onOpenSettings,
    onOpenAccount: () -> Unit = onOpenSettings,
    onOpenModSettings: () -> Unit = onOpenSettings
) {
    Column(Modifier.fillMaxSize().testTag("cinderbox.screen.more").background(Dark.Background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", color = Dark.Ink, style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClick = onOpenAbout, modifier = Modifier.testTag("cinderbox.more.about")) {
                Icon(Icons.Outlined.Info, "About Cinderbox")
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            MoreSection("Accounts")
            WorkspaceActionRow(Icons.Outlined.Cloud, "Steam account",
                if (state.isLoggedIn) "Connected" else "Not connected · Local mode",
                "cinderbox.more.steam-action", if (state.isLoggedIn) onOpenAccount else onConnectSteam)
            MoreActionRow(Icons.Outlined.Key, "Nexus Mods", "API key",
                if (state.hasNexusApiKey) "Key saved" else "Not configured",
                state.hasNexusApiKey, "cinderbox.more.nexus", onOpenNexus)
            MoreSection("Storage")
            MoreActionRow(Icons.Outlined.Folder, "File access", "Inspect destination access",
                "Inspect", tag = "cinderbox.more.file-access", onClick = onOpenFileAccess)
            MoreActionRow(Icons.Outlined.Security, "Shizuku", "Optional privileged file access",
                when {
                    !state.shizukuInstalled -> "Not installed"
                    state.shizukuRunning && state.shizukuPermissionGranted -> "Permission granted"
                    state.shizukuRunning -> "No permission"
                    else -> "Not running"
                }, state.shizukuRunning && state.shizukuPermissionGranted, "cinderbox.more.shizuku", onOpenStorageSettings)
            MoreActionRow(Icons.Outlined.Build, "Root access", "Explicit opt-in only",
                if (state.preferredStrategy.equals("root", true)) "Selected provider" else if (state.hasRoot) "Available, not selected" else "Not selected",
                false, "cinderbox.more.root", onOpenStorageSettings)
            MoreSection("Preferences")
            MoreActionRow(Icons.Outlined.Save, "Saves & backups", "Retention and cloud synchronization",
                tag = "cinderbox.more.sync", onClick = onOpenSaveSettings)
            MoreActionRow(Icons.Outlined.FileDownload, "Mod downloads", "Archive approval and browser handoff",
                tag = "cbfinal10.settings.downloads", onClick = onOpenModSettings)
            MoreActionRow(Icons.Outlined.Notifications, "App preferences", "Updates, notifications and diagnostics",
                tag = "cinderbox.more.notifications", onClick = onOpenAppSettings)
            MoreSection("Support")
            MoreActionRow(Icons.Outlined.History, "Operation center", "Downloads, transfers and recovery",
                tag = "cinderbox.more.operations", onClick = onOpenOperationCenter)
            MoreActionRow(Icons.Outlined.VerifiedUser, "Installation health", "Inspect game, loader and permissions",
                tag = "cinderbox.more.health", onClick = onOpenInstallationHealth)
            MoreActionRow(Icons.Outlined.HelpOutline, "Help & safety", "Guides and important cautions",
                tag = "cinderbox.more.help", onClick = onOpenHelp)
            MoreActionRow(Icons.Outlined.Info, "About Cinderbox", "Version and safety information",
                tag = "cinderbox.more.about-row", onClick = onOpenAbout)
            MoreActionRow(Icons.Outlined.Tune, "All settings", "Game mode, accounts and advanced controls",
                tag = "cinderbox.more.advanced", onClick = onOpenSettings)
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Lightweight UX-06 deep destinations; full support/help flows remain later UX milestones. */
@Composable
fun ApprovedMoreInfoScreen(topic: String, onBack: () -> Unit) {
    val about = topic == "about"
    Column(Modifier.fillMaxSize().background(Dark.Background)
        .testTag(if (about) "cinderbox.screen.more-about" else "cinderbox.screen.more-help")
        .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)) {
        WorkspacePageBar(if (about) "About Cinderbox" else "Help & safety", onBack)
        if (about) {
            Text("Cinderbox Companion · v${BuildConfig.VERSION_NAME}", color = Dark.Muted)
            Text("The approved dark theme is fixed. Device qualification, release publication and automatic device installation remain separately gated.",
                color = Dark.Muted)
        } else {
            Text("You can browse local saves and mods without a Steam account.", color = Dark.Muted)
            Text("Steam authentication is optional. A connection does not automatically authorize game downloads or cloud synchronization.",
                color = Dark.Muted)
            Text("Nexus, Root, Shizuku and storage permissions must be configured explicitly in advanced settings. Explicit file actions validate changes and stop for conflicts when needed.",
                color = Dark.Muted)
            Text("Installed files and manifest dependencies are not proof of Android runtime compatibility.",
                color = Dark.Muted)
        }
    }
}
