package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModReplacementMode
import com.sdvsync.mods.UserscriptInstallPolicyStore.Edit
import com.sdvsync.ui.viewmodels.ModManagerState
import java.util.Locale

/** One accessible touch target instead of a radio button plus a second full-size button. */
@Composable
private fun ReviewChoice(selected: Boolean, label: String, enabled: Boolean,
                         onClick: () -> Unit, tag: String = "") {
    val modifier = if (tag.isBlank()) Modifier else Modifier.testTag(tag)
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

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
    var batchOptions by remember(state.pendingJobId, state.pendingDigest) { mutableStateOf(false) }
    var categoryOptions by remember(state.pendingJobId, state.pendingDigest) { mutableStateOf(state.pendingCategory.isNotEmpty()) }
    var overridesOpen by remember(state.pendingJobId, state.pendingDigest) { mutableStateOf(false) }
    var category by remember(state.pendingJobId, state.pendingDigest, state.pendingCategory, policy?.revision) {
        mutableStateOf(state.pendingCategory)
    }
    if (policy != null) {
        Text("Batch ${policy.membership.index + 1}/${policy.membership.total} · ${policy.membership.batchId.take(12)}…",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cbusf05.batch-identity"))
        TextButton(onClick = { batchOptions = !batchOptions }) {
            Text(if (batchOptions) "Hide batch defaults" else "Batch defaults: ${policy.defaultMode.replace('_', ' ').lowercase()}")
        }
        if (batchOptions) {
            for ((mode, label) in listOf("ASK" to "Ask for every archive",
                "MERGE_FILES" to "Merge remaining files", "CLEAN_REPLACE" to "Atomic clean replacement")) {
                ReviewChoice(policy.defaultMode == mode, label, enabled,
                    { onBatchPolicy(Edit.DEFAULT_MODE, null, mode) }, "cbusf05.default.$mode")
            }
            Text("Defaults select review choices, not install approval.", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (preview.requiresReplacement) {
        Text("Replace existing mods", style = MaterialTheme.typography.titleSmall)
        if (policy == null && state.pendingJobId.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(batch, { batch = it }, enabled = enabled)
                Text("Apply next choice to remaining queued mods", style = MaterialTheme.typography.bodySmall)
            }
        }
        for ((mode, label) in listOf(
            ModReplacementMode.MERGE_FILES to "Merge files — retain other files",
            ModReplacementMode.CLEAN_REPLACE to "Clean replacement — remove obsolete files"
        )) {
            ReviewChoice(state.pendingReplacement == mode, label, enabled,
                { onMode(mode, batch) }, "cbmod07.mode.${mode.name}")
        }
        if (policy != null && batchOptions) {
            TextButton(onClick = { onBatchPolicy(Edit.ARCHIVE_MODE, null, null) }, enabled = enabled,
                modifier = Modifier.testTag("cbusf05.archive.inherit")) {
                Text(if (policy.archiveMode == null) "Using batch default" else "Use batch default")
            }
            TextButton(onClick = { onBatchPolicy(Edit.ARCHIVE_MODE, null, "ASK") }, enabled = enabled,
                modifier = Modifier.testTag("cbusf05.archive.ask")) { Text("Ask for this archive") }
        }
        Text("Existing folders and root config.json are retained.", style = MaterialTheme.typography.bodySmall)
        if (policy != null && preview.changes.count { it.action != "ADD" } > 1) {
            TextButton(onClick = { overridesOpen = !overridesOpen }) {
                Text(if (overridesOpen) "Hide individual overrides" else "Individual mod overrides")
            }
            if (overridesOpen) {
                preview.changes.filter { it.action != "ADD" }.take(128).forEach { change ->
                    val id = change.uniqueId.lowercase(Locale.ROOT)
                    Text("${change.modName} → ${change.folder}", style = MaterialTheme.typography.bodySmall)
                    for ((mode, label) in listOf(null to "Inherit archive", "MERGE_FILES" to "Merge", "CLEAN_REPLACE" to "Atomic clean")) {
                        ReviewChoice(policy.modModes[id] == mode, label, enabled, { onBatchPolicy(Edit.MOD_MODE, id, mode) })
                    }
                }
                if (preview.changes.count { it.action != "ADD" } > 128)
                    Text("Use an archive default beyond the 128 individual-override limit.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (policy != null && policy.modModes.isNotEmpty()) {
        TextButton(onClick = { onBatchPolicy(Edit.CLEAR_MOD_MODES, null, null) }, enabled = enabled,
            modifier = Modifier.testTag("cbusf05.overrides.clear")) { Text("Clear individual mod overrides") }
    }
    if (preview.changes.any { it.action == "ADD" } || policy != null) {
        TextButton(onClick = { categoryOptions = !categoryOptions }) {
            Text(if (categoryOptions) "Hide destination options" else "New mod destination: ${state.pendingCategory.ifBlank { "Mods root" }}")
        }
        if (categoryOptions) {
            if (policy != null) Text("Batch destination: ${policy.defaultCategory.ifBlank { "Mods root" }}",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = category, onValueChange = { category = it },
                label = { Text("Existing category path (optional)") }, singleLine = true,
                enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("cbmod07.category"))
            TextButton(onClick = { onCategory(category) }, enabled = enabled) { Text("Apply destination") }
            if (policy != null) {
                TextButton(onClick = { onBatchPolicy(Edit.DEFAULT_CATEGORY, null, category.trim()) }, enabled = enabled,
                    modifier = Modifier.testTag("cbusf05.category.default")) { Text("Use destination for remaining batch") }
                TextButton(onClick = { onBatchPolicy(Edit.ARCHIVE_CATEGORY, null, null) }, enabled = enabled,
                    modifier = Modifier.testTag("cbusf05.category.inherit")) { Text("Use batch destination") }
            }
            Text("Blank = Mods root. Existing mods do not move.", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (!state.pendingPolicyReady && !state.isPreparingReview)
        Text("Installation disabled until review choices are valid.", color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
}
