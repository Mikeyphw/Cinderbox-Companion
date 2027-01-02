package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.rootprofiles.RootProfileAction
import com.sdvsync.rootprofiles.RootProfileOperations
import com.sdvsync.ui.viewmodels.ModManagerState
import com.sdvsync.ui.viewmodels.ModManagerViewModel

/** Integrated storage selector/launch route. No root access on composition;
 * no separate profile picker or mandatory preparation/status step. */
@Composable
internal fun RootEngineControls(model: ModManagerViewModel, state: ModManagerState) {
    val context = LocalContext.current
    val operation by RootProfileOperations.state.collectAsState()
    var details by remember { mutableStateOf(false) }
    var confirmRecovery by remember { mutableStateOf(false) }
    val busy = operation.busy || state.rootOperationBusy
    val locked = busy || state.rootInventoryChecking || state.isLoading || state.inventoryReconciling || state.profileTransitionActive ||
        state.profileRecoveryPending || state.isApplyingBulkSelection || state.isApplyingReview ||
        state.isImportingArchive || state.localModAction != null || state.deployment != null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (state.rootWorkspace.enabled) (if (state.rootWorkspace.nativeActivation) "Native SMAPI · zero-copy" else "Root storage · zero-copy") else "Stock storage",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = state.rootWorkspace.enabled, onCheckedChange = model::setRootEngine,
                enabled = !locked, modifier = Modifier.testTag("cbroot05.engine"))
        }
        if (state.rootWorkspace.enabled) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { model.runRootOperation(if (state.rootWorkspace.nativeActivation) RootProfileAction.NATIVE_LAUNCH else RootProfileAction.SYNC_LAUNCH) },
                    enabled = !locked && state.rootProfile != null && state.error == null,
                    modifier = Modifier.weight(1f).testTag("cbroot05.play")) {
                    Text(if (busy) "Working…" else "Play · ${state.rootProfile?.name ?: "select profile"}")
                }
                TextButton(onClick = { details = true }, modifier = Modifier.testTag("cbroot04.open")) {
                    Text("Root settings")
                }
            }
            if (busy) {
                val p = operation.progress
                if (p.percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { (p.percent ?: 0) / 100f }, modifier = Modifier.fillMaxWidth())
                Text(p.detail + if (p.mod.isNotBlank() && p.mod != "starting") " · ${p.mod}" else "",
                    style = MaterialTheme.typography.bodySmall)
            }
            operation.result?.let { result ->
                Text(result.description, color = if (result.success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (state.rootInventoryChecking) Text("Checking private inventory…", style = MaterialTheme.typography.bodySmall)
            else state.rootInventorySummary?.let { summary ->
                Text(summary, style = MaterialTheme.typography.bodySmall,
                    color = if (state.rootInventoryIssue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
            operation.failure?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Text(if (state.rootWorkspace.nativeActivation) "Play syncs changed mods, installs a qualified native SMAPI update if needed, and opens Cinderbox. The profile persists across launches." else "Play syncs changed mods and activates the profile. Press Play in Cinderbox only after Ready.",
                style = MaterialTheme.typography.bodySmall)
        } else {
            TextButton(enabled = !busy, onClick = {
                context.packageManager.getLaunchIntentForPackage("com.game.cinderbox")?.let {
                    runCatching { context.startActivity(it) }.onFailure {
                        android.widget.Toast.makeText(context, "Could not open Cinderbox", android.widget.Toast.LENGTH_SHORT).show()
                    }
                } ?: android.widget.Toast.makeText(context, "Cinderbox is not installed", android.widget.Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.testTag("cbroot05.open-stock")) { Text("Open Cinderbox") }
        }
    }
    if (details) AlertDialog(
        onDismissRequest = { details = false },
        title = { Text("Root storage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Install the matching KernelSU root module. Root selections are independent of stock folder states; private configs and caches are shared between root profiles.")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Native SMAPI (no bind mount)", modifier = Modifier.weight(1f))
                    Switch(checked = state.rootWorkspace.nativeActivation, onCheckedChange = model::setNativeRootActivation,
                        enabled = !locked, modifier = Modifier.testTag("cbsmapi.native"))
                }
                OutlinedButton(onClick = { model.refreshPrivateInventory() }, enabled = !busy && !state.rootInventoryChecking) { Text("Check private inventory") }
                Text("External private manifest and slot changes are reported without importing, deleting or republishing mods.")
                OutlinedButton(onClick = { model.runRootOperation(if (state.rootWorkspace.nativeActivation) RootProfileAction.NATIVE_STATUS else RootProfileAction.STATUS) },
                    enabled = !busy) { Text("Check status") }
                if (state.rootWorkspace.nativeActivation) {
                    Text("Requires an exact Android-qualified fork release. No unverified runtime or bind fallback will be installed.")
                    OutlinedButton(onClick = { model.runRootOperation(RootProfileAction.NATIVE_CLEAR) }, enabled = !busy) { Text("Clear native profile") }
                }
                OutlinedButton(onClick = { model.runRootOperation(if (state.rootWorkspace.nativeActivation) RootProfileAction.NATIVE_REFRESH else RootProfileAction.REFRESH) },
                    enabled = !locked && state.rootProfile != null) { Text("Verify and refresh all selected mods") }
                OutlinedButton(onClick = { confirmRecovery = true }, enabled = !busy) { Text("Stop / recover root session") }
                operation.result?.let { Text(it.output.takeLast(8000), style = MaterialTheme.typography.bodySmall) }
                Text(if (state.rootWorkspace.nativeActivation) "The last published native profile is used on ordinary icon launches until cleared. Close Cinderbox before switching or updating." else "Ordinary icon launches are not intercepted. An updated or unqualified Cinderbox APK blocks root activation without changing permissions.")
            }
        },
        confirmButton = { TextButton(onClick = { details = false }) { Text("Done") } }
    )
    if (confirmRecovery) AlertDialog(onDismissRequest = { confirmRecovery = false },
        title = { Text("Recover root session?") },
        text = { Text("Save and exit gameplay first. Recovery may close a verified Cinderbox session; private files are retained.") },
        confirmButton = { TextButton(onClick = { confirmRecovery = false; model.runRootOperation(RootProfileAction.RECOVER) }) { Text("Recover") } },
        dismissButton = { TextButton(onClick = { confirmRecovery = false }) { Text("Cancel") } })
}
