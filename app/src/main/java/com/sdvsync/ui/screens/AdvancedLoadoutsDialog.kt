package com.sdvsync.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sdvsync.mods.AdvancedLoadoutPolicy
import com.sdvsync.mods.LoadoutPlan
import com.sdvsync.mods.ProfileConfigBackup
import com.sdvsync.mods.ProfileConfigReview
import com.sdvsync.mods.ProfileSwitchReceipt
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.mods.models.SaveModAssociation
import com.sdvsync.ui.viewmodels.AdvancedLoadoutState
import com.sdvsync.ui.viewmodels.ModManagerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class LoadoutNameRequest(val title: String, val initial: String, val details: String,
                                      val save: suspend (String) -> ModProfile)

@Composable
internal fun AdvancedLoadoutsDialog(model: ModManagerViewModel, onClose: () -> Unit, onManage: () -> Unit,
                                    initialSave: String? = null, embedded: Boolean = false,
                                    initialProfileId: String? = null, initialTab: Int = if (initialSave == null) 0 else 1) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<AdvancedLoadoutState?>(null) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var compareId by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(initialTab.coerceIn(0, 2)) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var includeRequired by remember { mutableStateOf(true) }
    var omitMissing by remember { mutableStateOf(false) }
    var pendingPlan by remember { mutableStateOf<Pair<LoadoutPlan, ProfileSwitchReceipt?>?>(null) }
    var nameRequest by remember { mutableStateOf<LoadoutNameRequest?>(null) }
    var deleteRequest by remember { mutableStateOf<ModProfile?>(null) }
    var noteRequest by remember { mutableStateOf<ModProfile?>(null) }
    var export by remember { mutableStateOf<ModProfile?>(null) }
    var witness by remember { mutableStateOf<Pair<String, SaveModAssociation>?>(null) }
    var configReview by remember { mutableStateOf<ProfileConfigReview?>(null) }
    var backupToRemove by remember { mutableStateOf<ProfileConfigBackup?>(null) }
    var expandedBackup by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf(initialSave.orEmpty()) }
    var initialApplied by remember { mutableStateOf(false) }
    suspend fun refresh() {
        val next = model.readAdvancedLoadouts()
        snapshot = next
        if (!initialApplied) {
            selectedId = initialProfileId ?: initialSave?.let { next.saveBindings[it] }
            initialApplied = true
        }
        if (next.profiles.none { it.id == selectedId }) selectedId = next.profiles.firstOrNull()?.id
        if (next.profiles.none { it.id == compareId }) compareId = null
    }
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true; message = null; failed = false
        scope.launch {
            try {
                action()
                try { refresh() }
                catch (c: CancellationException) { throw c }
                catch (_: Exception) {
                    snapshot = null
                    failed = true
                    message = (message?.let { "$it. " } ?: "") + "Local refresh failed; inspect before retrying."
                }
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { failed = true; message = e.message?.take(230) ?: "Loadout operation refused" }
            finally { busy = false }
        }
    }
    LaunchedEffect(model) {
        try { refresh() } catch (c: CancellationException) { throw c }
        catch (e: Exception) { failed = true; message = "Profile storage unavailable: ${e.message ?: "retry"}" }
        finally { busy = false }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run {
            val imported = model.importAdvancedLoadout(uri)
            val mods = model.freshUpdateInventory()
            val missing = AdvancedLoadoutPolicy.ids(imported) - mods.map { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }.toSet()
            nameRequest = LoadoutNameRequest("Import profile metadata", imported.name,
                "${imported.enabledModIds.size} IDs; ${missing.size} missing. Missing IDs: ${missing.sorted().take(30).joinToString().ifBlank { "none" }}. No mods or configs will be installed.") {
                model.saveAdvancedImported(imported, it)
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        val profile = export; export = null
        if (uri != null && profile != null) run {
            model.exportAdvancedLoadout(profile, uri); message = "Profile metadata exported"
        }
    }
    val data = snapshot
    val selected = data?.profiles?.firstOrNull { it.id == selectedId }
    val compare = data?.profiles?.firstOrNull { it.id == compareId }
    val undoStatus = remember(data) { data?.let { it.undo?.status(it.mods) } }
    WorkspacePanelHost(embedded, onClose = { if (!busy) onClose() }) {
        Surface((if (embedded) Modifier.fillMaxSize() else Modifier.fillMaxWidth(.96f).fillMaxHeight(.94f)).testTag("cbmod14.loadouts"), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (embedded) "Loadout tools" else "Advanced loadouts", style = MaterialTheme.typography.titleLarge)
                    TextButton(enabled = !busy, onClick = onClose) { Text(if (embedded) "Back" else "Close") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Profiles", "Saves", "Configs").forEachIndexed { i, title ->
                        FilterChip(selected = tab == i, onClick = { tab = i; search = "" },
                            modifier = Modifier.weight(1f), label = { Text(title) }, border = null)
                    }
                }
                ProfilePicker("Selected profile", data?.profiles.orEmpty(), selectedId, !busy) { selectedId = it }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                TextButton(enabled = !busy, onClick = { run { } }) { Text("Refresh local data") }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (tab) {
                        0 -> {
                            item {
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Button(enabled = !busy && data != null, onClick = {
                                        nameRequest = LoadoutNameRequest("Save current loadout", "", "Metadata only; no folders will change.", model::createCurrentAdvancedLoadout)
                                    }) { Text("Save current") }
                                    OutlinedButton(enabled = !busy && data != null, onClick = {
                                        importLauncher.launch(arrayOf("application/json", "text/plain"))
                                    }, border = null) { Text("Import JSON") }
                                }
                            }
                            selected?.let { profile ->
                                item {
                                    Text("${profile.enabledModIds.size} selected IDs · ${if (profile.isProtected) "Protected" else "Saved"}")
                                    data?.inventoryError?.let { Text("Mod changes unavailable: $it", color = MaterialTheme.colorScheme.error) }
                                    TextButton(enabled = !busy, onClick = {
                                        nameRequest = LoadoutNameRequest("Duplicate profile", "${profile.name.take(70)} copy",
                                            "The original and its save links remain unchanged.") { model.copyAdvancedLoadout(profile, profile, it) }
                                    }) { Text("Duplicate") }
                                    TextButton(enabled = !busy, onClick = { export = profile; exportLauncher.launch("cinderbox-profile.json") }) {
                                        Text("Export metadata JSON")
                                    }
                                    Row {
                                        TextButton(enabled = !busy && !profile.isProtected, onClick = { noteRequest = profile }) { Text("Edit mod note") }
                                        TextButton(enabled = !busy && !profile.isProtected, onClick = { deleteRequest = profile }) { Text("Delete profile") }
                                    }
                                    ProfilePicker("Compare with", data?.profiles.orEmpty().filter { it.id != profile.id }, compareId, !busy) { compareId = it }
                                    compare?.takeIf { it.id != profile.id }?.let { other ->
                                        val diff = AdvancedLoadoutPolicy.compare(profile, other)
                                        Text("${diff.common} common · ${diff.onlyLeft.size} only in ${profile.name} · ${diff.onlyRight.size} only in ${other.name}",
                                            style = MaterialTheme.typography.bodySmall)
                                        Text("Only selected: ${diff.onlyLeft.sorted().joinToString().ifBlank { "none" }}", style = MaterialTheme.typography.bodySmall)
                                        Text("Only comparison: ${diff.onlyRight.sorted().joinToString().ifBlank { "none" }}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Row { Checkbox(checked = includeRequired, onCheckedChange = { includeRequired = it }, enabled = !busy)
                                        Text("Include installed required providers", modifier = Modifier.padding(top = 12.dp)) }
                                    Row { Checkbox(checked = omitMissing, onCheckedChange = { omitMissing = it }, enabled = !busy)
                                        Text("Explicitly omit missing root IDs from proposed copy", modifier = Modifier.padding(top = 12.dp)) }
                                    Button(enabled = !busy && data?.inventoryError == null, onClick = {
                                        run {
                                            val plan = model.previewAdvancedLoadout(profile, includeRequired, omitMissing)
                                            pendingPlan = plan to null
                                        }
                                    }, modifier = Modifier.testTag("cbmod14.review-loadout")) { Text("Review loadout switch") }
                                    Text("The reviewed target may be saved as a new profile without switching. Optional dependencies are not added.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            item {
                                data?.undoError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                data?.undo?.let { receipt ->
                                    Text("Last switch: ${receipt.label} · ${undoStatus.orEmpty().replace('_', ' ').lowercase()}")
                                    OutlinedButton(enabled = !busy && undoStatus == "UNDO_AVAILABLE", onClick = {
                                        run {
                                            pendingPlan = model.previewAdvancedLoadout(receipt.rollbackProfile(), false, false, receipt) to receipt
                                        }
                                    }, border = null) { Text("Review undo last switch") }
                                }
                                if (!embedded) TextButton(enabled = !busy, onClick = { onClose(); onManage() }) { Text("Open existing profile manager") }
                            }
                        }
                        1 -> {
                            item {
                                Text("A save link records a profile UUID only. It never applies the loadout when opening or syncing the save.",
                                    style = MaterialTheme.typography.bodySmall)
                                data?.saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                OutlinedTextField(search, { search = it }, singleLine = true, label = { Text("Find local save") }, modifier = Modifier.fillMaxWidth())
                            }
                            val saves = (data?.saves.orEmpty() + data?.saveBindings.orEmpty().keys).distinct().sorted().filter { it.contains(search,true) }
                            items(saves, key = { it }) { save ->
                                val linked = data?.saveBindings?.get(save)
                                val profile = data?.profiles?.firstOrNull { it.id == linked }
                                val exists = save in data?.saves.orEmpty()
                                Card(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(9.dp)) {
                                        Text(save, style = MaterialTheme.typography.titleSmall)
                                        Text(if (!exists) "Local save not observed" else "Local save", style = MaterialTheme.typography.bodySmall)
                                        Text(profile?.name ?: if (linked != null) "Linked profile missing" else "No linked profile")
                                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            TextButton(enabled = !busy && exists && selected != null && selected.id != linked, onClick = {
                                                val current = selected ?: return@TextButton
                                                run { model.bindAdvancedSave(save, current); message = "Save linked; no mods changed" }
                                            }) { Text("Link selected") }
                                            TextButton(enabled = !busy && linked != null, onClick = {
                                                run { model.bindAdvancedSave(save, null); message = "Save link removed" }
                                            }) { Text("Unlink") }
                                        }
                                        TextButton(enabled = !busy && profile != null, onClick = { selectedId = profile?.id; tab = 0 }) { Text("Review linked loadout") }
                                        TextButton(enabled = !busy && exists, onClick = {
                                            run {
                                                val captured = model.readSaveLoadoutWitness(save)
                                                if (captured == null) message = "No captured mod association for this save"
                                                else witness = save to captured
                                            }
                                        }) { Text("Review captured mods") }
                                    }
                                }
                            }
                            if (saves.isEmpty()) item { Text("No matching observed saves or saved links.") }
                        }
                        else -> {
                            item {
                                Text("Back up existing root config.json files for the selected profile. Private snapshots are not included in portable JSON. Restore is separate and requires the exact installed version.",
                                    style = MaterialTheme.typography.bodySmall)
                                data?.backupError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                Button(enabled = !busy && selected != null && data?.backupError == null, onClick = {
                                    val profile = selected ?: return@Button
                                    run { val backup = model.captureAdvancedConfigs(profile); message = "Backed up ${backup.items.size} configs" }
                                }) { Text("Back up selected configs") }
                            }
                            items(data?.backups.orEmpty(), key = { it.id }) { backup ->
                                Card(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(8.dp)) {
                                        Text(backup.label, style = MaterialTheme.typography.titleSmall)
                                        Text("${backup.items.size} files · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(backup.createdAt))}",
                                            style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = { expandedBackup = if (expandedBackup == backup.id) null else backup.id }) {
                                            Text(if (expandedBackup == backup.id) "Hide configs" else "Inspect configs")
                                        }
                                        if (expandedBackup == backup.id) {
                                            backup.items.forEach { item ->
                                                TextButton(enabled = !busy, onClick = { run { configReview = model.previewAdvancedConfig(backup.id, item.uniqueId) } }) {
                                                    Text("Review restore · ${item.uniqueId} v${item.version}")
                                                }
                                            }
                                        }
                                        TextButton(enabled = !busy, onClick = { backupToRemove = backup }) { Text("Remove private backup") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    pendingPlan?.let { (plan, undo) ->
        LoadoutReviewDialog(plan, undo != null, onClose = { pendingPlan = null }, onCopy = {
            pendingPlan = null
            nameRequest = LoadoutNameRequest("Save proposed loadout as copy", "${plan.source.name.take(67)} revised",
                "Preserves ${plan.target.enabledModIds.size} selected IDs; no mods changed.") { model.copyAdvancedLoadout(plan.source, plan.target, it) }
        }, onApply = { stopped ->
            pendingPlan = null
            run { val count = model.switchAdvancedLoadout(plan, stopped, undo); message = "Reviewed switch completed: $count folder changes" }
        })
    }
    nameRequest?.let { request ->
        var name by remember(request) { mutableStateOf(request.initial) }
        AlertDialog(onDismissRequest = { nameRequest = null }, title = { Text(request.title) },
            text = { Column { Text(request.details); OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("New name") }) } },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                nameRequest = null; run { selectedId = request.save(name).id; message = "Profile saved; no folders changed" }
            }) { Text("Save metadata") } },
            dismissButton = { TextButton(onClick = { nameRequest = null }) { Text("Cancel") } })
    }
    deleteRequest?.let { profile ->
        AlertDialog(onDismissRequest = { deleteRequest = null }, title = { Text("Delete profile?") },
            text = { Text("Delete ${profile.name} metadata only. Installed mods are unchanged. Existing save links will show a missing profile until relinked.") },
            confirmButton = { TextButton(onClick = { deleteRequest = null; run {
                model.deleteAdvancedLoadout(profile); message = "Profile deleted; no mods changed"
            } }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deleteRequest = null }) { Text("Cancel") } })
    }
    noteRequest?.let { profile ->
        var id by remember(profile) { mutableStateOf("") }
        var note by remember(profile) { mutableStateOf("") }
        AlertDialog(onDismissRequest = { noteRequest = null }, title = { Text("Profile mod note") },
            text = { Column {
                OutlinedTextField(id, { id = it; note = profile.notes[it.trim().lowercase(java.util.Locale.ROOT)].orEmpty() },
                    label = { Text("SMAPI UniqueID") }, singleLine = true)
                OutlinedTextField(note, { if (it.length <= 1200) note = it }, label = { Text("Note (blank removes it)") })
            } }, confirmButton = { TextButton(enabled = id.isNotBlank(), onClick = {
                noteRequest = null; run { model.saveAdvancedNote(profile, id, note); message = "Profile note saved" }
            }) { Text("Save") } }, dismissButton = { TextButton(onClick = { noteRequest = null }) { Text("Cancel") } })
    }
    witness?.let { (save, association) ->
        val current = data?.mods.orEmpty().groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
        Dialog(onDismissRequest = { witness = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxWidth(.94f).fillMaxHeight(.75f), shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(12.dp)) {
                    Text("Captured save mods", style = MaterialTheme.typography.titleLarge)
                    Text("Historical association from ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(association.capturedAt))}; not a current game requirement proof.")
                    LazyColumn(Modifier.weight(1f)) {
                        items(association.enabledMods.toList().sortedBy { it.uniqueID }) { mod ->
                            val matches = current[AdvancedLoadoutPolicy.key(mod.uniqueID)].orEmpty()
                            val local = matches.singleOrNull()
                            Text("${mod.uniqueID} · captured ${mod.version} · " + when {
                                matches.size > 1 -> "duplicate installed ID"
                                local == null -> "missing"
                                else -> "installed ${local.manifest.version}${if (!local.enabled) " (disabled)" else ""}"
                            }, modifier = Modifier.padding(5.dp))
                        }
                    }
                    Button(onClick = {
                        witness = null
                        nameRequest = LoadoutNameRequest("Create from captured mods", save.take(72), "Save historical IDs as metadata only; missing IDs are retained.") {
                            model.saveHistoricalLoadout(save, association, it)
                        }
                    }) { Text("Create profile copy") }
                    TextButton(onClick = { witness = null }) { Text("Close") }
                }
            }
        }
    }
    configReview?.let { review ->
        var stopped by remember(review) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { configReview = null }, title = { Text("Restore one configuration") },
            text = { Column {
                Text("${review.item.uniqueId} v${review.item.version}\n${review.folder}/config.json")
                Text("Access: ${review.provider}")
                Text(if (review.currentDigest == null) "Create missing config." else "Current config will be backed up before replacement.")
                Text("Backup checksum: ${review.item.digest.take(16)}…", style = MaterialTheme.typography.bodySmall)
                Row { Checkbox(stopped, { stopped = it }); Text("Game is fully closed", modifier = Modifier.padding(top = 12.dp)) }
            } },
            confirmButton = { TextButton(enabled = stopped, onClick = { configReview = null; run {
                model.restoreAdvancedConfig(review, stopped); message = "Configuration restored"
            } }) { Text("Restore config") } },
            dismissButton = { TextButton(onClick = { configReview = null }) { Text("Cancel") } })
    }
    backupToRemove?.let { backup ->
        AlertDialog(onDismissRequest = { backupToRemove = null }, title = { Text("Remove retained config backup?") },
            text = { Text("Deletes only private backup ${backup.label}; current mod configs remain unchanged.") },
            confirmButton = { TextButton(onClick = { backupToRemove = null; run { model.removeAdvancedConfigBackup(backup.id) } }) { Text("Remove backup") } },
            dismissButton = { TextButton(onClick = { backupToRemove = null }) { Text("Cancel") } })
    }
}

@Composable
private fun ProfilePicker(label: String, profiles: List<ModProfile>, selected: String?, enabled: Boolean, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled && profiles.isNotEmpty(), onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), border = null) {
            Text("$label: ${profiles.firstOrNull { it.id == selected }?.name ?: "Choose"}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            profiles.forEach { profile -> DropdownMenuItem(text = { Text(profile.name) }, onClick = { expanded = false; onSelect(profile.id) }) }
        }
    }
}

@Composable
internal fun LoadoutReviewDialog(plan: LoadoutPlan, undo: Boolean, onClose: () -> Unit, onCopy: (() -> Unit)?,
                                onApply: (Boolean) -> Unit, allowNoChanges: Boolean = false) {
    var stopped by remember(plan) { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(.94f).fillMaxHeight(.85f), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (undo) "Review undo" else "Review ${plan.source.name}", style = MaterialTheme.typography.titleLarge)
                Text("${plan.target.enabledModIds.size} selected · ${plan.preview.steps.size} folder changes")
                Text("Access: ${plan.provider ?: "Unavailable"}")
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    item {
                        Text("Added required: ${plan.included.sorted().joinToString().ifBlank { "none" }}")
                        Text("Explicitly omitted: ${plan.omitted.sorted().joinToString().ifBlank { "none" }}")
                        Text("Missing: ${plan.missing.sorted().joinToString().ifBlank { "none" }}")
                        Text("Ambiguous: ${plan.ambiguous.sorted().joinToString().ifBlank { "none" }}")
                    }
                    items(plan.issues + plan.preview.issues.map { it.message }) { issue ->
                        Text(issue, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    items(plan.preview.steps) { step ->
                        Text("${if (step.enable) "Enable" else "Disable"} ${step.name}\n${step.fromFolder} → ${step.toFolder}")
                    }
                }
                if (!undo && onCopy != null) TextButton(onClick = onCopy) { Text("Save proposed IDs as new profile") }
                if (!plan.canSwitch) Text("Unsafe folder changes must be resolved before switching.", color = MaterialTheme.colorScheme.error)
                else if (plan.issues.isNotEmpty() || plan.preview.issues.isNotEmpty() || plan.ambiguous.isNotEmpty())
                    Text("Compatibility warnings do not prevent switching. SMAPI may reject affected mods.", color = MaterialTheme.colorScheme.tertiary)
                Row { Checkbox(stopped, { stopped = it }); Text("Game is fully closed", modifier = Modifier.padding(top = 12.dp)) }
                Button(enabled = plan.canSwitch && stopped && (plan.filesystemWitness != null && plan.preview.steps.isNotEmpty() || allowNoChanges && plan.preview.steps.isEmpty() && plan.provider != null), onClick = { onApply(stopped) },
                    modifier = Modifier.fillMaxWidth().testTag("cbmod14.confirm-switch")) { Text(if (undo) "Undo reviewed switch" else "Apply reviewed switch") }
                TextButton(onClick = onClose) { Text("Cancel") }
            }
        }
    }
}
