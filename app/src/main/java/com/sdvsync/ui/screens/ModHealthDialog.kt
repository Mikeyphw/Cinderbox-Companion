package com.sdvsync.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sdvsync.mods.ModHealth
import com.sdvsync.mods.ModArchivePreview
import com.sdvsync.mods.ModHealthIssue
import com.sdvsync.mods.ModHealthSeverity
import com.sdvsync.ui.viewmodels.ModManagerViewModel

/** The diagnostic surface is usable even when the production inventory cannot load. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModHealthDialog(model: ModManagerViewModel, initialTab: Int = 0,
                             incoming: ModArchivePreview? = null, embedded: Boolean = false, onClose: () -> Unit) {
    val state by model.health.collectAsState()
    val context = LocalContext.current
    var tab by remember { mutableStateOf(initialTab) }
    var search by remember { mutableStateOf("") }
    var severity by remember { mutableStateOf<ModHealthSeverity?>(null) }
    var copied by remember { mutableStateOf(false) }
    val importLog = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.analyzeSmapiLog(uri)
    }
    if (!embedded && initialTab == 0) LaunchedEffect(Unit) { model.scanModHealth() }
    val report = state.report
    val issues = remember(report, state.log) {
        if (report == null) emptyList()
        else (report.issues + ModHealth.apiIssues(report, state.log))
            .sortedWith(compareBy<ModHealthIssue> { it.severity.ordinal }.thenBy { it.path }.thenBy { it.code })
    }
    val visible = remember(issues, severity, search) {
        issues.filter { issue ->
            (severity == null || severity == issue.severity) &&
                (search.isBlank() || listOf(issue.path, issue.message, issue.code).any { it.contains(search, true) } ||
                    issue.relatedPaths.any { it.contains(search, true) })
        }
    }
    WorkspacePanelHost(embedded, onClose) {
        Surface(Modifier.fillMaxSize().testTag("cbmod08.health")) {
            Column((if (embedded) Modifier.fillMaxSize() else Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Mod health", style = MaterialTheme.typography.headlineSmall)
                    if (!embedded) TextButton(onClick = onClose) { Text("Close") }
                }
                Text("Read-only diagnostics, not install approval. Back up mods and stop the game before manual repairs.",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Installed mods", "SMAPI log", "Dependencies", "Conflicts").forEachIndexed { index, title ->
                        if (tab == index) Button(onClick = { tab = index }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) { Text(title) }
                        else OutlinedButton(onClick = { tab = index }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp), border = null) { Text(title) }
                    }
                }
                if (tab == 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(report?.let { "${it.entries.size} mods · ${it.visitedEntries} entries scanned" }
                            ?: if (state.scanning) "Scanning Mods…" else "No scan result",
                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(enabled = !state.scanning, onClick = { copied = false; model.scanModHealth() },
                            modifier = Modifier.testTag("cbmod08.rescan")) { Text(if (report == null) "Scan" else "Rescan") }
                    }
                    if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.scanError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (report != null) {
                        Text(report.root, style = MaterialTheme.typography.bodySmall)
                        if (!report.complete) Text("Partial inventory: unsafe, invalid or unreadable entries may hide other mods.",
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("cbmod08.partial"))
                        if (report.omittedIssues > 0)
                            Text("${report.omittedIssues} additional findings exceeded the report limit.",
                                color = MaterialTheme.colorScheme.error)
                        Text("${issues.count { it.severity == ModHealthSeverity.BLOCKING }} blocking · " +
                            "${issues.count { it.severity == ModHealthSeverity.WARNING }} warnings · " +
                            "${issues.count { it.severity == ModHealthSeverity.INFO }} info",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(value = search, onValueChange = { search = it }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("cbmod08.search"),
                            label = { Text("Search path, mod ID or issue") })
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(null, ModHealthSeverity.BLOCKING, ModHealthSeverity.WARNING, ModHealthSeverity.INFO)
                                .forEach { filter ->
                                    FilterChip(selected = severity == filter, onClick = { severity = filter },
                                        label = { Text(when (filter) {
                                            null -> "All"
                                            ModHealthSeverity.BLOCKING -> "Blockers"
                                            ModHealthSeverity.WARNING -> "Warn"
                                            ModHealthSeverity.INFO -> "Info"
                                        }) }, border = null)
                                }
                        }
                        if (copied) Text("Repair paths copied.", style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (visible.isEmpty()) item {
                                Text(if (issues.isEmpty() && report.complete) "No findings in this scan. This is not proof of game compatibility."
                                    else "No matching findings.", style = MaterialTheme.typography.bodyMedium)
                            }
                            items(visible) { issue ->
                                HealthIssueCard(issue, report.root) { value ->
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Mod health repair paths", value))
                                    copied = true
                                }
                            }
                        }
                    } else Spacer(Modifier.weight(1f))
                } else if (tab == 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Button(onClick = { importLog.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                            enabled = !state.importingLog, modifier = Modifier.testTag("cbmod08.import-log")) {
                            Text("Open SMAPI log")
                        }
                        TextButton(onClick = { model.clearSmapiLog() }, enabled = !state.importingLog && state.log != null) {
                            Text("Clear")
                        }
                    }
                    Text("Select SMAPI-latest.txt or another UTF-8 SMAPI log (up to 4 MiB). Analysis stays on this device.",
                        style = MaterialTheme.typography.bodySmall)
                    if (state.importingLog) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.logError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    state.log?.let { log ->
                        Text("Reported SMAPI: ${log.apiVersion ?: "unknown"} · Game: ${log.gameVersion ?: "unknown"}")
                        if (log.conflictingVersions) Text("Multiple version headers disagree; no version was assumed.")
                        Text("The log may be from an older session. Version checks use it as a hint, not current-game proof.",
                            style = MaterialTheme.typography.bodySmall)
                        Text("${log.errorCount} errors · ${log.warningCount} warnings")
                        if (log.truncated) Text("Showing the first ${log.findings.size} findings.")
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (log.findings.isEmpty()) item { Text("No recognized warning or error lines.") }
                            items(log.findings) { finding ->
                                Text("Line ${finding.line} · ${finding.level}", style = MaterialTheme.typography.labelMedium,
                                    color = if (finding.level == "ERROR") MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(finding.text, style = MaterialTheme.typography.bodySmall)
                                HorizontalDivider()
                            }
                        }
                    } ?: Spacer(Modifier.weight(1f))
                } else if (tab == 2) {
                    if (report == null) {
                        Button(enabled = !state.scanning, onClick = model::scanModHealth) {
                            Text(if (state.scanning) "Scanning…" else "Scan dependency inventory")
                        }
                        state.scanError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                    ModDependencyPanel(model, state, incoming, Modifier.weight(1f).fillMaxWidth())
                } else {
                    ModConflictPanel(model, state,
                        onImportLog = { importLog.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                        modifier = Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun HealthIssueCard(issue: ModHealthIssue, root: String, copy: (String) -> Unit) {
    val paths = (listOf(issue.path) + issue.relatedPaths).distinct()
    fun absolute(relative: String) = if (relative.isBlank()) root else "$root/$relative"
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(issue.severity.name.lowercase().replaceFirstChar { it.uppercase() } + " · " + issue.message,
                style = MaterialTheme.typography.titleSmall,
                color = if (issue.severity == ModHealthSeverity.BLOCKING) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface)
            paths.take(12).forEach { Text(absolute(it), style = MaterialTheme.typography.bodySmall) }
            if (paths.size > 12) Text("${paths.size - 12} more paths; copy to inspect all listed paths.",
                style = MaterialTheme.typography.bodySmall)
            Text(issue.guidance, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { copy(paths.joinToString("\n", transform = ::absolute) + "\n\n" + issue.guidance) },
                modifier = Modifier.testTag("cbmod08.copy-paths")) { Text("Copy repair paths and steps") }
        }
    }
}
