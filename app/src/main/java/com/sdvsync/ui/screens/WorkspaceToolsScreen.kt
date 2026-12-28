package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModSnapshot
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import org.koin.androidx.compose.koinViewModel

internal data class WorkspaceAction(val title: String, val onClick: () -> Unit)

/** Transitional native routes: expose existing, explicitly initiated workflows without
 * pretending future collections/Steam interfaces are already implemented. */
@Composable
internal fun WorkspaceToolsScreen(tab: WorkspaceTab, description: String, actions: List<WorkspaceAction>,
                                  content: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxSize().background(Dark.Background).verticalScroll(rememberScrollState())
        .padding(18.dp).testTag("cbwork01.content.${tab.name.lowercase(java.util.Locale.ROOT)}"),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tab.title, style = MaterialTheme.typography.headlineMedium, color = Dark.Ink)
        Text(description, color = Dark.Muted, style = MaterialTheme.typography.bodyMedium)
        actions.forEach { action ->
            OutlinedButton(onClick = action.onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(action.title)
            }
        }
        content()
    }
}

@Composable
internal fun WorkspaceHealthScreen(model: ModManagerViewModel = koinViewModel()) {
    var panel by remember { mutableStateOf<Int?>(null) }
    panel?.let { tab -> ModHealthDialog(model, tab, onClose = { panel = null }) }
    WorkspaceToolsScreen(WorkspaceTab.HEALTH, "Inspect the local library only when requested.", listOf(
        WorkspaceAction("Installed mod health") { panel = 0 },
        WorkspaceAction("Analyze SMAPI log") { panel = 1 },
        WorkspaceAction("Review dependencies") { panel = 2 },
        WorkspaceAction("Inspect conflicts") { panel = 3 }
    ))
}

@Composable
internal fun WorkspaceModBackupsScreen(model: ModManagerViewModel = koinViewModel()) {
    val state by model.state.collectAsState()
    var confirm by remember { mutableStateOf<ModSnapshot?>(null) }
    LaunchedEffect(model) { model.refreshRetainedSnapshots() }
    LaunchedEffect(state.importMessage) {
        if (state.importMessage != null) model.refreshRetainedSnapshots()
    }
    confirm?.let { snapshot ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("Restore mod snapshot?") },
            text = { Text("This replaces the current ${snapshot.folder} folder. A backup of the current version is created first.") },
            confirmButton = { TextButton(onClick = {
                confirm = null
                model.restoreRetainedSnapshot(snapshot.id)
            }) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
    WorkspaceToolsScreen(WorkspaceTab.MOD_BACKUPS, "Retained pre-install mod snapshots.",
        listOf(WorkspaceAction("Refresh snapshots") { model.refreshRetainedSnapshots() })) {
        state.importMessage?.let { Text(it, color = Dark.Ink) }
        if (state.snapshots.isEmpty()) Text("No retained mod snapshots", color = Dark.Muted)
        state.snapshots.forEach { snapshot ->
            OutlinedButton(onClick = { confirm = snapshot }, modifier = Modifier.fillMaxWidth()) {
                Text("Restore ${snapshot.folder} (${snapshot.id.take(8)})")
            }
        }
    }
}

@Composable
internal fun WorkspaceCollectionsScreen() {
    val context = LocalContext.current
    WorkspaceToolsScreen(WorkspaceTab.COLLECTIONS,
        "Browse curated mod collections on Nexus. Native collection management is not available yet.",
        listOf(WorkspaceAction("Browse Nexus collections in browser") {
            try {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://www.nexusmods.com/games/stardewvalley/collections")))
            } catch (_: android.content.ActivityNotFoundException) {
                android.widget.Toast.makeText(context, "No browser available", android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: SecurityException) {
                android.widget.Toast.makeText(context, "Browser launch blocked", android.widget.Toast.LENGTH_SHORT).show()
            }
        }))
}
