package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModReplacementMode
import com.sdvsync.ui.viewmodels.ModManagerState

@Composable
internal fun ModInstallReviewOptions(
    state: ModManagerState,
    onMode: (ModReplacementMode, Boolean) -> Unit,
    onCategory: (String) -> Unit
) {
    val preview = state.pendingPreview ?: return
    val enabled = !state.isPreparingReview && !state.isApplyingReview
    var batch by remember(state.pendingJobId, state.pendingDigest) { mutableStateOf(false) }
    var category by remember(state.pendingJobId, state.pendingDigest, state.pendingCategory) {
        mutableStateOf(state.pendingCategory)
    }
    if (preview.requiresReplacement) {
        Text("Existing mod found. Choose replacement method.")
        if (state.pendingJobId.isNotBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(batch, { batch = it }, enabled = enabled)
                Text("Use next choice for remaining currently queued mods")
            }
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
    }
    if (preview.changes.any { it.action == "ADD" }) {
        OutlinedTextField(value = category, onValueChange = { category = it },
            label = { Text("New mods: existing category path (optional)") }, singleLine = true,
            enabled = enabled, modifier = Modifier.fillMaxWidth().testTag("cbmod07.category"))
        TextButton(onClick = { onCategory(category) }, enabled = enabled) { Text("Apply destination") }
        Text("Leave blank for Mods root. Existing mods are not moved.", style = MaterialTheme.typography.bodySmall)
    }
    if (state.isPreparingReview) LinearProgressIndicator(Modifier.fillMaxWidth())
}
