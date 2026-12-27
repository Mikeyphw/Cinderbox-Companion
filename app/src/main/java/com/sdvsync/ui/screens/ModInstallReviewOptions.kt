package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModReplacementMode
import com.sdvsync.mods.UserscriptInstallPolicyStore.Edit
import com.sdvsync.ui.viewmodels.ModManagerState
import java.util.Locale

@Composable
internal fun ModInstallReviewOptions(
    state: ModManagerState,
    onMode: (ModReplacementMode, Boolean) -> Unit,
    onCategory: (String) -> Unit,
    onBatchPolicy: (Edit, String?, String?) -> Unit = { _, _, _ -> }
) {
    val preview = state.pendingPreview ?: return
    val enabled = !state.isPreparingReview && !state.isApplyingReview
    val policy = state.pendingBatchPolicy
    var batch by remember(state.pendingJobId, state.pendingDigest) { mutableStateOf(false) }
    var category by remember(state.pendingJobId, state.pendingDigest, state.pendingCategory, policy?.revision) {
        mutableStateOf(state.pendingCategory)
    }
    if (policy != null) {
        Text("Registered batch ${policy.membership.batchId.take(12)}… · file ${policy.membership.index + 1}/${policy.membership.total}",
            modifier = Modifier.testTag("cbusf05.batch-identity"))
        Text("Default replacement for this batch", style = MaterialTheme.typography.titleSmall)
        for ((mode, label) in listOf(
            "ASK" to "Ask for every archive",
            "MERGE_FILES" to "Merge files for remaining batch",
            "CLEAN_REPLACE" to "Atomic clean replacement for remaining batch"
        )) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = policy.defaultMode == mode,
                    onClick = { onBatchPolicy(Edit.DEFAULT_MODE, null, mode) }, enabled = enabled,
                    modifier = Modifier.testTag("cbusf05.default.$mode"))
                TextButton(onClick = { onBatchPolicy(Edit.DEFAULT_MODE, null, mode) }, enabled = enabled) { Text(label) }
            }
        }
        Text("This only selects review choices. Every archive still requires Install reviewed archive.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (preview.requiresReplacement) {
        Text("Existing mod found. Choose replacement method.")
        if (policy == null && state.pendingJobId.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(batch, { batch = it }, enabled = enabled)
                Text("Use next choice for remaining currently queued mods")
            }
        }
        if (policy != null) {
            Text("Override only this archive", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { onBatchPolicy(Edit.ARCHIVE_MODE, null, null) }, enabled = enabled,
                modifier = Modifier.testTag("cbusf05.archive.inherit")) {
                Text(if (policy.archiveMode == null) "Using batch default" else "Use batch default")
            }
            TextButton(onClick = { onBatchPolicy(Edit.ARCHIVE_MODE, null, "ASK") }, enabled = enabled,
                modifier = Modifier.testTag("cbusf05.archive.ask")) { Text("Ask for this archive") }
        }
        for ((mode, label) in listOf(
            ModReplacementMode.MERGE_FILES to "Merge files — keep old files absent from the archive",
            ModReplacementMode.CLEAN_REPLACE to "Clean replacement — remove old files absent from the archive"
        )) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = state.pendingReplacement == mode,
                    onClick = { onMode(mode, batch) }, enabled = enabled,
                    modifier = Modifier.testTag("cbmod07.mode.${mode.name}"))
                TextButton(onClick = { onMode(mode, batch) }, enabled = enabled) { Text(label) }
            }
        }
        Text("Both retain the existing root config.json and use recoverable staging. Existing mods stay in their current folders.",
            style = MaterialTheme.typography.bodySmall)
        if (policy != null && preview.changes.count { it.action != "ADD" } > 1) {
            Text("Individual mod overrides", style = MaterialTheme.typography.titleSmall)
            preview.changes.filter { it.action != "ADD" }.take(128).forEach { change ->
                val id = change.uniqueId.lowercase(Locale.ROOT)
                Text("${change.modName} → ${change.folder}", style = MaterialTheme.typography.bodySmall)
                for ((mode, label) in listOf(
                    null to "Inherit archive",
                    "MERGE_FILES" to "Merge",
                    "CLEAN_REPLACE" to "Atomic clean"
                )) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = policy.modModes[id] == mode,
                            onClick = { onBatchPolicy(Edit.MOD_MODE, id, mode) }, enabled = enabled)
                        TextButton(onClick = { onBatchPolicy(Edit.MOD_MODE, id, mode) }, enabled = enabled) { Text(label) }
                    }
                }
            }
            if (preview.changes.count { it.action != "ADD" } > 128)
                Text("Use an archive default for replacements beyond the 128 individual-override limit.",
                    style = MaterialTheme.typography.bodySmall)
        }
    }
    if (policy != null && policy.modModes.isNotEmpty()) {
        TextButton(onClick = { onBatchPolicy(Edit.CLEAR_MOD_MODES, null, null) }, enabled = enabled,
            modifier = Modifier.testTag("cbusf05.overrides.clear")) { Text("Clear individual mod overrides") }
    }
    if (preview.changes.any { it.action == "ADD" } || policy != null) {
        if (policy != null) Text("Batch destination: ${policy.defaultCategory.ifBlank { "Mods root" }}",
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(value = category, onValueChange = { category = it },
            label = { Text("New mods: existing category path (optional)") }, singleLine = true,
            enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("cbmod07.category"))
        TextButton(onClick = { onCategory(category) }, enabled = enabled) {
            Text(if (policy == null) "Apply destination" else "Apply destination to this archive")
        }
        if (policy != null) {
            TextButton(onClick = { onBatchPolicy(Edit.DEFAULT_CATEGORY, null, category.trim()) }, enabled = enabled,
                modifier = Modifier.testTag("cbusf05.category.default")) { Text("Use destination for remaining batch") }
            TextButton(onClick = { onBatchPolicy(Edit.ARCHIVE_CATEGORY, null, null) }, enabled = enabled,
                modifier = Modifier.testTag("cbusf05.category.inherit")) { Text("Use batch destination") }
        }
        Text("Leave blank for Mods root. Category must already exist. Existing mods are not moved.", style = MaterialTheme.typography.bodySmall)
    }
    if (!state.pendingPolicyReady) Text("Policy unavailable or unsafe. Installation is disabled until reviewed choices are valid.",
        color = MaterialTheme.colorScheme.error)
    if (state.isPreparingReview) LinearProgressIndicator(Modifier.fillMaxWidth())
}
