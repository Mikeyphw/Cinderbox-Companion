package com.sdvsync.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.sdvsync.BuildConfig
import com.sdvsync.local.CinderboxReadAccess
import com.sdvsync.local.CinderboxDownloadDestination
import com.sdvsync.local.StorageCheck
import kotlinx.coroutines.launch
import com.sdvsync.local.LocalFolderReadPolicy
import com.sdvsync.local.LocalFolderState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Display-only fallback: results never enter the editable InstalledMod list. */
@Composable
internal fun LocalFolderAccessPanel(
    destination: LocalFolderReadPolicy.Destination,
    onFixAccess: () -> Unit,
    onRetryDirect: () -> Unit,
    showModPreview: Boolean = false,
    compact: Boolean = false
) {
    val context = LocalContext.current.applicationContext
    val access = remember(context) { CinderboxReadAccess(context) }
    val scope = rememberCoroutineScope()
    var writeCheck by remember(destination) { mutableStateOf<StorageCheck?>(null) }
    var writeBusy by remember(destination) { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var expanded by remember(destination) { mutableStateOf(!compact) }
    var selectionError by remember { mutableStateOf(false) }
    var observation by remember(destination) { mutableStateOf<CinderboxReadAccess.Observation?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            selectionError = !access.grant(destination, uri)
            revision++
        }
    }
    LifecycleResumeEffect(destination) {
        revision++
        onPauseOrDispose {}
    }
    LaunchedEffect(destination, revision) {
        observation = null
        writeCheck = null
        observation = withContext(Dispatchers.IO) { access.observe(destination) }
    }
    val current = observation
    Column(Modifier.fillMaxWidth().testTag("cbfinal03.access.${destination.name.lowercase(java.util.Locale.ROOT)}"),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(when (current?.state) {
            null -> "Checking ${destination.leaf} access…"
            LocalFolderState.MISSING -> "${destination.leaf} folder not found"
            LocalFolderState.UNAVAILABLE -> "${destination.leaf} cannot be read"
            LocalFolderState.UNSAFE -> "${destination.leaf} path needs review"
            LocalFolderState.READABLE -> when (current?.provider) {
                CinderboxReadAccess.Provider.DIRECT -> "${destination.leaf} · direct read access"
                CinderboxReadAccess.Provider.SHIZUKU -> "${destination.leaf} · Shizuku (read-only)"
                CinderboxReadAccess.Provider.ROOT -> "${destination.leaf} · Root (read-only)"
                else -> "${destination.leaf} · read-only folder access"
            }
        }, style = MaterialTheme.typography.titleSmall)
        if (compact) Row {
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide access details" else "Access details") }
            TextButton(onClick = { revision++; onRetryDirect() }) { Text("Retry") }
        }
        if (expanded) {
        if (current?.state == LocalFolderState.UNAVAILABLE)
            Text("No usable read provider was observed. Check Shizuku, the selected root mode, or grant the exact folder.",
                style = MaterialTheme.typography.bodySmall)
        if (current?.state == LocalFolderState.UNAVAILABLE || current?.state == LocalFolderState.MISSING) {
            current?.attempts.orEmpty().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        if (current?.state == LocalFolderState.UNSAFE)
            Text("Inspect the path in a file manager. Linked or ambiguous paths are not followed.",
                style = MaterialTheme.typography.bodySmall)
        current?.preview?.let { preview ->
            if (showModPreview) {
                Text("Read-only preview: ${preview.mods.size} readable manifests. Editing and updates require the normal inventory.",
                    style = MaterialTheme.typography.bodySmall)
                if (preview.incomplete) Text("Some entries could not be inspected or exceeded scan limits.",
                    style = MaterialTheme.typography.bodySmall)
                preview.mods.take(80).forEach { mod ->
                    Text("${mod.name} · ${mod.version}", style = MaterialTheme.typography.bodyMedium)
                }
                if (preview.mods.size > 80) Text("Showing first 80 readable manifests.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("${preview.visibleEntries} top-level entries observed. Read access does not authorize writes; deployment and edits require the selected provider and their transaction checks.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (selectionError) Text("Folder not accepted. Select StardewValley/desktop/${destination.leaf}.",
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (!BuildConfig.CBNX_LAB && current?.state != LocalFolderState.UNSAFE &&
            current?.provider in setOf(null, CinderboxReadAccess.Provider.NONE, CinderboxReadAccess.Provider.DOCUMENT_TREE)) {
            TextButton(onClick = { picker.launch(null) },
                modifier = Modifier.testTag("cbfinal03.choose.${destination.name.lowercase(java.util.Locale.ROOT)}")) {
                Text("Choose ${destination.leaf} folder")
            }
        }
        if (destination == LocalFolderReadPolicy.Destination.GAME_FILES && !BuildConfig.CBNX_LAB) {
            writeCheck?.let { result ->
                Text(if (result.writable) "Direct write probe passed; deployment checks still required."
                    else "Direct write unavailable: ${result.details}", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(enabled = !writeBusy && current?.state != LocalFolderState.UNSAFE, onClick = {
                writeBusy = true
                scope.launch {
                    try {
                        writeCheck = withContext(Dispatchers.IO) {
                            runCatching { CinderboxDownloadDestination.checkDirectWriteAccess() }
                                .getOrElse { StorageCheck(false, "Storage probe failed") }
                        }
                    } finally { writeBusy = false }
                }
            }) { Text(if (writeBusy) "Checking direct write…" else "Test direct write access") }
            if (android.os.Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
                TextButton(onClick = {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        android.net.Uri.parse("package:${context.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }.onFailure { onFixAccess() }
                }) { Text("Grant All Files access") }
            }
        }
        Row {
            TextButton(onClick = onFixAccess, modifier = Modifier.weight(1f)) { Text("Manage file access") }
            if (!compact) TextButton(onClick = { revision++; onRetryDirect() }, modifier = Modifier.weight(1f)) { Text("Retry") }
        }
        }
    }
}
