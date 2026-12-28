package com.sdvsync.ui.screens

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
import com.sdvsync.BuildConfig
import com.sdvsync.mods.DependencyFile
import com.sdvsync.mods.DependencyQueue
import com.sdvsync.mods.DependencyNeed
import com.sdvsync.mods.DependencyStatus
import com.sdvsync.mods.ModArchivePreview
import com.sdvsync.mods.ModDependencyPlanner
import com.sdvsync.mods.api.NexusBrowserLauncher
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.models.RemoteMod
import com.sdvsync.mods.models.RemoteModFile
import com.sdvsync.ui.viewmodels.ModHealthState
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** A reviewed plan, not an automatic match from Nexus names to SMAPI UniqueIDs. */
@Composable
internal fun ModDependencyPanel(
    model: ModManagerViewModel, state: ModHealthState, incoming: ModArchivePreview?,
    modifier: Modifier = Modifier
) {
    val report = state.report
    if (report == null) {
        val context = LocalContext.current
        val saved by produceState<List<DependencyFile>?>(null, context) {
            value = withContext(Dispatchers.IO) { runCatching { DependencyQueue(context).active() }.getOrNull() }
        }
        LazyColumn(modifier.testTag("cbwork08.dependency.saved-only"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Text(if (state.scanning) "Scanning dependency inventory…" else "Scan dependency inventory to verify installed providers.")
                Text(saved?.let { "Saved queue · ${it.size} exact files" } ?: "Saved queue not available.",
                    style = MaterialTheme.typography.titleSmall)
            }
            items(saved.orEmpty()) { file ->
                Text(file.name, style = MaterialTheme.typography.bodyMedium)
                Text("${file.uniqueId} · Nexus ${file.modId}:${file.fileId} · Not verified by a current scan",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var includeOptional by remember { mutableStateOf(false) }
    val plan = remember(report, incoming, includeOptional) {
        ModDependencyPlanner.plan(report, incoming?.manifests.orEmpty(), includeOptional)
    }
    // A new scan or option change intentionally discards unsaved selections.
    var selections by remember(report, incoming, includeOptional) { mutableStateOf<Map<String, DependencyFile>>(emptyMap()) }
    var choosing by remember { mutableStateOf<DependencyNeed?>(null) }
    var showClear by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(false) }
    val active = state.dependencyFiles
    val next = remember(report, active) {
        active.firstOrNull { !ModDependencyPlanner.isSatisfied(report, it.uniqueId, it.minimumVersions) }
    }
    val supported = plan.complete && plan.cycles.isEmpty() && !BuildConfig.CBNX_LAB
    val selected = plan.ordered.mapNotNull { selections[it.id] }
    if (showClear) AlertDialog(onDismissRequest = { showClear = false },
        title = { Text("Clear dependency queue?") },
        text = { Text("This does not cancel active transfers or remove exact-file review guards.") },
        confirmButton = { TextButton(onClick = { showClear = false; model.clearDependencyQueue() }) { Text("Clear queue") } },
        dismissButton = { TextButton(onClick = { showClear = false }) { Text("Cancel") } })
    choosing?.let { need ->
        DependencyCandidateDialog(need, onClose = { choosing = null }, onSelect = {
            selections = selections + (need.id to it)
            choosing = null
        })
    }
    Column(modifier.testTag("cbmod09.planner"), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(if (incoming != null) "Dependencies of reviewed archive (${incoming.manifests.size} manifests)"
            else "Dependencies of enabled installed mods", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Row {
                Checkbox(checked = includeOptional, onCheckedChange = { includeOptional = it; choosing = null })
                Text("Include optional", modifier = Modifier.padding(top = 12.dp))
            }
            TextButton(onClick = { model.scanModHealth() }, enabled = !state.scanning && !state.queueBusy) { Text("Rescan") }
        }
        if (!plan.complete) Text("Incomplete dependency inventory. Repair health blockers or scan limits before scheduling files.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (plan.cycles.isNotEmpty()) Text("Circular dependencies detected. Review the cycle paths below before scheduling.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        state.queueError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (active.isNotEmpty()) {
                item {
                    Text("Saved queue · ${active.size} exact files", style = MaterialTheme.typography.titleMedium)
                    Text("Complete each Nexus download and approve its archive. Rescan to discover additional transitive requirements. Skipping a file does not mark it installed.",
                        style = MaterialTheme.typography.bodySmall)
                }
                items(active) { file ->
                    val done = ModDependencyPlanner.isSatisfied(report, file.uniqueId, file.minimumVersions)
                    Text("${if (done) "Satisfied" else if (file == next) "Next" else "Waiting"} · ${file.uniqueId}",
                        style = MaterialTheme.typography.labelMedium)
                    Text("${file.name} · Nexus ${file.modId}:${file.fileId} · minimum: ${file.minimumVersions.joinToString().ifBlank { "any" }}", style = MaterialTheme.typography.bodySmall)
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val step = next ?: return@Button
                            opening = true
                            scope.launch {
                                try { model.nextDependencyUrl(step)?.let { NexusBrowserLauncher.open(context, it) } }
                                finally { opening = false }
                            }
                        }, enabled = next != null && report.complete && !opening && !state.queueBusy && !BuildConfig.CBNX_LAB,
                            modifier = Modifier.weight(1f).testTag("cbmod09.open-next")) {
                            Text(if (next == null) "Queue satisfied" else "Open next Nexus file")
                        }
                        TextButton(onClick = { showClear = true }, enabled = !opening && !state.queueBusy) { Text("Clear") }
                    }
                    HorizontalDivider()
                }
            }
            if (plan.cycles.isNotEmpty()) items(plan.cycles) { cycle ->
                Text(cycle.joinToString(" → "), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (incoming != null) item {
                Text("The current archive remains at the head of Downloads. To install providers first, discard that staged archive and download it again after resolving dependencies; this plan does not reorder or approve archive reviews.",
                    style = MaterialTheme.typography.bodySmall)
            }
            item {
                Text("Dependency order · ${plan.ordered.size} requirements", style = MaterialTheme.typography.titleMedium)
                Text("Known required providers come before dependents. Resolve or select any missing prerequisites of a selected provider. A missing provider's own requirements cannot be known until its manifest is inspected. Nexus search results are candidates, not verified identities.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (plan.ordered.isEmpty()) item { Text("No declared requirements in the selected local manifests.") }
            items(plan.ordered) { need ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("${need.id} · ${if (need.required) "Required" else "Optional"}", style = MaterialTheme.typography.titleSmall)
                        Text("${need.status.name.replace('_', ' ')} · Minimum: ${need.minimumVersions.joinToString().ifBlank { "any" }}" +
                            (need.installedVersion?.let { " · Found $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                        Text("Requested by: ${need.requestedBy.take(12).joinToString()}" +
                            if (need.requestedBy.size > 12) " (+${need.requestedBy.size - 12})" else "", style = MaterialTheme.typography.bodySmall)
                        if (need.uncertainConstraints) Text("Version constraints cannot be reliably ordered; all minimums must be verified against the selected manifest.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        if (need.paths.isNotEmpty()) Text(need.paths.take(6).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                        if (need.status == DependencyStatus.DISABLED) Text("Enable the installed provider manually and rescan.", style = MaterialTheme.typography.bodySmall)
                        if (need.status == DependencyStatus.AMBIGUOUS) Text("Resolve duplicate IDs in Mod health first.", style = MaterialTheme.typography.bodySmall)
                        if (need.status == DependencyStatus.STAGED) Text("Provider is present in the reviewed archive, not yet installed.", style = MaterialTheme.typography.bodySmall)
                        selections[need.id]?.let { choice ->
                            Text("Selected: ${choice.name} · ${choice.modId}:${choice.fileId}", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { selections = selections - need.id }) { Text("Remove selection") }
                        }
                        if (need.downloadable && (need.required || includeOptional)) TextButton(
                            onClick = { choosing = need }, enabled = supported && !state.queueBusy && (selections.size < 32 || need.id in selections),
                            modifier = Modifier.testTag("cbmod09.choose-file")) { Text("Find exact Nexus file") }
                    }
                }
            }
        }
        Button(onClick = { model.saveDependencyQueue(selected, report, incoming, includeOptional) },
            enabled = selected.isNotEmpty() && selected.size <= 32 && supported && !state.queueBusy && !opening,
            modifier = Modifier.fillMaxWidth().testTag("cbmod09.save-queue")) {
            Text(if (state.queueBusy) "Saving…" else "Save reviewed queue (${selected.size})")
        }
    }
}

@Composable
private fun DependencyCandidateDialog(need: DependencyNeed, onClose: () -> Unit, onSelect: (DependencyFile) -> Unit) {
    val nexus: NexusModSource = koinInject()
    val scope = rememberCoroutineScope()
    var query by remember(need.id) { mutableStateOf(need.nexusHints.singleOrNull() ?: need.id) }
    var mods by remember { mutableStateOf<List<RemoteMod>>(emptyList()) }
    var listing by remember { mutableStateOf<RemoteMod?>(null) }
    var files by remember { mutableStateOf<List<RemoteModFile>>(emptyList()) }
    var selected by remember { mutableStateOf<RemoteModFile?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val positive = remember { Regex("[1-9][0-9]{0,11}") }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Find dependency", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Text(need.id, style = MaterialTheme.typography.titleMedium)
                Text("Select the correct Nexus listing and exact file. The installed manifest ID and version will be verified at archive review.",
                    style = MaterialTheme.typography.bodySmall)
                if (need.nexusHints.isNotEmpty()) Text("Installed manifest Nexus hints: ${need.nexusHints.joinToString()}", style = MaterialTheme.typography.bodySmall)
                if (listing == null) {
                    OutlinedTextField(value = query, onValueChange = { query = it.take(180) },
                        enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Nexus mod name or numeric ID") })
                    Button(onClick = {
                        val q = query.trim()
                        busy = true; error = null; mods = emptyList()
                        scope.launch {
                            try {
                                mods = if (positive.matches(q)) listOf(nexus.getModDetails(q)).filter { it.modId == q && it.sourceId == "nexus" }
                                    else nexus.search(q).mods.filter { positive.matches(it.modId) && it.sourceId == "nexus" }.take(30)
                                if (mods.isEmpty()) error = "No candidate listings. Try the mod's documented name or Nexus ID."
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { error = "Nexus lookup unavailable. Check API key, connection or rate limit." }
                            finally { busy = false }
                        }
                    }, enabled = !busy && (positive.matches(query.trim()) || query.trim().length >= 3), modifier = Modifier.testTag("cbmod09.search-nexus")) { Text("Find listings") }
                } else {
                    Text("${listing?.name} · Nexus ${listing?.modId}", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { listing = null; files = emptyList(); selected = null; error = null },
                        enabled = !busy) { Text("Back to listings") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (listing == null) items(mods) { mod ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp)) {
                                Text(mod.name, style = MaterialTheme.typography.titleMedium)
                                Text("${mod.author} · ${mod.modId} · v${mod.version}", style = MaterialTheme.typography.bodySmall)
                                TextButton(enabled = !busy, onClick = {
                                    listing = mod; files = emptyList(); selected = null; busy = true; error = null
                                    scope.launch {
                                        try {
                                            files = nexus.getModFiles(mod.modId).filter { positive.matches(it.fileId) &&
                                                it.categoryName !in setOf("ARCHIVED", "DELETED") }.take(200)
                                            if (files.isEmpty()) error = "No selectable files for this listing."
                                        } catch (cancelled: CancellationException) { throw cancelled }
                                        catch (_: Exception) { error = "Nexus file list unavailable. Return and retry." }
                                        finally { busy = false }
                                    }
                                }) { Text("Choose file") }
                            }
                        }
                    } else items(files) { file ->
                        Row(Modifier.fillMaxWidth()) {
                            RadioButton(selected = selected == file, onClick = { selected = file }, enabled = !busy)
                            Column(Modifier.weight(1f).padding(top = 7.dp)) {
                                Text(file.fileName, style = MaterialTheme.typography.bodyMedium)
                                Text("File ${file.fileId} · ${file.fileVersion.ifBlank { "version unknown" }} · ${file.categoryName}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Button(onClick = {
                    val mod = listing ?: return@Button
                    val file = selected ?: return@Button
                    onSelect(DependencyFile(need.id, need.minimumVersions, mod.modId, file.fileId,
                        "${mod.name} · ${file.fileName}".filterNot { it.isISOControl() }.take(160)))
                }, modifier = Modifier.fillMaxWidth().testTag("cbmod09.confirm-file"), enabled = !busy && selected != null && listing != null) {
                    Text("Use selected exact file")
                }
            }
        }
    }
}
