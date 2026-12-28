package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import com.sdvsync.ui.policy.WorkspaceLayoutPolicy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sdvsync.mods.ModReplacementMode
import com.sdvsync.mods.UserscriptInstallPolicyStore.Edit
import com.sdvsync.ui.viewmodels.ModManagerState

/** Full available width/height on phones, sticky actions, one scrollable body. */
@Composable
internal fun ModArchiveReviewDialog(
    state: ModManagerState,
    matchesHead: Boolean,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onInstall: (Boolean) -> Unit,
    onDiscard: () -> Unit,
    onMode: (ModReplacementMode, Boolean) -> Unit,
    onCategory: (String) -> Unit,
    onBatchPolicy: (Edit, String?, String?) -> Unit,
    onAdvanced: (() -> Unit)? = null,
    onHealth: (() -> Unit)? = null,
    onDependencies: (() -> Unit)? = null
) {
    val busy = state.isPreparingReview || state.isApplyingReview
    val preview = state.pendingPreview.takeIf { matchesHead }
    var stopped by remember(preview?.approvalKey) { mutableStateOf(false) }
    val privileged = preview?.storageProvider?.let { it != "DIRECT" } == true
    var details by remember(state.pendingJobId, state.pendingDigest) { mutableStateOf(false) }
    var discardConfirm by remember(state.pendingJobId, state.pendingDigest, state.pendingModId,
        state.pendingFileId, state.pendingSource, state.pendingLabel, state.pendingBatchManaged) { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!state.isApplyingReview) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false,
            dismissOnBackPress = !state.isApplyingReview)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
            val availableHeight = minOf(maxHeight, (LocalConfiguration.current.screenHeightDp.dp - 24.dp).coerceAtLeast(1.dp))
            val compactActions = WorkspaceLayoutPolicy.stackActions(maxWidth.value, LocalDensity.current.fontScale)
            Surface(modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth()
                .heightIn(max = availableHeight).testTag("cbreview.dialog"),
                shape = MaterialTheme.shapes.large, tonalElevation = 4.dp) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Review mod installation", style = MaterialTheme.typography.titleLarge)
                    HorizontalDivider()
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                        .testTag("cbreview.body"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (matchesHead && state.pendingLabel.isNotBlank()) {
                            Text(state.pendingLabel, style = MaterialTheme.typography.titleMedium)
                            if (state.pendingModId.isNotBlank() || state.pendingFileId.isNotBlank())
                                Text(listOfNotNull(state.pendingModId.takeIf { it.isNotBlank() }?.let { "Mod $it" },
                                    state.pendingFileId.takeIf { it.isNotBlank() }?.let { "File $it" }).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall)
                        }
                        if (busy) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(if (state.isApplyingReview) "Applying reviewed action…" else "Checking archive and installed mods…",
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cbreview.loading"))
                        }
                        if (!busy && (!matchesHead || preview == null)) {
                            Text(if (!matchesHead && state.pendingReceiptReady) "Review changed. Refresh to inspect the current archive."
                                else state.pendingReviewError ?: "The archive has no safe installation preview.",
                                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("cbreview.error"))
                            Text("The downloaded archive is retained. Fix the reported problem and refresh; discarding is optional.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = onRefresh, modifier = Modifier.testTag("cbreview.retry")) { Text("Refresh review") }
                            if (onHealth != null) TextButton(onClick = onHealth, modifier = Modifier.testTag("cbmod08.review-health")) { Text("Diagnose installed mods") }
                        }
                        if (preview != null) {
                            val additions = preview.changes.count { it.action == "ADD" }
                            Text("${preview.changes.size} mods · $additions new · ${preview.changes.size - additions} existing",
                                style = MaterialTheme.typography.titleSmall)
                            if (!busy && state.pendingReviewError != null)
                                Text(state.pendingReviewError, color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall)
                            preview.inventoryWarning?.let { warning ->
                                Text(warning, color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall)
                                if (onHealth != null) TextButton(onClick = onHealth) { Text("Diagnose installed mods") }
                            }
                            ModInstallReviewOptions(state, onMode, onCategory, onBatchPolicy)
                            HorizontalDivider()
                            if (onDependencies != null && preview.manifests.isNotEmpty())
                                TextButton(onClick = onDependencies, enabled = !busy,
                                    modifier = Modifier.testTag("cbmod09.review-dependencies")) { Text("Review dependencies") }
                            Text("Proposed changes", style = MaterialTheme.typography.titleSmall)
                            preview.changes.forEach { change ->
                                Text("${change.action} · ${change.modName}", style = MaterialTheme.typography.bodyMedium)
                                Text("${change.folder} · +${change.added} / ↻${change.replaced} / −${change.removed} files",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Installation uses recoverable staging and retains snapshots.", style = MaterialTheme.typography.bodySmall)
                        }
                        if (matchesHead && state.pendingDigest.isNotBlank()) {
                            TextButton(onClick = { details = !details }) { Text(if (details) "Hide archive checksum" else "Archive checksum") }
                            if (details) Text("SHA-256: ${state.pendingDigest}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (onAdvanced != null) TextButton(onClick = onAdvanced, enabled = !state.isApplyingReview) { Text("Advanced local manager") }
                        state.importMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    HorizontalDivider()
                    if (discardConfirm) {
                        Text("Discard this archive without installing it?", style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { discardConfirm = false }, enabled = !busy) { Text("Back") }
                            TextButton(onClick = { discardConfirm = false; onDiscard() },
                                enabled = matchesHead && state.canDiscardReviewed,
                                modifier = Modifier.testTag("cbreview.discard-confirm")) { Text("Discard archive") }
                        }
                    } else {
                        val closeDiscard: @Composable (Modifier) -> Unit = { modifier ->
                            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = onClose, enabled = !state.isApplyingReview,
                                    modifier = Modifier.weight(1f)) { Text("Close") }
                                TextButton(onClick = { discardConfirm = true },
                                    enabled = matchesHead && state.canDiscardReviewed,
                                    modifier = Modifier.weight(1f).testTag("cbreview.discard")) { Text("Discard") }
                            }
                        }
                        if (privileged) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = stopped, onCheckedChange = { stopped = it }, enabled = !busy,
                                modifier = Modifier.testTag("cbreview.stopped"))
                            Text("I fully closed Cinderbox and Stardew Valley (${preview?.storageProvider})",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        val install: @Composable (Modifier) -> Unit = { modifier ->
                            Button(onClick = { onInstall(stopped) }, enabled = matchesHead && state.canInstallReviewed && (!privileged || stopped),
                                modifier = modifier.testTag("cbreview.install")) { Text("Install") }
                        }
                        if (compactActions) Column(Modifier.fillMaxWidth().testTag("cbwork08.review.stacked")) {
                            closeDiscard(Modifier.fillMaxWidth())
                            install(Modifier.fillMaxWidth())
                        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            closeDiscard(Modifier.weight(2f))
                            install(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
