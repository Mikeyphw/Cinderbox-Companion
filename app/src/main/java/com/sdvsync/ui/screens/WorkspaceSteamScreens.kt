package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.sdvsync.steam.AuthState
import com.sdvsync.steam.ConnectionState
import com.sdvsync.steam.SteamAuthenticator
import com.sdvsync.steam.SteamClientManager
import com.sdvsync.steam.SteamSessionStore
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.BackupListViewModel
import java.io.File
import org.koin.compose.koinInject

/** Native save backup index; preserves the same retained-snapshot write/verify/rollback implementation. */
@Composable
internal fun WorkspaceSaveBackupsScreen(model: BackupListViewModel, requestedSave: String?,
                                         onClearSelection: () -> Unit, onOpenSaves: () -> Unit) {
    val index by model.workspaceIndex.collectAsState()
    val detail by model.state.collectAsState()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var confirmRestore by remember { mutableStateOf<File?>(null) }
    var confirmCreate by remember { mutableStateOf(false) }
    var confirmationSave by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(requestedSave) {
        if (requestedSave != null) {
            selected = requestedSave
            onClearSelection()
        }
    }
    LifecycleResumeEffect(model) {
        model.loadWorkspaceIndex()
        onPauseOrDispose {}
    }
    LaunchedEffect(selected, detail.isRestoring) {
        if (!detail.isRestoring && selected != detail.saveFolderName)
            selected?.let(model::loadBackups)
    }
    val name = selected
    val group = index.groups.singleOrNull { it.name == name }
    val matches = name != null && detail.saveFolderName == name
    val mayWrite = matches && !detail.isLoading && !detail.isRestoring && detail.error == null &&
        !index.loading && index.error == null && index.localKnown && group?.localPresent == true
    val restore = confirmRestore
    val confirmationMatches = confirmationSave == name && (restore == null || detail.backups.any { it.backupDir == restore })
    if (confirmCreate || restore != null) {
        var stopped by remember(name, restore, confirmCreate) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { confirmRestore = null; confirmCreate = false },
            title = { Text(if (restore == null) "Create local backup?" else "Restore selected backup?") },
            text = { Column {
                Text(if (restore == null) "Retain a snapshot of $name. The configured retention limit applies."
                    else "Restore $name from ${restore.name}. Current save data is backed up before writing; read-back verification and rollback are retained.")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(stopped, { stopped = it })
                    Text("The game is fully closed")
                }
            } },
            confirmButton = { TextButton(enabled = stopped && mayWrite && confirmationMatches, onClick = {
                if (name != null && mayWrite && confirmationMatches) {
                    if (restore != null) model.restoreBackup(restore, stopped)
                    else model.createWorkspaceBackup(name, stopped)
                }
                confirmRestore = null
                confirmCreate = false
            }) { Text(if (restore == null) "Create backup" else "Restore") } },
            dismissButton = { TextButton(onClick = { confirmRestore = null; confirmCreate = false }) { Text("Cancel") } })
    }
    LazyColumn(Modifier.fillMaxSize().background(Dark.Background).testTag("cbwork06.save-backups"),
        contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(if (name == null) "Save backups" else name, color = Dark.Ink, style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (name != null) IconButton(enabled = !detail.isRestoring, onClick = { selected = null }) { Icon(Icons.Outlined.ArrowBack, "All saves") }
                IconButton(enabled = !index.loading && !detail.isRestoring, onClick = {
                    model.loadWorkspaceIndex()
                    name?.let(model::loadBackups)
                }) { Icon(Icons.Outlined.Refresh, "Refresh backups") }
                if (name == null) TextButton(onClick = onOpenSaves) { Text("Local saves") }
            }
            if (index.loading || (matches && (detail.isLoading || detail.isRestoring))) LinearProgressIndicator(Modifier.fillMaxWidth())
            index.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!index.localKnown && !index.loading) Text("Local presence could not be confirmed. Restore and creation are unavailable.", color = Dark.Warn)
            if (name == null) TextField(search, { search = it.take(120) }, singleLine = true, colors = com.sdvsync.ui.components.flatFieldColors(),
                label = { Text("Find save or backup") }, modifier = Modifier.fillMaxWidth())
            else if (matches) {
                detail.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                detail.restoreResult?.let { message ->
                    Text(message, color = Dark.Ink)
                    TextButton(onClick = model::clearRestoreResult) { Text("Dismiss") }
                }
                detail.currentMetadata?.let { Text("${it.farmerName} · ${it.displayDate}", color = Dark.Muted) }
                Button(enabled = mayWrite, onClick = { confirmationSave = name; confirmCreate = true },
                    modifier = Modifier.testTag("cbwork06.backups.create")) { Text("Create backup") }
                if (group?.localPresent != true && !index.loading)
                    Text("A readable current local save is required for safe restoration. Retained backups remain available for inspection.", color = Dark.Warn)
            }
        }
        if (name == null) {
            val visible = index.groups.filter { it.name.contains(search.trim(), true) }
            if (visible.isEmpty() && !index.loading && index.error == null)
                item { ModsPanel("No saves or retained backups listed", "Check local access or refresh.") }
            items(visible, key = { it.name }) { row ->
                WorkspaceActionRow(Icons.Outlined.Folder, row.name, "${row.retainedCount} retained snapshots · " +
                    if (row.localPresent) "Local save listed" else "Current save not confirmed",
                    onClick = { selected = row.name })
            }
        } else if (matches) {
            if (detail.backups.isEmpty() && !detail.isLoading && detail.error == null)
                item { ModsPanel("No retained snapshots", "Create a backup of the local save or review sync.") }
            items(detail.backups, key = { it.backupDir.name }) { backup ->
                WorkspaceSection {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(backup.timestamp, style = MaterialTheme.typography.titleMedium)
                        Text("${backup.fileCount} files · ${android.text.format.Formatter.formatFileSize(androidx.compose.ui.platform.LocalContext.current, backup.totalSize)}")
                        backup.metadata?.let { Text("${it.farmerName} · ${it.displayDate}") }
                        TextButton(enabled = mayWrite, onClick = { confirmationSave = name; confirmRestore = backup.backupDir },
                            modifier = Modifier.testTag("cbwork06.backups.restore")) { Text("Review restore") }
                    }
                }
            }
        }
    }
}

/** Only local session status and the existing explicit login/logout lifecycle. Never exposes tokens. */
@Composable
internal fun WorkspaceSteamAccountScreen(onConnect: () -> Unit, onOpenCloud: () -> Unit,
    authenticator: SteamAuthenticator = koinInject(),
    client: SteamClientManager = koinInject(), session: SteamSessionStore = koinInject()) {
    val auth by authenticator.authState.collectAsState()
    val connection by client.connectionState.collectAsState()
    val loggedIn = connection == ConnectionState.LOGGED_IN
    val remembered = runCatching { session.hasSession() }.getOrDefault(false)
    val account = runCatching { session.username }.getOrNull()?.take(100)
    var confirmLogout by remember { mutableStateOf(false) }
    if (confirmLogout) AlertDialog(onDismissRequest = { confirmLogout = false },
        title = { Text("Disconnect and forget Steam session?") },
        text = { Text("Removes locally remembered Steam credentials and stops the Steam connection. Local saves and backups remain on this device.") },
        confirmButton = { TextButton(onClick = { confirmLogout = false; authenticator.logout() }) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { confirmLogout = false }) { Text("Cancel") } })
    LazyColumn(Modifier.fillMaxSize().background(Dark.Background).testTag("cbwork06.account"),
        contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text("Steam account", color = Dark.Ink, style = MaterialTheme.typography.headlineSmall)
            val status = when {
                loggedIn -> "Connected"
                auth is AuthState.Error -> "Sign-in needs attention"
                connection == ConnectionState.CONNECTING || connection == ConnectionState.CONNECTED -> "Connecting"
                connection == ConnectionState.DISCONNECTING -> "Disconnecting"
                else -> "Not connected"
            }
            WorkspaceSection {
                Text(status, color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
                Text(if (remembered) "A Steam session is remembered on this device." else "Steam sign-in is optional.", color = Dark.Muted)
                if (account != null && (remembered || loggedIn)) Text(account, color = Dark.Ink)
                Text("Connection alone does not verify cloud availability or game ownership.", color = Dark.Muted)
                if (loggedIn) Button(onClick = onOpenCloud, modifier = Modifier.fillMaxWidth()) { Text("Open Steam Cloud") }
                else Button(onClick = onConnect, modifier = Modifier.fillMaxWidth().testTag("cbwork06.account.connect")) {
                    Text("Connect Steam")
                }
                if (remembered || loggedIn || connection == ConnectionState.CONNECTING || connection == ConnectionState.CONNECTED)
                    OutlinedButton(onClick = { confirmLogout = true }, modifier = Modifier.fillMaxWidth().testTag("cbwork06.account.logout"), border = null) {
                        Text("Disconnect and forget session")
                    }
            }
        }
    }
}
