package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sdvsync.mods.AdvancedUpdatePolicy
import com.sdvsync.mods.AdvancedUpdateStore
import com.sdvsync.mods.ModUpdateInsight
import com.sdvsync.mods.ModUpdatePolicy
import com.sdvsync.mods.UpdateAssessment
import com.sdvsync.mods.UpdateFileSelection
import com.sdvsync.mods.api.NexusBrowserLauncher
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.RemoteModFile
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/** The local Mods screen stays offline; a Nexus source is acquired only inside the explicit file chooser. */
@Composable
internal fun AdvancedUpdatesDialog(model: ModManagerViewModel, onClose: () -> Unit, onManage: () -> Unit,
                                   embedded: Boolean = false, initialUniqueId: String? = null) {
    val state by model.state.collectAsState()
    val context = LocalContext.current
    val store = remember(context) { AdvancedUpdateStore(context) }
    val scope = rememberCoroutineScope()
    val nexus: NexusModSource = koinInject()
    val downloads: com.sdvsync.mods.ModDownloadManager = koinInject()
    var pins by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var storageBinding by remember { mutableStateOf<String?>(null) }
    var queue by remember { mutableStateOf<List<UpdateFileSelection>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var bindings by remember { mutableStateOf<Map<String, UpdateFileSelection>>(emptyMap()) }
    var chooser by remember { mutableStateOf<Pair<InstalledMod, String?>?>(null) }
    var query by rememberSaveable { mutableStateOf(initialUniqueId.orEmpty()) }
    var busy by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var resultMessage by remember { mutableStateOf<String?>(null) }
    suspend fun refresh() {
        val snapshot = withContext(Dispatchers.IO) { store.pins() to store.active() }
        pins = snapshot.first; queue = snapshot.second
        storageBinding = runCatching { model.updateStorageBinding() }.getOrElse {
            if (it is CancellationException) throw it
            null
        }
        loaded = true
    }
    fun operation(action: suspend () -> Unit) {
        busy = true; error = null; resultMessage = null
        scope.launch {
            try { action(); refresh() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { error = e.message?.take(200) ?: "Update plan unavailable" }
            finally { busy = false }
        }
    }
    LaunchedEffect(store) {
        try { refresh() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Saved update plan could not be read." }
        finally { busy = false }
    }
    val eligible = AdvancedUpdatePolicy.eligible(state.installedMods, state.updates.values, pins)
    val eligibleIds = eligible.map { AdvancedUpdatePolicy.key(it.manifest.uniqueID) }.toSet()
    val groups = state.installedMods.groupBy { AdvancedUpdatePolicy.key(it.manifest.uniqueID) }
    val next = queue.firstOrNull { !store.completed(state.installedMods, it, storageBinding) }
    val rows = state.installedMods.filter { it.manifest.name.contains(query, true) || it.manifest.uniqueID.contains(query, true) }
        .sortedWith(compareBy<InstalledMod> { AdvancedUpdatePolicy.key(it.manifest.uniqueID) !in eligibleIds }
            .thenBy { it.manifest.name.lowercase(java.util.Locale.ROOT) })
    WorkspacePanelHost(embedded, onClose = { if (!busy) onClose() }) {
        Surface((if (embedded) Modifier.fillMaxSize() else Modifier.fillMaxWidth(.96f).fillMaxHeight(.94f)).testTag("cbmod12.update-planner"),
            shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (embedded) "Update planner" else "Advanced updates", style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose, enabled = !busy) { Text(if (embedded) "Back" else "Close") }
                }
                Text(ModUpdateInsight.freshness(state.lastUpdateCheckMs, System.currentTimeMillis()) +
                    " · Cached versions are advisory; archives require review.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { model.checkForUpdates() }, enabled = !busy && !state.isCheckingUpdates, border = null) { Text("Check metadata") }
                    TextButton(onClick = { onClose(); onManage() }, enabled = !busy) { Text("Retained snapshots") }
                }
                if (busy || state.isCheckingUpdates) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                resultMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (queue.isNotEmpty()) {
                    Text("Saved queue · ${queue.count { store.completed(state.installedMods, it, storageBinding) }}/${queue.size} installed")
                    next?.let { file ->
                        Text("Next: ${file.uniqueId} · ${file.installedVersion} → ${file.targetVersion}")
                        if (AdvancedUpdatePolicy.targetPresent(state.installedMods, file))
                            Text("Target version present, but no matching installation receipt. Rebuild the queue.", style = MaterialTheme.typography.bodySmall)
                        Button(enabled = loaded && !busy, onClick = {
                            operation {
                                val (fresh, binding) = model.freshUpdateInventorySnapshot()
                                val url = withContext(Dispatchers.IO) { store.nextUrl(fresh, file, binding) }
                                NexusBrowserLauncher.open(context, url)
                            }
                        }) { Text("Open next exact download") }
                    }
                    Button(enabled = loaded && !busy && next != null, onClick = {
                        operation {
                            val (fresh, binding) = model.freshUpdateInventorySnapshot()
                            val queued = com.sdvsync.mods.BulkUpdateDispatch.enqueue(context, store, fresh, nexus, downloads, binding)
                            resultMessage = queued.message()
                        }
                    }) { Text("Queue exact downloads (Premium)") }
                    TextButton(enabled = loaded && !busy, onClick = {
                        operation { withContext(Dispatchers.IO) { store.clear() } }
                    }) { Text("Clear queue (keep archive guards)") }
                }
                OutlinedTextField(query, { query = it }, singleLine = true,
                    label = { Text("Find installed mod") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    TextButton(enabled = loaded && !busy && !state.isLoading && eligibleIds.isNotEmpty(),
                        onClick = { selected = eligibleIds.sorted().take(32).toSet(); bindings = emptyMap() }) {
                        Text(if (eligibleIds.size <= 32) "Select all eligible (${eligible.size})" else "Select next 32 of ${eligible.size}")
                    }
                    TextButton(enabled = !busy, onClick = { selected = emptySet(); bindings = emptyMap() }) { Text("Clear selection") }
                }
                TextButton(enabled = loaded && !busy && selected.any { it in eligibleIds && it !in bindings }, onClick = {
                    operation {
                        val fresh = model.freshUpdateInventory()
                        val candidates = selected.filter { it in eligibleIds && it !in bindings }.take(32)
                        val found = withContext(Dispatchers.IO) {
                            val rows = fresh.groupBy { AdvancedUpdatePolicy.key(it.manifest.uniqueID) }
                            val result = linkedMapOf<String, UpdateFileSelection>()
                            val listings = mutableMapOf<String, List<RemoteModFile>>()
                            for (id in candidates) {
                                val local = rows[id]?.singleOrNull() ?: continue
                                val update = state.updates.values.singleOrNull { AdvancedUpdatePolicy.key(it.uniqueID) == id &&
                                    it.installedVersion == local.manifest.version } ?: continue
                                val listing = AdvancedUpdatePolicy.uniqueListing(local) ?: continue
                                val files = listings[listing] ?: try { nexus.getModFiles(listing).also { listings[listing] = it } }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { continue }
                                AdvancedUpdatePolicy.uniqueExactFile(local, update.latestVersion, listing, files)?.let { result[id] = it }
                            }
                            result
                        }
                        bindings = bindings + found
                        resultMessage = "${found.size}/${candidates.size} unambiguous files matched; choose the remaining files manually."
                    }
                }) { Text("Match selected exact files") }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(rows, key = { it.folderName }) { mod ->
                        val id = AdvancedUpdatePolicy.key(mod.manifest.uniqueID)
                        val duplicate = groups[id]?.size != 1
                        val update = state.rawUpdates.values.firstOrNull { AdvancedUpdatePolicy.key(it.uniqueID) == id &&
                            it.installedVersion == mod.manifest.version }
                        val observation = state.updateObservations[id]?.takeIf { it.installedVersion == mod.manifest.version }
                        val candidate = observation?.candidateVersion ?: update?.latestVersion
                        val status = ModUpdatePolicy.assess(mod.manifest.version, candidate)
                        val ignored = state.ignoredUpdates.values.any { AdvancedUpdatePolicy.key(it.uniqueID) == id }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp)) {
                                Text(mod.manifest.name, style = MaterialTheme.typography.titleMedium)
                                Text("Installed ${mod.manifest.version} · Available ${candidate ?: "unknown"}",
                                    style = MaterialTheme.typography.bodySmall)
                                Text("${if (mod.enabled) "Enabled" else "Disabled"} · ${mod.folderName}",
                                    style = MaterialTheme.typography.bodySmall)
                                Text(when {
                                    duplicate -> "Duplicate UniqueID — resolve first"
                                    id in pins -> "Pinned to ${pins[id]} (planning only)"
                                    ignored -> "Exact candidate ignored"
                                    else -> ModUpdateInsight.label(status)
                                }, style = MaterialTheme.typography.bodySmall)
                                if (!duplicate) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(enabled = loaded && !busy, onClick = {
                                            operation {
                                                val fresh = model.freshUpdateInventory().single { AdvancedUpdatePolicy.key(it.manifest.uniqueID) == id }
                                                check(fresh.manifest.version == mod.manifest.version) { "Installed version changed" }
                                                withContext(Dispatchers.IO) { store.pin(id, if (id in pins) null else fresh.manifest.version) }
                                                selected = selected - id; bindings = bindings - id
                                            }
                                        }) { Text(if (id in pins) "Unpin" else "Pin installed") }
                                        if (status == UpdateAssessment.NEWER) TextButton(enabled = !busy, onClick = {
                                            if (ignored) model.unignoreUpdate(mod.manifest.uniqueID)
                                            else model.ignoreUpdate(mod.manifest.uniqueID)
                                            selected = selected - id; bindings = bindings - id
                                        }) { Text(if (ignored) "Unignore" else "Ignore version") }
                                    }
                                    if (id in eligibleIds) {
                                        Row {
                                            Checkbox(checked = id in selected, enabled = loaded && !busy && (id in selected || selected.size < 32), onCheckedChange = {
                                                if (it) selected = selected + id else { selected = selected - id; bindings = bindings - id }
                                            })
                                            TextButton(enabled = loaded && !busy && id in selected, onClick = { chooser = mod to candidate }) {
                                                Text(bindings[id]?.let { "File ${it.fileId} · ${it.targetVersion}" } ?: "Choose exact update file")
                                            }
                                        }
                                    }
                                    TextButton(enabled = loaded && !busy && id !in pins && (id in selected || selected.size < 32), onClick = { chooser = mod to null }) {
                                        Text("Choose older version")
                                    }
                                    if (id in selected && id !in eligibleIds && bindings[id] != null) {
                                        Text("Selected downgrade: ${bindings[id]?.targetVersion}")
                                        TextButton(onClick = { selected = selected - id; bindings = bindings - id }) { Text("Remove downgrade") }
                                    }
                                }
                            }
                        }
                    }
                }
                Button(modifier = Modifier.fillMaxWidth().testTag("cbmod12.save-plan"),
                    enabled = loaded && !busy && !state.isLoading && selected.size in 1..32 && selected.all { id ->
                        val binding = bindings[id] ?: return@all false
                        val local = groups[id]?.singleOrNull() ?: return@all false
                        id !in pins && local.manifest.version == binding.installedVersion &&
                            (id in eligibleIds && state.updates.values.any { AdvancedUpdatePolicy.key(it.uniqueID) == id &&
                                it.latestVersion == binding.targetVersion } ||
                                ModUpdatePolicy.assess(binding.installedVersion, binding.targetVersion) == UpdateAssessment.INSTALLED_AHEAD)
                    }, onClick = {
                        operation {
                            val (fresh, binding) = model.freshUpdateInventorySnapshot()
                            withContext(Dispatchers.IO) { store.save(fresh, selected.map { bindings.getValue(it) }, binding) }
                            selected = emptySet(); bindings = emptyMap()
                        }
                    }) { Text("Save queue · ${selected.count { it in bindings }}/${selected.size} files") }
            }
        }
    }
    chooser?.let { (mod, candidate) ->
        UpdateFileChooser(mod, candidate, onClose = { chooser = null }) {
            bindings = bindings + (it.uniqueId to it); selected = selected + it.uniqueId; chooser = null
        }
    }
}

@Composable
private fun UpdateFileChooser(mod: InstalledMod, candidate: String?, onClose: () -> Unit,
                              onSelect: (UpdateFileSelection) -> Unit) {
    val nexus: NexusModSource = koinInject()
    val scope = rememberCoroutineScope()
    var listing by remember(mod) { mutableStateOf(mod.manifest.updateKeys.firstOrNull {
        it.matches(Regex("(?i)Nexus:[1-9][0-9]{0,11}"))
    }?.substringAfter(':').orEmpty()) }
    var loadedListing by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<RemoteModFile>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(.96f).fillMaxHeight(.86f), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Select exact Nexus file", style = MaterialTheme.typography.titleLarge)
                Text("${mod.manifest.uniqueID} · ${candidate ?: "older version"}", style = MaterialTheme.typography.bodySmall)
                Text("Confirm the listing ID. Only the downloaded manifest proves version and identity.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(listing, { listing = it; files = emptyList(); loadedListing = "" },
                    enabled = !busy, singleLine = true, label = { Text("Nexus listing ID") }, modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && listing.matches(Regex("[1-9][0-9]{0,11}")), onClick = {
                    val id = listing; busy = true; error = null; files = emptyList()
                    scope.launch {
                        try {
                            files = nexus.getModFiles(id).filter { f ->
                                val v = AdvancedUpdatePolicy.listingTarget(mod.manifest.version, candidate, f.fileVersion, f.modVersion)
                                f.fileId.matches(Regex("[1-9][0-9]{0,11}")) &&
                                    f.categoryName.uppercase(java.util.Locale.ROOT) !in setOf("ARCHIVED", "DELETED") &&
                                    v != null
                            }.take(200)
                            loadedListing = id
                            if (files.isEmpty()) error = "No comparable matching files available."
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "File lookup failed. Check connection and Nexus API key." }
                        finally { busy = false }
                    }
                }) { Text("Load files") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                LazyColumn(Modifier.weight(1f)) {
                    items(files, key = { it.fileId }) { file ->
                        val target = AdvancedUpdatePolicy.listingTarget(mod.manifest.version, candidate, file.fileVersion, file.modVersion)
                        TextButton(enabled = !busy && loadedListing == listing && target != null, onClick = {
                            if (target != null) onSelect(UpdateFileSelection(AdvancedUpdatePolicy.key(mod.manifest.uniqueID),
                                mod.manifest.version, target, mod.folderName, loadedListing, file.fileId,
                                file.fileName.filterNot(Char::isISOControl).take(160).ifBlank { "Nexus file ${file.fileId}" }))
                        }) { Text("${file.fileName} · file v${file.fileVersion} · target v${target ?: "unknown"} · #${file.fileId}") }
                    }
                }
                TextButton(onClick = onClose, enabled = !busy) { Text("Cancel") }
            }
        }
    }
}
