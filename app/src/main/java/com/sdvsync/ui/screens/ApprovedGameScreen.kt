package com.sdvsync.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.sdvsync.local.M23InstallationDiscovery
import com.sdvsync.ui.policy.R43DDestinationPresentation
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.GameDownloadViewModel
import org.koin.androidx.compose.koinViewModel

/**
 * UX-03: the approved native dark Game tab. Data comes from read-only discovery,
 * NOT from demo inventory or Steam entitlement inference. This component never
 * performs downloads, chooses filesystem destinations, or authorizes game writes.
 * The existing setup screen remains reachable behind a deliberate navigation.
 */
@Composable
fun ApprovedGameScreen(
    isSteamConnected: Boolean,
    onConnectSteam: () -> Unit,
    onOpenInstallationHealth: () -> Unit,
    onOpenGameSetup: () -> Unit,
    onOpenOperationCenter: () -> Unit,
    onOpenSmapi: () -> Unit = {},
    onOpenRecovery: () -> Unit = {},
    viewModel: GameDownloadViewModel = koinViewModel(),
    workspaceMode: Boolean = false,
    onFixAccess: () -> Unit = onOpenInstallationHealth
) {
    val state by viewModel.state.collectAsState()
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshInstalledVersions()
        viewModel.refreshSelectedDirectoryHealth()
        viewModel.refreshProtectedUpdateStatus()
        onPauseOrDispose {}
    }
    val location = R43DDestinationPresentation.from(
        state.fixedDestinationCode, state.primaryGameStatus, state.protectedUpdateStatus)
    val gameFound = state.primaryGameStatus == M23InstallationDiscovery.Status.CANDIDATE_UNVERIFIED
    val smapiFound = state.primarySmapiStatus == M23InstallationDiscovery.Status.CANDIDATE_UNVERIFIED

    Column(Modifier.fillMaxSize().background(Dark.Background).testTag("cinderbox.screen.game")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Game", color = Dark.Ink, style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f).semantics { heading() })
            IconButton(onClick = onOpenOperationCenter, modifier = Modifier.testTag("cinderbox.game.activity")) {
                Icon(Icons.Outlined.History, "Operation center")
            }
            IconButton(onClick = {
                viewModel.refreshInstalledVersions()
                viewModel.refreshSelectedDirectoryHealth()
                viewModel.refreshProtectedUpdateStatus()
            }, modifier = Modifier.testTag("cbwork06.game.refresh")) { Icon(Icons.Outlined.Refresh, "Refresh local checks") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)).background(Dark.Paper2)
                    .testTag("cinderbox.game.cover"), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.SportsEsports, null, modifier = Modifier.size(34.dp), tint = Dark.Forest)
                }
                Column(Modifier.weight(1f)) {
                    Text("Stardew Valley", color = Dark.Ink, style = MaterialTheme.typography.headlineSmall)
                    Text(if (gameFound) "Local installation candidate · Not verified"
                        else "Direct file check · ${R43DDestinationPresentation.installedLabel(state.primaryGameStatus)}",
                        color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(location.title, color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
            Text(location.detail, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            com.sdvsync.ui.components.LocalFolderAccessPanel(
                destination = com.sdvsync.local.LocalFolderReadPolicy.Destination.GAME_FILES,
                onFixAccess = onFixAccess, onRetryDirect = viewModel::refreshSelectedDirectoryHealth,
                compact = true)
            Button(onClick = if (isSteamConnected) onOpenGameSetup else onConnectSteam,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("cinderbox.game.download-action")) {
                Icon(Icons.Outlined.FileDownload, null); Spacer(Modifier.width(8.dp))
                Text(if (isSteamConnected) "Review download requirements" else "Connect Steam to download")
            }
            Text(if (isSteamConnected) "Game entitlement, access and storage still require verification."
                else "Steam is optional for local saves and mods.", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            GameSection("Installation")
            WorkspaceActionRow(Icons.Outlined.VerifiedUser, "Installation health",
                "Inspect existing files and version evidence", onClick = onOpenInstallationHealth)
            WorkspaceActionRow(Icons.Outlined.Terminal, "SMAPI & game support",
                if (smapiFound) "Found, not verified" else "Check required", onClick = onOpenSmapi)
            WorkspaceActionRow(Icons.Outlined.Restore, "Setup & recovery",
                "Existing game files, saves and mods remain protected.", onClick = onOpenRecovery)
            WorkspaceActionRow(Icons.Outlined.Tune, "Advanced game setup",
                "Branch, platform and protected deployment", onClick = onOpenGameSetup)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun GameSection(text: String) {
    Text(text, color = Dark.Ink, style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() })
}
