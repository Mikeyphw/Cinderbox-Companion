package com.sdvsync.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ConflictFinding
import com.sdvsync.mods.ModConflictPolicy
import com.sdvsync.ui.viewmodels.ModHealthState
import com.sdvsync.ui.viewmodels.ModManagerViewModel

@Composable
internal fun ModConflictPanel(model: ModManagerViewModel, state: ModHealthState,
                              onImportLog: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scan = state.conflicts
    var tab by remember { mutableStateOf(0) }
    var search by remember { mutableStateOf("") }
    var limit by remember(scan, tab, search) { mutableIntStateOf(100) }
    var copied by remember(scan) { mutableStateOf(false) }
    fun copy(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Mod conflict inspection", text))
        copied = true
    }
    val findings = remember(scan, search) {
        scan?.findings.orEmpty().filter { finding ->
            search.isBlank() || listOf(finding.kind, finding.subject, finding.explanation).any { it.contains(search, true) } ||
                finding.paths.any { it.contains(search, true) } ||
                finding.owners.any { it.manifest.name.contains(search, true) || it.manifest.uniqueID.contains(search, true) }
        }
    }
    val files = remember(scan, search) {
        scan?.files.orEmpty().filter { search.isBlank() || it.path.contains(search, true) ||
            it.mod.manifest.uniqueID.contains(search, true) || it.mod.manifest.name.contains(search, true) }
    }
    val logs = remember(scan, state.log, state.report, search) {
        ModConflictPolicy.correlate(state.log, scan?.entries ?: state.report?.entries.orEmpty()).filter {
            search.isBlank() || it.finding.text.contains(search, true) ||
                it.owners.any { owner -> owner.path.contains(search, true) || owner.manifest.uniqueID.contains(search, true) }
        }
    }
    Column(modifier.testTag("cbmod13.conflicts"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(scan?.let { "${it.entries.size} mods · ${it.files.size} file owners · ${it.findings.size} findings" }
                ?: "Inspect local mod files", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Button(enabled = !state.scanningConflicts, onClick = model::scanModConflicts,
                modifier = Modifier.testTag("cbmod13.scan")) { Text(if (scan == null) "Scan" else "Rescan") }
        }
        if (state.scanningConflicts) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.conflictError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (scan != null) {
            Text("Snapshot: ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(scan.scannedAt))}. Enabled mods only for conflict hints; disabled owners remain searchable.",
                style = MaterialTheme.typography.bodySmall)
            if (!scan.complete) Text("Partial or unresolved scan: ${scan.unresolved} skipped/unresolved observations, ${scan.omitted} capped findings. Other conflicts may exist.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("Findings", "File owners", "Log evidence").forEachIndexed { index, label ->
                FilterChip(selected = tab == index, onClick = { tab = index; search = "" },
                    modifier = Modifier.weight(1f), label = { Text(label) }, border = null)
            }
        }
        OutlinedTextField(search, { search = it }, singleLine = true, label = { Text("Search mods, paths or targets") },
            modifier = Modifier.fillMaxWidth().testTag("cbmod13.search"))
        if (copied) Text("Copied inspection paths and guidance.", style = MaterialTheme.typography.bodySmall)
        if (tab == 2) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = onImportLog, enabled = !state.importingLog, border = null) { Text("Open SMAPI log") }
                TextButton(onClick = model::clearSmapiLog, enabled = state.log != null && !state.importingLog) { Text("Clear log") }
            }
            if (state.importingLog) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.logError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Text("Log evidence stays on-device. Exact logger labels are possible owner matches, not proof of cause; the log may be from an older session.",
                style = MaterialTheme.typography.bodySmall)
            if (state.log?.truncated == true) Text("The imported log's finding limit was reached.")
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            when (tab) {
                0 -> {
                    if (findings.isEmpty()) item {
                        Text(if (scan == null) "Run an explicit scan for duplicate payloads, shared DLL names and Content Patcher targets."
                            else "No matching static findings. This is not proof of compatibility.")
                    }
                    items(findings.take(limit)) { finding ->
                        ConflictCard(finding) {
                            val root = scan?.root.orEmpty()
                            // These are observed display paths, never passed to a file operation.
                            copy(finding.owners.joinToString("\n") { "$root/${it.path} (${it.manifest.uniqueID})" } +
                                "\n\n" + finding.paths.joinToString("\n") { "$root/$it" } + "\n\n" + finding.guidance)
                        }
                    }
                    if (findings.size > limit) item { TextButton(onClick = { limit += 100 }) { Text("Show more (${findings.size - limit})") } }
                }
                1 -> {
                    if (files.isEmpty()) item { Text(if (scan == null) "Scan first to inspect file ownership." else "No matching observed files.") }
                    items(files.take(limit)) { file ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp)) {
                                Text(file.relative, style = MaterialTheme.typography.titleSmall)
                                Text("${file.mod.manifest.name} · ${file.mod.manifest.version} · ${if (file.mod.enabled) "Enabled" else "Disabled"}")
                                Text("${file.mod.manifest.uniqueID} · ${file.bytes} bytes", style = MaterialTheme.typography.bodySmall)
                                Text(file.path, style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { copy("${scan?.root}/${file.path}") }) { Text("Copy file path") }
                            }
                        }
                    }
                    if (files.size > limit) item { TextButton(onClick = { limit += 100 }) { Text("Show more (${files.size - limit})") } }
                }
                else -> {
                    if (logs.isEmpty()) item { Text(if (state.log == null) "Import a local SMAPI log." else "No matching recognized conflict or mod warning/error lines.") }
                    items(logs.take(limit)) { evidence ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Line ${evidence.finding.line} · ${evidence.finding.level}", style = MaterialTheme.typography.titleSmall)
                                Text(evidence.finding.text, style = MaterialTheme.typography.bodySmall)
                                if (evidence.owners.isEmpty()) Text("No exact local logger match; inspect the full SMAPI log.")
                                else {
                                    Text(if (evidence.owners.size == 1) "Possible owner" else "Ambiguous logger matches")
                                    evidence.owners.forEach { Text("${it.manifest.uniqueID} · ${it.path}", style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                    }
                    if (logs.size > limit) item { TextButton(onClick = { limit += 100 }) { Text("Show more (${logs.size - limit})") } }
                }
            }
        }
    }
}

@Composable
private fun ConflictCard(finding: ConflictFinding, onCopy: () -> Unit) {
    val title = when (finding.kind) {
        "IDENTICAL_PAYLOAD" -> "Identical file content"
        "DLL_NAME" -> "Shared DLL name"
        "COMPETING_LOAD" -> "Competing asset loads"
        "DATA_ENTRY_OVERLAP" -> "Overlapping data entries"
        "SHARED_DATA_TARGET" -> "Shared target · different data keys"
        else -> "Shared asset target"
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$title · ${finding.subject}", style = MaterialTheme.typography.titleSmall)
            Text(finding.explanation, style = MaterialTheme.typography.bodySmall)
            finding.owners.take(8).forEach { Text("${it.manifest.name} · ${it.manifest.version} · ${it.path}", style = MaterialTheme.typography.bodySmall) }
            finding.paths.take(6).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (finding.paths.size > 6 || finding.owners.size > 8)
                Text("More observed paths available via Copy.", style = MaterialTheme.typography.bodySmall)
            Text(finding.guidance, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onCopy) { Text("Copy paths and repair guidance") }
        }
    }
}
