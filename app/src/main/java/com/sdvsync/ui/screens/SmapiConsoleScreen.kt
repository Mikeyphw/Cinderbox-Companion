package com.sdvsync.ui.screens

import android.content.Intent
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sdvsync.console.*
import com.sdvsync.BuildConfig
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.sdvsync.mods.ModReviewQueue
import java.io.File
import kotlinx.coroutines.CancellationException
import android.content.ClipboardManager
import android.content.ClipData
import org.koin.compose.koinInject
import java.text.DateFormat
import java.util.Date

/** Shared log and command console. Navigation never creates an independent tailer. */
@Composable
fun SmapiConsoleScreen(onBack: (() -> Unit)?) {
    val engine: LiveConsoleEngine = koinInject()
    val context = LocalContext.current
    val state by engine.state.collectAsState()
    val commandState by consoleCommands.state.collectAsState()
    var commandText by remember { mutableStateOf("") }
    var commandMenu by remember { mutableStateOf(false) }
    var bridgeInstallMessage by remember { mutableStateOf<String?>(null) }
    var stagingBridge by remember { mutableStateOf(false) }
    val hasBridgeAsset = remember { runCatching { context.assets.open("console-bridge.zip").use { true } }.getOrDefault(false) }
    LaunchedEffect(Unit) { while (true) { consoleCommands.expire(); delay(500) } }
    val overlayStatus by ConsoleOverlayService.status.collectAsState()
    var overlayMessage by remember { mutableStateOf<String?>(null) }
    val overlayPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        overlayMessage = if (Settings.canDrawOverlays(context))
            "Overlay allowed. Tap Floating console to start." else "Display over other apps permission was not granted."
    }
    var notificationsEnabled by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    fun enableNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }
    }
    fun toggleOverlay() {
        overlayMessage = null
        if (overlayStatus == OverlayStatus.RUNNING) {
            ConsoleOverlayService.stop(context)
        } else if (Settings.canDrawOverlays(context)) {
            ConsoleOverlayService.start(context)
        } else try {
            overlayPermission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")))
        } catch (_: RuntimeException) {
            overlayMessage = "Enable Display over other apps for Companion in Android settings."
        }
    }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(engine, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
            val lease = engine.acquire()
            try { awaitCancellation() } finally { lease.close() }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) engine.select(ConsoleMode.DOCUMENT, uri)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) engine.select(ConsoleMode.TREE, uri)
    }
    var historicalId by rememberSaveable { mutableStateOf<String?>(null) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var search by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf(LogLevel.ALL.name) }
    var filterOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var historyOpen by remember { mutableStateOf(false) }
    var clearOpen by remember { mutableStateOf(false) }
    var uploadConfirm by remember { mutableStateOf<ConsoleUploadTarget?>(null) }
    var uploading by remember { mutableStateOf(false) }
    var uploadedUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var uploadError by remember { mutableStateOf<String?>(null) }
    val uploadScope = rememberCoroutineScope()
    fun copyUrl(url: String) {
        (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("SMAPI log URL", url))
    }
    uploadConfirm?.let { target -> AlertDialog(onDismissRequest = { uploadConfirm = null },
        title = { Text("Upload SMAPI log?") },
        text = { Text("Uploads the complete selected log (up to 8 MiB): ${if (target.selection.mode == ConsoleMode.DOCUMENT) "Selected document" else target.selection.kind.filename} · ${target.observation.provider}. Sends it to smapi.io. Anyone with the link can view it; logs may contain personal information. The link will be copied to your clipboard.") },
        confirmButton = { TextButton(onClick = {
            uploadConfirm = null; uploading = true; uploadError = null; uploadedUrl = null
            uploadScope.launch {
                try {
                    uploadedUrl = engine.uploadCurrentLog(target)
                    copyUrl(requireNotNull(uploadedUrl))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { uploadError = "Upload failed or the log changed. Reopen the upload confirmation and check storage access and internet." }
                finally { uploading = false }
            }
        }) { Text("Upload and copy URL") } },
        dismissButton = { TextButton(onClick = { uploadConfirm = null }) { Text("Cancel") } }) }
    val archive = state.history.firstOrNull { it.id == historicalId }
    val selected = archive ?: state.current
    val historical = archive != null
    val listState = rememberLazyListState()
    val visible = remember(selected?.lines, level, search) {
        val wanted = LogLevel.valueOf(level)
        var current: LogLevel? = null
        selected?.lines.orEmpty().mapNotNull { line ->
            logLevel(line)?.let { current = it }
            if ((wanted == LogLevel.ALL || wanted == current) && line.contains(search, ignoreCase = true))
                line to current else null
        }
    }
    LaunchedEffect(visible, follow, historical) {
        if (follow && !historical && visible.isNotEmpty()) listState.scrollToItem(visible.lastIndex)
    }
    LaunchedEffect(historicalId) { if (historicalId != null && visible.isNotEmpty()) listState.scrollToItem(0) }
    LaunchedEffect(historicalId, state.history) {
        if (historicalId != null && archive == null) historicalId = null
    }
    fun openFile() { picker.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) }

    if (clearOpen) AlertDialog(onDismissRequest = { clearOpen = false },
        title = { Text("Clear saved sessions?") },
        text = { Text("Deletes archived console snapshots on this device. The current session and actual SMAPI log are retained.") },
        confirmButton = { TextButton(onClick = { clearOpen = false; historicalId = null; engine.clearHistory() }) { Text("Clear history") } },
        dismissButton = { TextButton(onClick = { clearOpen = false }) { Text("Cancel") } })

    Column(Modifier.fillMaxSize().background(Dark.Background).testTag("cbfinal.console.screen").padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            Text("Console", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            InlineAction(if (state.status == ConsoleStatus.PAUSED) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                if (state.status == ConsoleStatus.PAUSED) "Resume live console" else "Pause live console",
                !historical, { engine.pause(state.status != ConsoleStatus.PAUSED) })
            Box {
                InlineAction(Icons.Outlined.History, "Session history", true, { historyOpen = true })
                DropdownMenu(expanded = historyOpen, onDismissRequest = { historyOpen = false }) {
                    DropdownMenuItem(text = { Text("Live session") }, onClick = { historicalId = null; historyOpen = false })
                    state.history.forEach { session ->
                        DropdownMenuItem(text = { Column {
                            Text(DateFormat.getDateTimeInstance().format(Date(session.startedAt)))
                            Text("${session.source} · ${session.lines.size} lines", style = MaterialTheme.typography.bodySmall)
                        } }, onClick = { historicalId = session.id; historyOpen = false })
                    }
                    DropdownMenuItem(text = { Text("Clear saved sessions") }, enabled = state.history.isNotEmpty(),
                        onClick = { historyOpen = false; clearOpen = true })
                }
            }
            Box {
                InlineAction(Icons.Outlined.MoreVert, "Console options", true, { menuOpen = true })
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    ConsoleLogKind.entries.forEach { kind ->
                        val label = if (kind == ConsoleLogKind.LIVE) "Live log" else "Crash log"
                        val selectedKind = state.mode != ConsoleMode.DOCUMENT && state.kind == kind
                        DropdownMenuItem(text = { Text(label + (if (selectedKind) " ✓" else "")) }, onClick = {
                            menuOpen = false; historicalId = null; engine.selectKind(kind)
                        })
                    }
                    DropdownMenuItem(text = { Text("Automatic log discovery") }, onClick = {
                        menuOpen = false; historicalId = null; engine.select(ConsoleMode.AUTO)
                    })
                    DropdownMenuItem(text = { Text("Select SMAPI log file") }, enabled = !BuildConfig.CBNX_LAB, onClick = { menuOpen = false; historicalId = null; openFile() })
                    DropdownMenuItem(text = { Text("Select ErrorLogs folder") }, enabled = !BuildConfig.CBNX_LAB, onClick = {
                        menuOpen = false; historicalId = null; folderPicker.launch(null)
                    })
                    DropdownMenuItem(text = { Text(if (uploading) "Uploading log…" else "Upload log to smapi.io") },
                        enabled = !BuildConfig.CBNX_LAB && !historical && state.uploadTarget != null && !uploading,
                        onClick = { menuOpen = false; uploadConfirm = state.uploadTarget })
                    DropdownMenuItem(text = { Text("Retry log access") }, onClick = { menuOpen = false; engine.retry() })
                }
            }
        }
        val status = when {
            historical -> "Saved session · ${archive?.ended ?: "Closed"}"
            state.status == ConsoleStatus.PAUSED -> "Paused"
            state.status == ConsoleStatus.WATCHING -> "Watching · ${state.provider}"
            state.status == ConsoleStatus.NO_LOG -> "No readable SMAPI log found"
            else -> "Discovering SMAPI logs…"
        }
        Text(if (historical) status else "$status · ${if (state.mode == ConsoleMode.DOCUMENT) "Selected document" else state.kind.filename}", color = if (state.status == ConsoleStatus.NO_LOG && !historical) Dark.Warn else Dark.Muted,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cbfinal11.console.status"))
        if (!BuildConfig.CBNX_LAB) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { toggleOverlay() }, enabled = overlayStatus != OverlayStatus.STARTING,
                    modifier = Modifier.testTag("cbfinal11.overlay.toggle")) {
                    Icon(Icons.Outlined.OpenInNew, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(when (overlayStatus) {
                        OverlayStatus.RUNNING -> "Close floating console"
                        OverlayStatus.STARTING -> "Starting floating console…"
                        else -> "Floating console"
                    })
                }
                if (overlayStatus == OverlayStatus.RUNNING)
                    Text("Visible over other apps", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            }
            if (!notificationsEnabled) TextButton(onClick = { enableNotifications() }) { Text("Enable console notifications") }
            (overlayMessage ?: if (overlayStatus == OverlayStatus.FAILED)
                "Floating console could not start. Check overlay permission and retry." else null)?.let {
                Text(it, color = Dark.Warn, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (uploading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        uploadError?.let { Text(it, color = Dark.Warn, style = MaterialTheme.typography.bodySmall) }
        uploadedUrl?.let { url ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(url, modifier = Modifier.weight(1f), color = Dark.Ink, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { copyUrl(url) }) { Text("Copy URL") }
            }
        }
        selected?.let { Text(it.source, color = Dark.Muted, style = MaterialTheme.typography.bodySmall) }
        state.sourceError?.let { Text(it, color = Dark.Warn, style = MaterialTheme.typography.bodySmall) }
        if (state.historyError) Text("Could not save or read session history.", color = Dark.Warn, style = MaterialTheme.typography.bodySmall)
        if (state.status == ConsoleStatus.NO_LOG && state.current != null && !historical)
            Text("Showing the last readable session.", color = Dark.Warn, style = MaterialTheme.typography.bodySmall)
        if ((selected?.gaps ?: 0) > 0) Text("Some earlier output was outside the retained read window.", color = Dark.Warn,
            style = MaterialTheme.typography.bodySmall)
        if (selected?.trimmed == true) Text("Older lines trimmed to the session history limit.", color = Dark.Muted,
            style = MaterialTheme.typography.bodySmall)
        if (selected == null && !historical) TextButton(onClick = { openFile() }, enabled = !BuildConfig.CBNX_LAB) { Text("Select SMAPI log file") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(value = search, onValueChange = { search = it.take(200) }, modifier = Modifier.weight(1f).padding(vertical = 6.dp),
                placeholder = { Text("Search log") }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
            Box {
                InlineAction(Icons.Outlined.FilterList, "Filter log levels", true, { filterOpen = true })
                DropdownMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                    LogLevel.entries.forEach {
                        DropdownMenuItem(text = { Text(it.label + if (level == it.name) " ✓" else "") },
                            onClick = { level = it.name; filterOpen = false })
                    }
                }
            }
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth().testTag("cbfinal11.console.lines")) {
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
                Text(if (selected == null) "Waiting for readable log output." else "No matching complete lines.", color = Dark.Muted)
            }
        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (historical) "Saved snapshot" else "Follow latest", modifier = Modifier.weight(1f))
            if (historical) TextButton(onClick = { historicalId = null }) { Text("Go live") }
            else Switch(checked = follow, onCheckedChange = { follow = it })
        }
        if (!historical && !BuildConfig.CBNX_LAB) {
            var stagingPerformance by remember { mutableStateOf(false) }
            val hasPerformanceAsset = remember { runCatching { context.assets.open("cinderbox-performance.zip").use { true } }.getOrDefault(false) }
            var performanceInstallMessage by remember { mutableStateOf<String?>(null) }
            if (hasPerformanceAsset) TextButton(enabled = !stagingPerformance, onClick = {
                stagingPerformance = true
                uploadScope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val queue = ModReviewQueue(context.filesDir)
                            check(!queue.hasPending()) { "Finish the existing mod review first" }
                            val temp = File.createTempFile("performance-", ".zip", context.cacheDir)
                            try {
                                context.assets.open("cinderbox-performance.zip").use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                                queue.enqueue(temp, "Cinderbox Performance", "local", "")
                            } finally { temp.delete() }
                        }
                        performanceInstallMessage = "Performance diagnostics staged. Review in Mods, install and restart the game."
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) { performanceInstallMessage = error.message ?: "Unable to stage performance mod" }
                    finally { stagingPerformance = false }
                }
            }) { Text("Review performance mod installation") }
            performanceInstallMessage?.let { Text(it, color = Dark.Muted, style = MaterialTheme.typography.bodySmall) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    commandState.ready -> "Command bridge ready"
                    commandState.diagnostics?.allowsCommands == false -> "Bridge incompatible"
                    commandState.connected -> "Game not ready"
                    else -> "Command bridge"
                }, modifier = Modifier.weight(1f))
                Switch(checked = commandState.enabled, onCheckedChange = { consoleCommands.enable(it) })
            }
            if (commandState.enabled) {
                Text(commandState.feedback, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                val diagnostic = commandState.diagnostics
                if (commandState.connected) {
                    if (diagnostic != null) {
                        Text(diagnostic.label, style = MaterialTheme.typography.bodySmall)
                        Text(diagnostic.queueMessage,
                            color = if (diagnostic.allowsCommands) Dark.Muted else Dark.Warn,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("cbsc01.bridge.compatibility"))
                        if (diagnostic.catalog == BridgeCatalogStatus.UNAVAILABLE || diagnostic.catalog == BridgeCatalogStatus.UNKNOWN)
                            Text("Command suggestions unavailable; commands can still be entered manually when ready.",
                                color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    } else Text("Legacy bridge · no runtime diagnostics", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                }
                val upgradeLegacy = commandState.connected && diagnostic == null
                if (!commandState.connected || upgradeLegacy) {
                    Text(if (upgradeLegacy) "Update to bundled bridge ${BridgeDiagnostics.BUNDLED_VERSION} for compatibility diagnostics, then restart Cinderbox."
                        else "Install and enable the bridge mod, then restart Cinderbox. If installed, check SMAPI logs for CB_CONSOLE_BRIDGE diagnostic codes.",
                        color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    if (hasBridgeAsset) TextButton(enabled = !stagingBridge, onClick = {
                        stagingBridge = true
                        uploadScope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val queue = ModReviewQueue(context.filesDir)
                                    check(!queue.hasPending()) { "Finish the existing mod review first" }
                                    val temp = File.createTempFile("console-bridge-", ".zip", context.cacheDir)
                                    try {
                                        context.assets.open("console-bridge.zip").use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
                                        queue.enqueue(temp, "Cinderbox Console Bridge", "local", "")
                                    } finally { temp.delete() }
                                }
                                bridgeInstallMessage = "Bridge staged. Open Mods to install, then restart the game."
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: Exception) { bridgeInstallMessage = error.message ?: "Unable to stage bridge" }
                            finally { stagingBridge = false }
                        }
                    }) { Text("Review bridge installation") }
                    bridgeInstallMessage?.let { Text(it, color = Dark.Muted, style = MaterialTheme.typography.bodySmall) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextField(value = commandText, onValueChange = { commandText = it.take(1024) }, singleLine = true,
                        placeholder = { Text("SMAPI command") }, modifier = Modifier.weight(1f).testTag("cbfinal12.command.input"),
                        enabled = commandState.ready && !commandState.busy)
                    Box {
                        IconButton(onClick = { commandMenu = true }, enabled = commandState.ready) { Icon(Icons.Outlined.History, "Command history and suggestions") }
                        DropdownMenu(expanded = commandMenu, onDismissRequest = { commandMenu = false }) {
                            val prefix = commandText.substringBefore(' ').trim()
                            val matches = commandState.suggestions.filter { it.name.startsWith(prefix, ignoreCase = true) }.take(20)
                            commandState.history.take(10).forEach { old -> DropdownMenuItem(text = { Text(old) }, onClick = { commandText = old; commandMenu = false }) }
                            matches.forEach { item -> DropdownMenuItem(text = { Column { Text(item.name); if (item.description.isNotBlank()) Text(item.description, style = MaterialTheme.typography.bodySmall, maxLines = 2) } },
                                onClick = { commandText = item.name + " "; commandMenu = false }) }
                            if (commandState.history.isEmpty() && matches.isEmpty()) DropdownMenuItem(text = { Text("No suggestions") }, onClick = { commandMenu = false })
                        }
                    }
                    TextButton(onClick = { if (consoleCommands.submit(commandText)) commandText = "" },
                        enabled = commandState.ready && !commandState.busy && commandText.isNotBlank(), modifier = Modifier.testTag("cbfinal12.command.send")) { Text("Send") }
                }
            }
        }
    }
}
