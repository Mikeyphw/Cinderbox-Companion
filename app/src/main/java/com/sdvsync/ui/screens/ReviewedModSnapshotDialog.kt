package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModSnapshot
import com.sdvsync.ui.viewmodels.ModManagerViewModel

@Composable
internal fun ReviewedModSnapshotDialog(model: ModManagerViewModel, snapshot: ModSnapshot,
    onClose: () -> Unit, onConfirm: (com.sdvsync.mods.ModFileManager.SnapshotRestoreReview, Boolean) -> Unit) {
    var review by remember(snapshot.id) { mutableStateOf<com.sdvsync.mods.ModFileManager.SnapshotRestoreReview?>(null) }
    var error by remember(snapshot.id) { mutableStateOf<String?>(null) }
    var stopped by remember(review) { mutableStateOf(false) }
    LaunchedEffect(snapshot.id) {
        runCatching { model.previewRetainedSnapshot(snapshot.id) }.onSuccess { review = it }
            .onFailure { error = it.message ?: "Snapshot review failed" }
    }
    val state by model.state.collectAsState()
    val approved = review
    AlertDialog(onDismissRequest = onClose, title = { Text("Review snapshot restore") },
        text = { Column {
            if (approved == null && error == null) CircularProgressIndicator()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (approved != null) {
                Text("${approved.uniqueId} · ${approved.version}\n${approved.folder}")
                Text("Access: ${approved.provider}")
                Text(if (approved.replacing) "Retain current mod before replacement." else "Restore missing mod folder.")
                Row { Checkbox(stopped, { stopped = it }); Text("The game is fully closed", modifier = Modifier.padding(top = 12.dp)) }
            }
        } },
        confirmButton = { TextButton(enabled = stopped && approved != null && !state.isRestoringSnapshot, onClick = {
            approved?.let { onConfirm(it, stopped) }
        }) { Text("Restore") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}
