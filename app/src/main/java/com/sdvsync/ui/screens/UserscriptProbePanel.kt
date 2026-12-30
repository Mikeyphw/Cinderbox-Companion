package com.sdvsync.ui.screens

import com.sdvsync.util.JsonText

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import com.sdvsync.mods.UserscriptBatchRegistry
import com.sdvsync.mods.UserscriptNativeAdmission
import com.sdvsync.mods.ModDownloadManager
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.BuildConfig
import org.koin.compose.koinInject
import java.io.File
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.UserscriptProbe
import com.sdvsync.ui.components.StardewCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun UserscriptProbePanel() {
    val probe = UserscriptProbe.INSTANCE
    val context = LocalContext.current
    val directory = remember(context) { File(context.filesDir, "userscript-batches-v1") }
    val registry = remember(directory) { UserscriptBatchRegistry(directory) }
    val runs = remember(context) { File(context.filesDir, "userscript-batch-runs-v1") }
    val nexus: NexusModSource? = if (!BuildConfig.CBNX_LAB) koinInject<NexusModSource>() else null
    val manager: ModDownloadManager? = if (!BuildConfig.CBNX_LAB) koinInject<ModDownloadManager>() else null
    var confirmDownloads by remember { mutableStateOf(false) }
    var confirmRemembered by remember { mutableStateOf(false) }
    val trust = remember(context) { File(context.noBackupFilesDir, "userscript-trusted-browser-v1") }
    var hasTrust by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf<UserscriptBatchRegistry.Summary?>(null) }
    var state by remember { mutableStateOf(probe.snapshot()) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        while (true) {
            state = probe.snapshot()
            hasTrust = withContext(Dispatchers.IO) { runCatching { probe.hasRememberedBrowser(trust) }.getOrDefault(false) }
            summary = withContext(Dispatchers.IO) { runCatching { registry.summary() }.getOrNull() }
            delay(1000)
        }
    }
    StardewCard {
        Column(Modifier.fillMaxWidth().padding(12.dp).testTag("cbusf02.probe"),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("NexusBatchDownloadX batch management", style = MaterialTheme.typography.titleSmall)
            Text("Pair for diagnostics, register identities, or explicitly allow batch downloads through the native manager. Nexus API keys and browser cookies are never exchanged.",
                style = MaterialTheme.typography.bodySmall)
            val counts = summary
            Text(if (counts == null) "Batch registry unavailable" else "Registered batches: ${counts.registered} · Staging: ${counts.staging} · Capacity: 32",
                modifier = Modifier.testTag("cbusf03.registry-summary"))
            if (counts != null) {
                counts.latestId?.let { id ->
                    Text("Latest batch: ${id.take(12)}… · ${counts.latestState} · ${counts.latestReceived}/${counts.latestTotal} files",
                        modifier = Modifier.testTag("cbusf03.latest-receipt"))
                }
            }
            if (state.listening) {
                Text(if (state.downloadsEnabled) "Batch download orchestration enabled" else if (state.batchEnabled) "Batch registration enabled for this window" else "Diagnostics only · batch registration off",
                    modifier = Modifier.testTag("cbusf03.registration-mode"))
                Text(if (state.seconds < 0) "Direct connection enabled · authenticated replies: ${state.pings}" else "Window: ${state.seconds}s · authenticated replies: ${state.pings}",
                    modifier = Modifier.testTag("cbusf02.status"))
                val code = state.code
                if (code != null) {
                    Text("One-time code: $code", modifier = Modifier.testTag("cbusf02.code"))
                    Text("In NexusBatchDownloadX, open Cinderbox → Pair & test within two minutes.")
                } else if (hasTrust && state.remembered) {
                    Text("Remembered browser can reconnect automatically. No new code needed.")
                } else if (!state.paired) {
                    Text("Code expired or attempts exhausted. Start a fresh window.")
                } else Text("Paired. Use Test connection in the NexusBatchDownloadX Cinderbox panel.")
            } else Text("Connection test is off.")
            if (failed) Text("Could not open the test window. Check private registry availability and stop any other Cinderbox probe.",
                color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy && !hasTrust && !state.remembered, onClick = {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { probe.start() } }
                        failed = result.isFailure
                        state = probe.snapshot()
                        busy = false
                    }
                }, modifier = Modifier.testTag("cbusf02.start"), border = null) {
                    Text(if (state.listening) "Restart test" else "Start test")
                }
                TextButton(enabled = !busy && (state.listening || hasTrust), onClick = {
                    busy = true
                    scope.launch {
                        failed = withContext(Dispatchers.IO) { runCatching { probe.revokeRemembered(trust) }.isFailure }
                        state = probe.snapshot()
                        busy = false
                    }
                }, modifier = Modifier.testTag("cbusf02.stop")) { Text("Stop / revoke") }
            }
            OutlinedButton(enabled = !busy && counts != null && !hasTrust && !state.remembered, onClick = {
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { probe.startBatchRegistration(directory) } }
                    failed = result.isFailure
                    state = probe.snapshot()
                    busy = false
                }
            }, modifier = Modifier.testTag("cbusf03.start-registration"), border = null) { Text("Start batch registration") }
            if (nexus != null && manager != null) {
                OutlinedButton(enabled = !busy && counts != null && !hasTrust && !state.remembered, onClick = { confirmDownloads = true },
                    modifier = Modifier.testTag("cbusf04.start-downloads"), border = null) { Text("Start batch download window") }
                Button(enabled = !busy && counts != null && (!state.remembered || !hasTrust), onClick = { confirmRemembered = true },
                    modifier = Modifier.testTag("cbusf09.direct")) {
                    Text(if (hasTrust) "Restore direct connection" else "Enable direct connection")
                }
                if (confirmRemembered) AlertDialog(
                    onDismissRequest = { confirmRemembered = false },
                    title = { Text("Remember this browser?") },
                    text = { Text("Authorize once with a code. Future Cinderbox sessions reconnect automatically while the app is running. Native downloads and archive review keep their existing safeguards. Stop / revoke removes browser access until you authorize again.") },
                    confirmButton = { TextButton(onClick = {
                        confirmRemembered = false
                        busy = true
                        scope.launch {
                            failed = withContext(Dispatchers.IO) { runCatching {
                                probe.startRememberedDownloads(directory, runs,
                                    UserscriptNativeAdmission(context.applicationContext, nexus, manager), trust)
                            }.isFailure }
                            state = probe.snapshot()
                            busy = false
                        }
                    }) { Text("Enable direct connection") } },
                    dismissButton = { TextButton(onClick = { confirmRemembered = false }) { Text("Cancel") } }
                )
                if (confirmDownloads) AlertDialog(
                    onDismissRequest = { confirmDownloads = false },
                    title = { Text("Allow native batch downloads?") },
                    text = { Text("A paired userscript may request fresh Nexus links for one registered batch. Cinderbox downloads into its existing native review queue. Every batch archive requires explicit review, including when a batch installation policy is selected. Stopping the window stops new handoffs, not already admitted native downloads.") },
                    confirmButton = { TextButton(onClick = {
                        confirmDownloads = false
                        busy = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    probe.startBatchDownloads(directory, runs,
                                        UserscriptNativeAdmission(context.applicationContext, nexus, manager))
                                }
                            }
                            failed = result.isFailure
                            state = probe.snapshot()
                            busy = false
                        }
                    }) { Text("Allow downloads") } },
                    dismissButton = { TextButton(onClick = { confirmDownloads = false }) { Text("Cancel") } }
                )
            }
            if (nexus != null && manager != null) {
                val admission = remember(nexus, manager, context) {
                    UserscriptNativeAdmission(context.applicationContext, nexus, manager)
                }
                UserscriptBatchControls(probe, directory, runs, admission, state.downloadsEnabled)
            }
            Text("Registration-only windows accept complete Stardew Valley file lists into the private registry. Download windows additionally permit native admission. Direct connection remembers one browser across app restarts.",
                style = MaterialTheme.typography.bodySmall)
            Text("Keep Cinderbox running. Temporary windows end after ten minutes or process death; direct connection resumes when Cinderbox opens.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Both surfaces use one live coordinator; controls compare the reviewed revision. */
@Composable
internal fun UserscriptBatchControls(probe: UserscriptProbe, directory: File, runs: File,
                                    admission: UserscriptNativeAdmission, windowOpen: Boolean,
                                    onReview: (() -> Unit)? = null, onOperations: (() -> Unit)? = null) {
    var offset by remember { mutableStateOf(0) }
    var snapshot by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var saved by remember { mutableStateOf<List<String>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(offset) {
        snapshot = null
        while (true) {
            val result = withContext(Dispatchers.IO) { runCatching { probe.batchStatus(offset) }.getOrNull() }
            snapshot = result?.takeIf { it.status == 200 }?.let { runCatching { JSONObject(JsonText.comments(it.body)) }.getOrNull() }
            if (snapshot == null && offset > 0) { offset = 0; break }
            delay(1500)
        }
    }
    if (!windowOpen) {
        TextButton(enabled = !busy, onClick = {
            scope.launch {
                saved = withContext(Dispatchers.IO) { runCatching { probe.savedRuns(directory, runs) }.getOrNull() }
                if (saved == null) message = "Saved batch registry unavailable."
            }
        }, modifier = Modifier.testTag("cbusf06.saved")) { Text("Open saved batch") }
        saved?.let { ids ->
            if (ids.isEmpty()) Text("No saved runs.")
            ids.forEach { id ->
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { probe.openSavedBatch(directory, runs, admission, id) }.getOrNull()
                        }
                        val opened = result?.takeIf { it.status == 200 }?.let { runCatching { JSONObject(JsonText.comments(it.body)) }.getOrNull() }
                        if (opened != null) { offset = 0; snapshot = opened; saved = null }
                        else message = "Could not open saved run."
                        busy = false
                    }
                }) { Text(id.take(16) + "…") }
            }
        }
    }
    val current = snapshot
    if (current == null) {
        Text("Open a saved run or start a registered batch in the userscript Cinderbox panel.", style = MaterialTheme.typography.bodySmall)
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        return
    }
    if (!windowOpen) Text("Local management only. Re-pair and start the same registered list for new links.",
        style = MaterialTheme.typography.bodySmall)
    fun dispatch(action: String, index: Int) {
        if (busy) return
        // Capture the displayed identity and revision; a newer state refuses the command.
        val batch = current.getString("batch")
        val revision = current.getLong("revision").toString()
        val page = offset
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { probe.batchControl(batch, revision, action, index, page) }.getOrNull()
            }
            val updated = result?.takeIf { it.status == 200 }?.let { runCatching { JSONObject(JsonText.comments(it.body)) }.getOrNull() }
            if (updated != null) {
                if (offset == page) snapshot = updated
                message = if (updated.optBoolean("requested"))
                    "Native action requested. Wait for the download journal to confirm."
                else "Batch state saved."
            } else message = "Action refused or state changed. Refresh and inspect before retrying."
            busy = false
        }
    }
    Text("Batch ${current.getString("batch").take(12)}…", style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.testTag("cbusf06.batch"))
    val paused = current.getBoolean("paused")
    Text(if (paused) "New handoffs paused" else "New handoffs enabled")
    val counts = current.getJSONObject("counts")
    Text("${current.optInt("installed")} installation confirmed · ${current.optInt("discarded")} discarded · ${counts.optInt("REVIEW")} awaiting review",
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("cbusf07.outcomes"))
    if (current.optInt("unverified") > 0)
        Text("${current.optInt("unverified")} legacy completions are not confirmed installations.", style = MaterialTheme.typography.bodySmall)
    if (counts.optInt("REVIEW") > 0 && onReview != null)
        TextButton(onClick = onReview) { Text("Install next archive (global queue)") }
    if (counts.optInt("BLOCKED") + counts.optInt("FAILED") > 0 && onOperations != null)
        TextButton(onClick = onOperations) { Text("Inspect operation history") }
    Text(listOf("READY", "SUBMITTING", "ADMITTED", "PAUSED", "REVIEW", "COMPLETE", "BLOCKED", "FAILED", "CANCELLED")
        .mapNotNull { key -> counts.optInt(key).takeIf { it > 0 }?.let { "$it ${key.lowercase()}" } }
        .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(enabled = !busy, onClick = { dispatch(if (paused) "RESUME_BATCH" else "PAUSE_BATCH", 0) },
            modifier = Modifier.testTag("cbusf06.pause")) { Text(if (paused) "Resume handoffs" else "Pause handoffs") }
        TextButton(enabled = !busy, onClick = { confirmation = "CANCEL_PENDING" to 0 },
            modifier = Modifier.testTag("cbusf06.cancel-pending")) { Text("Cancel pending") }
    }
    val rows = current.getJSONArray("rows")
    for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        val index = row.getInt("index")
        val item = row.getString("item")
        val status = row.getString("state")
        val rank = row.getInt("rank")
        val received = row.getLong("received")
        val total = row.getLong("bytes")
        Text("${index + 1}. $item · $status · priority ${rank + 1}",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("cbusf06.row.$index"))
        Text(batchDiagnostic(row.optString("reason")), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("cbusf07.reason.$index"))
        if (total > 0) {
            val fraction = (received.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
            LinearProgressIndicator(progress = { fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
            Text("${(fraction * 100).toInt()}% · $received / $total bytes", style = MaterialTheme.typography.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (status == "READY") {
                TextButton(enabled = !busy, onClick = { dispatch("UP", index) }) { Text("Up") }
                TextButton(enabled = !busy, onClick = { dispatch("DOWN", index) }) { Text("Down") }
            }
            if (status == "ADMITTED") TextButton(enabled = !busy, onClick = { dispatch("PAUSE", index) }) { Text("Pause") }
            if (status == "PAUSED") TextButton(enabled = !busy, onClick = { dispatch("RESUME", index) }) { Text("Resume") }
            if (status in setOf("READY", "ADMITTED", "PAUSED", "BLOCKED"))
                TextButton(enabled = !busy, onClick = { confirmation = "CANCEL" to index }) { Text("Cancel") }
            if (row.optBoolean("retryable"))
                TextButton(enabled = !busy, onClick = { confirmation = "RETRY" to index }) { Text("Retry") }
        }
    }
    val total = current.getInt("total")
    Row {
        TextButton(enabled = offset > 0 && !busy, onClick = { offset = (offset - 20).coerceAtLeast(0) }) { Text("Previous") }
        Text("${offset + 1}–${minOf(offset + 20, total)} / $total",
            modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = offset + 20 < total && !busy, onClick = { offset += 20 }) { Text("Next") }
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    confirmation?.let { (action, index) ->
        // Bind confirmation to the current displayed batch/revision rather than a later poll.
        val confirmedBatch = remember(action, index) { current.getString("batch") }
        val confirmedRevision = remember(action, index) { current.getLong("revision") }
        AlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(if (action == "RETRY") "Retry exact file?" else "Cancel download?") },
            text = { Text(if (action == "CANCEL_PENDING")
                "Cancel only unallocated files in this batch. Already admitted downloads and archive reviews remain."
                else if (action == "RETRY") "Retry is permitted only for known safe failures. A fresh Nexus authorization is required."
                else "Cancel this exact download. Installed mods and pending archive reviews are not removed.") },
            confirmButton = { TextButton(onClick = {
                confirmation = null
                if (current.getString("batch") == confirmedBatch && current.getLong("revision") == confirmedRevision) dispatch(action, index)
                else message = "Batch changed; inspect the updated state and confirm again."
            }, enabled = !busy) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Back") } })
    }
}


internal fun batchDiagnostic(reason: String): String = when (reason) {
    "AWAITING_LINK" -> "Waiting for fresh Nexus authorization."
    "RETRY_DELAY", "ADMISSION_BUSY" -> "Waiting for retry or native capacity."
    "RATE_LIMITED" -> "Nexus rate limit; respect cooldown before retry."
    "AUTH_REQUIRED" -> "Sign in to Nexus and request fresh authorization."
    "NO_NXM" -> "Exact file did not expose an NXM link."
    "DUPLICATE" -> "An exact-file request already exists; inspect Downloads."
    "ADMISSION_REFUSED" -> "Native admission refused; inspect Downloads."
    "RESOLVING" -> "Resolving exact Nexus file."
    "QUEUED" -> "Waiting in native queue."
    "TRANSFERRING" -> "Downloading archive."
    "VALIDATING" -> "Validating archive."
    "INSTALLING" -> "Installation in progress."
    "AWAITING_REVIEW" -> "Archive ready; explicit approval required."
    "INSTALL_CONFIRMED" -> "Native journal confirmed installation; historical outcome, not current inventory."
    "COMPLETION_UNVERIFIED" -> "Legacy completion; installation not confirmed."
    "DISCARDED" -> "Archive discarded without installation."
    "CANCELLED", "CANCELLED_PENDING" -> "Download cancelled."
    "TRANSFER_FAILED" -> "Transfer failed before installation; fresh link required."
    "INTERRUPTED" -> "Transfer interrupted before validation; fresh link required."
    "VERIFY_REQUIRED" -> "Outcome uncertain; inspect Mods and operation history before retry."
    "TRACKING_UNAVAILABLE", "OUTCOME_UNAVAILABLE" -> "Local evidence unavailable; do not replay blindly."
    "IDENTITY_MISMATCH" -> "Exact job identity mismatch; manual inspection required."
    "MISSING_RECEIPT" -> "No matching durable receipt; manual inspection required."
    "PAUSED" -> "Transfer paused."
    else -> "Outcome unavailable; inspect Downloads."
}
