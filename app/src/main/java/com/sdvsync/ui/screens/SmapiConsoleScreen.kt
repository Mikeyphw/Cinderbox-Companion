package com.sdvsync.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A bounded, read-only view of an explicitly selected SMAPI log.
 * No permission escalation, fabricated connection, shell input or command delivery.
 * A new session may replace its log; re-open the document if the provider retains the old inode.
 */
private suspend fun readLogTail(context: Context, uri: Uri): List<String> = withContext(Dispatchers.IO) {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw IOException("Cannot open SMAPI log")
    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
        val channel = input.channel
        val size = channel.size()
        val start = (size - 128 * 1024).coerceAtLeast(0L)
        channel.position(start)
        val bytes = ByteArray((size - start).toInt())
        var offset = 0
        while (offset < bytes.size) {
            val count = input.read(bytes, offset, bytes.size - offset)
            if (count <= 0) break
            offset += count
        }
        decodeLogTail(bytes, offset, start > 0)
    }
}

@Composable
fun SmapiConsoleScreen(onBack: (() -> Unit)?) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var selectedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var paused by rememberSaveable { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var search by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf(LogLevel.ALL.name) }
    var filterOpen by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var failure by remember { mutableStateOf(false) }
    var observed by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            selectedUri = uri.toString()
            lines = emptyList()
            failure = false
            observed = false
            paused = false
        }
    }

    LaunchedEffect(selectedUri, paused, owner) {
        val uri = selectedUri?.let(Uri::parse) ?: return@LaunchedEffect
        if (paused) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                try {
                    lines = readLogTail(context, uri)
                    failure = false
                    observed = true
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    failure = true
                }
                delay(1200)
            }
        }
    }

    val visible = remember(lines, level, search) {
        val selected = LogLevel.valueOf(level)
        var current: LogLevel? = null
        lines.mapNotNull { line ->
            logLevel(line)?.let { current = it }
            if ((selected == LogLevel.ALL || selected == current) &&
                line.contains(search, ignoreCase = true)) line to current else null
        }
    }
    LaunchedEffect(visible, follow) {
        if (follow && visible.isNotEmpty()) listState.scrollToItem(visible.lastIndex)
    }

    Column(Modifier.fillMaxSize().testTag("cbfinal.console.screen").padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Console", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { picker.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }) {
                Icon(Icons.Outlined.FolderOpen, "Open SMAPI log")
            }
            IconButton(onClick = { paused = !paused }, enabled = selectedUri != null) {
                Icon(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, if (paused) "Resume" else "Pause")
            }
            Box {
                IconButton(onClick = { filterOpen = true }) { Icon(Icons.Outlined.FilterList, "Filter log levels") }
                DropdownMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                    LogLevel.entries.forEach {
                        DropdownMenuItem(text = { Text(it.label) }, onClick = { level = it.name; filterOpen = false })
                    }
                }
            }
        }
        Text(when {
            selectedUri == null -> "Select SMAPI-latest.txt"
            failure -> "Log unavailable. Reopen the file or check access."
            paused -> "Paused"
            observed -> "Watching selected log • read only"
            else -> "Opening log…"
        }, color = if (failure) Dark.Warn else Dark.Muted, style = MaterialTheme.typography.bodySmall)
        TextField(value = search, onValueChange = { search = it.take(200) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            placeholder = { Text("Search log") }, singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, null) },
            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
        if (failure && lines.isNotEmpty()) Text("Showing the last readable snapshot.", color = Dark.Warn)
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            items(visible) { (line, severity) ->
                Text(line, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    color = when (severity) {
                        LogLevel.ERROR -> MaterialTheme.colorScheme.error
                        LogLevel.WARN -> Dark.Warn
                        LogLevel.TRACE, LogLevel.DEBUG -> Dark.Muted
                        else -> Dark.Ink
                    }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            if (visible.isEmpty()) item {
                Text(if (selectedUri == null) "Open a log to start watching new output." else if (failure) "Check log access." else "No matching complete lines.", color = Dark.Muted)
            }
        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
            Text("Follow latest", modifier = Modifier.weight(1f))
            Switch(checked = follow, onCheckedChange = { follow = it })
        }
        Text("Command input requires a Cinderbox-compatible bridge.", color = Dark.Muted,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 12.dp))
    }
}
