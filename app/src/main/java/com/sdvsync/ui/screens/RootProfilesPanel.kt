package com.sdvsync.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.rootprofiles.RootProfileAction
import com.sdvsync.rootprofiles.RootProfileClient
import com.sdvsync.rootprofiles.RootProfilePlan
import com.sdvsync.rootprofiles.RootProfileResult
import com.sdvsync.ui.viewmodels.ModManagerState
import kotlinx.coroutines.launch

/** Root profiles are a separate opt-in launch route. Legacy profile deployment
 * stays unchanged and is not invoked by this picker. */
@Composable
internal fun RootProfilesButton(state: ModManagerState) {
    var visible by remember { mutableStateOf(false) }
    TextButton(
        onClick = { visible = true },
        modifier = Modifier.testTag("cbroot04.open"),
        enabled = !state.isLoading && !state.inventoryReconciling && !state.profileTransitionActive &&
            !state.profileRecoveryPending && !state.isApplyingBulkSelection && !state.isApplyingReview &&
            !state.isImportingArchive && state.deployment == null
    ) { Text("Root profiles (optional)") }
    if (visible) RootProfilesDialog(state) { visible = false }
}

@Composable
private fun RootProfilesDialog(state: ModManagerState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { RootProfileClient() }
    val prefs = remember(context) { context.getSharedPreferences("root_profiles", android.content.Context.MODE_PRIVATE) }
    var selected by remember(state.profiles) {
        mutableStateOf(state.profiles.firstOrNull { it.id == prefs.getString("profile", state.selectedProfileId) }
            ?: state.profiles.firstOrNull { it.id == state.selectedProfileId } ?: state.profiles.firstOrNull())
    }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<RootProfileResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<RootProfileAction?>(null) }
    var showDetails by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val plan = remember(selected, state.installedMods) {
        runCatching { RootProfilePlan.from(requireNotNull(selected) { "No local profile" }, state.installedMods) }
    }
    fun run(action: RootProfileAction) {
        if (busy) return
        val request = if (action.needsPlan) plan.getOrElse { error = it.message; return } else null
        busy = true; result = null; error = null
        scope.launch {
            try {
                result = client.run(action, request)
                if (result?.launched == true)
                    Toast.makeText(context, "Root profile active. Press Play.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                error = e.message ?: "Root operation interrupted. Check status before retrying."
            } finally { busy = false }
        }
    }
    androidx.activity.compose.BackHandler(enabled = busy) { }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Root profiles") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Optional KernelSU module. Copies selected mods once into private storage, then switches profiles with links. Stock Mods are kept unchanged. This is a separate root launch route under device qualification.")
                Box {
                    OutlinedButton(onClick = { menu = true }, enabled = !busy && state.profiles.isNotEmpty()) {
                        Text(selected?.name ?: "Select profile")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        state.profiles.forEach { profile ->
                            DropdownMenuItem(text = { Text(profile.name) }, onClick = { selected = profile; prefs.edit().putString("profile", profile.id).apply(); menu = false })
                        }
                    }
                }
                plan.fold(
                    onSuccess = { Text("${it.rows.size} mods · ${it.automaticallyIncluded.size} required dependencies added") },
                    onFailure = { Text(it.message ?: "Cannot prepare profile", color = MaterialTheme.colorScheme.error) }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { run(RootProfileAction.STATUS) }, enabled = !busy) { Text("Check status") }
                    OutlinedButton(onClick = { confirm = RootProfileAction.PREPARE }, enabled = !busy && plan.isSuccess) { Text("Prepare") }
                }
                OutlinedButton(onClick = { confirm = RootProfileAction.REFRESH }, enabled = !busy && plan.isSuccess, modifier = Modifier.fillMaxWidth()) {
                    Text("Refresh private library")
                }
                OutlinedButton(onClick = { confirm = RootProfileAction.RECOVER }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop / recover root session")
                }
                Text("Configuration and caches are shared between root profiles. Refresh is conflict-safe and retains older mod versions. Ordinary Cinderbox launches use stock Mods.")
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Root operation running. Do not press Play until activation is confirmed.")
                }
                result?.let {
                    Text(it.description, color = if (it.success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                    TextButton(onClick = { showDetails = !showDetails }) { Text(if (showDetails) "Hide receipt" else "Show receipt") }
                    if (showDetails) Text(it.output.take(7000), style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && plan.isSuccess, onClick = { confirm = RootProfileAction.LAUNCH },
                modifier = Modifier.testTag("cbroot04.launch")) { Text("Launch root profile") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } }
    )
    confirm?.let { action ->
        val explanation = when (action) {
            RootProfileAction.PREPARE -> "Cinderbox must be stopped. Create private copies of missing selected mods and stage links without changing stock Mods."
            RootProfileAction.REFRESH -> "Cinderbox must be stopped. Compare the selected stock mods, private data and original import baseline. Non-conflicting changes are preserved; conflicts block publication. Previous versions are retained."
            RootProfileAction.LAUNCH -> "Cinderbox must be stopped. Prepare this root profile, open its launcher and activate the isolated bind. Wait for the READY message before pressing Play. Stock Mods remain unchanged."
            RootProfileAction.RECOVER -> "This may close the correlated Cinderbox game session. Save and exit gameplay first. Only the recorded mount may be removed; private mod data is retained."
            RootProfileAction.STATUS -> ""
        }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Confirm root operation") },
            text = { Text(explanation) },
            confirmButton = { TextButton(onClick = { confirm = null; run(action) }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}
