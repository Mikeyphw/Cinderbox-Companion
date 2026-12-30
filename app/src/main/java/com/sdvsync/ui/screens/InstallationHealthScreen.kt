package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.sdvsync.local.InstallAssessment
import com.sdvsync.local.InstallHealth
import com.sdvsync.local.InstallationScanner
import com.sdvsync.local.InstallationSnapshot
import com.sdvsync.local.M23InstallationDiscovery
import com.sdvsync.BuildConfig
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.cinderbox.CinderboxLabBoundary
import com.sdvsync.installation.ExternalGameInstallationAdapter
import com.sdvsync.installation.GameInstallationAdapter
import com.sdvsync.installation.InstallationLocation
import org.koin.compose.koinInject
import com.sdvsync.download.VerifiedGameRepair
import kotlinx.coroutines.launch
import com.sdvsync.ui.components.R44BResponsiveColumn
import com.sdvsync.ui.components.R44BStatePanel
import com.sdvsync.ui.policy.R44BStateKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Read-only discovery plus explicitly requested, verified selective repair. */
@Composable
fun InstallationHealthScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("m4_local_install", android.content.Context.MODE_PRIVATE) }
    val managed: GameInstallationAdapter = koinInject()
    val managedGame = checkNotNull(managed.location(InstallationLocation.GAME)).path
    var selectedPath by remember { mutableStateOf(
        if (BuildConfig.CBNX_LAB) managedGame else
            prefs.getString("inspection_game_dir", null) ?: prefs.getString("game_dir", null) ?:
            File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                "StardewValley").path
    ) }
    var observedPath by remember { mutableStateOf(selectedPath) }
    var refresh by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<InstallationSnapshot?>(null) }
    val repairEngine = remember(context) { VerifiedGameRepair(context.filesDir) }
    val repairScope = rememberCoroutineScope()
    var repairTarget by remember { mutableStateOf(
        if (BuildConfig.CBNX_LAB) managedGame else
            prefs.getString("m10_repair_target", managedGame) ?: managedGame
    ) }
    var repairBusy by remember { mutableStateOf(false) }
    var repairMessage by remember { mutableStateOf("") }
    val recoveryPending = remember(refresh, repairBusy) { File(context.filesDir, "m10-game-repair.properties").exists() }
    LaunchedEffect(observedPath, refresh) {
        report = null
        report = withContext(Dispatchers.IO) {
            val packageState = CinderboxInstallationAdapter.observePackage(context)
            val inspected = ExternalGameInstallationAdapter(File(observedPath))
            // Lab never probes a user-supplied real game path.
            CinderboxLabBoundary.requirePrivate(File(observedPath))
            InstallationScanner.scan(inspected, packageState.installed, packageState.visibilityKnown)
        }
    }
    Scaffold(topBar = { WorkspacePageBar("Installation health", onBack) }) { padding ->
        R44BResponsiveColumn(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Text("Read-only checks. Detection is not cryptographic integrity verification.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Text("Managed installation: ${managed.displayName}", style = MaterialTheme.typography.titleMedium)
            Text("Mods: ${managed.location(InstallationLocation.MODS)?.path.orEmpty()}",
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            TextField(colors = com.sdvsync.ui.components.flatFieldColors(), value = selectedPath, onValueChange = { selectedPath = it },
                enabled = !BuildConfig.CBNX_LAB && !repairBusy, label = { Text("Game folder to inspect") },
                modifier = Modifier.fillMaxWidth())
            Text("Inspection only. This does not change where mods, saves or game downloads are managed.",
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                observedPath = selectedPath
                prefs.edit().putString("inspection_game_dir", selectedPath).apply()
                refresh++
            }) { Text("Rescan installations") }
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))
            Text("Repair existing game from verified Steam download",
                style = MaterialTheme.typography.titleMedium)
            Text("Source: the selected game folder above. It must match a completed Cinderbox " +
                "download integrity record. Repair never downloads or deletes unrelated files.",
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            TextField(colors = com.sdvsync.ui.components.flatFieldColors(), value = repairTarget, onValueChange = {
                repairTarget = it
                prefs.edit().putString("m10_repair_target", it).apply()
            }, enabled = !BuildConfig.CBNX_LAB && !repairBusy,
                label = { Text("Existing installation to repair") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Button(enabled = !repairBusy && selectedPath.isNotBlank() && repairTarget.isNotBlank(), onClick = {
                // Freeze the requested source and target before starting background work.
                val source = File(selectedPath)
                val target = File(repairTarget)
                repairBusy = true
                repairMessage = ""
                repairScope.launch {
                    try {
                        val count = withContext(Dispatchers.IO) {
                            CinderboxLabBoundary.requirePrivate(source)
                            CinderboxLabBoundary.requirePrivate(target)
                            repairEngine.repair(source, target) {
                                kotlinx.coroutines.runBlocking {
                                    check(managed.observeGameSession(context) != com.sdvsync.mods.GameSessionObservation.RUNNING) {
                                        "Close the game before repairing its files"
                                    }
                                }
                            }
                        }
                        repairMessage = if (count == 0) "Game files already match the verified source."
                            else "Repaired $count file(s); target-only files preserved."
                        refresh++
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        repairMessage = "Repair stopped: ${failure.message ?: "inspect recovery status"}"
                    } finally { repairBusy = false }
                }
            }) { Text(if (repairBusy) "Repairing verified files…" else "Repair game files") }
            if (recoveryPending) {
                Button(enabled = !repairBusy, onClick = {
                    repairBusy = true
                    repairScope.launch {
                        try {
                            val recovered = withContext(Dispatchers.IO) {
                                check(managed.observeGameSession(context) != com.sdvsync.mods.GameSessionObservation.RUNNING) {
                                    "Close the game before recovering game files"
                                }
                                repairEngine.recover()
                            }
                            repairMessage = if (recovered) "Interrupted repair recovered." else "Recovery blocked; inspect the retained files."
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (failure: Exception) { repairMessage = failure.message ?: "Recovery stopped" }
                        finally { repairBusy = false; refresh++ }
                    }
                }) { Text("Recover interrupted repair") }
            }
            if (repairMessage.isNotBlank()) {
                Text(repairMessage, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            report?.let { result ->
                HealthRow("Selected game directory", result.selectedGame)
                HealthRow("Cinderbox GameFiles", result.cinderboxGame)
                HealthRow("SMAPI", result.smapi)
                HealthRow("Cinderbox app", result.cinderboxApp)
                result.discovery?.let { inventory ->
                    Spacer(Modifier.height(12.dp))
                    Text("Game installation details", style = MaterialTheme.typography.titleMedium)
                    Text("No game, Steam, or SMAPI version is verified by filename detection. " +
                        "SAF, Root and Shizuku access require their own authorized provider checks.",
                        style = MaterialTheme.typography.bodySmall)
                    DiscoveryRow("Selected directory", inventory.selected)
                    DiscoveryRow("Cinderbox 0.8+", inventory.modern)
                    DiscoveryRow("Legacy pre-0.8", inventory.legacy)
                    DiscoveryRow("SMAPI internals", inventory.smapi)
                    if (inventory.layoutConflict) {
                        Text("Conflicting legacy and current layouts; automatic merging is forbidden.",
                            color = MaterialTheme.colorScheme.error)
                    }
                    Text("Access: ${inventory.storageAccess.replace('_', ' ')}",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Download/install permission: NOT GRANTED by discovery. " +
                        "Use the existing explicit operation preflight and matching recovery checkpoint.",
                        style = MaterialTheme.typography.bodySmall)
                }
                WorkspaceSection(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Destination access: Not tested for writes",
                            style = MaterialTheme.typography.titleSmall)
                        Text(result.storage.details, style = MaterialTheme.typography.bodySmall)
                    }
                }
            } ?: R44BStatePanel(
                kind = R44BStateKind.LOADING,
                title = "Checking installation",
                description = "Reading local installation details without changing game files."
            )
            Spacer(Modifier.height(10.dp))
            Text("Missing, inaccessible and incomplete are different states. Cinderbox will not overwrite an existing game automatically.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun HealthRow(title: String, result: InstallAssessment) {
    WorkspaceSection(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("$title: ${result.health.name.replace('_', ' ')}", style = MaterialTheme.typography.titleSmall)
            Text(result.details, style = MaterialTheme.typography.bodySmall)
            Text(result.location, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun DiscoveryRow(title: String, finding: M23InstallationDiscovery.Finding) {
    WorkspaceSection(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("$title: ${finding.status.name.replace('_', ' ')}",
                style = MaterialTheme.typography.titleSmall)
            Text("Evidence: ${finding.evidence.joinToString { it.name.replace('_', ' ') }}",
                style = MaterialTheme.typography.bodySmall)
            Text("Reasons: ${finding.codes.joinToString()}", style = MaterialTheme.typography.bodySmall)
            Text("Game/SMAPI version: not verified; observed entries: ${finding.observedFiles}",
                style = MaterialTheme.typography.labelSmall)
        }
    }
}
