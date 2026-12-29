package com.sdvsync.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.sdvsync.mods.ModRequirementsAssessor
import com.sdvsync.mods.ModRequirementsReport
import com.sdvsync.mods.RequirementVerdict
import com.sdvsync.mods.NexusDownloadPresentation
import com.sdvsync.mods.ModDownloadRecord
import com.sdvsync.mods.models.RemoteMod
import com.sdvsync.mods.models.RemoteModFile
import com.sdvsync.mods.models.ModDownloadProgress
import com.sdvsync.mods.models.ModDownloadState
import com.sdvsync.mods.ModDownloadPreferences
import com.sdvsync.mods.api.NexusModPageLinks
import com.sdvsync.mods.api.NexusBrowserHandoff
import com.sdvsync.mods.api.NexusBrowserLauncher
import com.sdvsync.ui.components.HtmlText
import com.sdvsync.ui.components.toHtmlIfFormatted
import com.sdvsync.mods.api.NexR2Display
import com.sdvsync.ui.components.BottomTab
import com.sdvsync.ui.components.StardewBottomBar
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.ModDetailViewModel
import kotlinx.coroutines.launch

/** One native overview; every download remains an exact-file request to the existing manager. */
@Composable
fun ApprovedModDetailScreen(
    viewModel: ModDetailViewModel,
    onBack: () -> Unit,
    onReviewFiles: () -> Unit,
    onSelectTab: (BottomTab) -> Unit,
    requestedFileId: String? = null,
    showLegacyBottomBar: Boolean = true,
    onOpenDownloads: () -> Unit = {}
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val prefs = remember(context) { context.getSharedPreferences("ux05_mod_bookmarks", Context.MODE_PRIVATE) }
    var savedCards by remember(prefs) { mutableStateOf(readSavedCards(prefs.getString("cards", null))) }
    androidx.lifecycle.compose.LifecycleResumeEffect(prefs) {
        savedCards = readSavedCards(prefs.getString("cards", null))
        onPauseOrDispose {}
    }
    val mod = state.mod
    if (mod == null) {
        Column(Modifier.fillMaxSize().background(Dark.Background).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, "Back") }
                Text("Nexus mod", style = MaterialTheme.typography.titleLarge, color = Dark.Ink)
            }
            if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                Text("Mod details unavailable", color = Dark.Ink)
                TextButton(onClick = viewModel::retryDetails) { Text("Retry") }
            }
        }
        return
    }
    val card = remember(mod) { mod.asCard() }
    ApprovedModDetailContent(
        mod, state.files, state.requirements ?: ModRequirementsAssessor.assess(mod, null),
        state.fileListError, card.id in savedCards, onBack, onReviewFiles, onSelectTab,
        onToggleSaved = {
            val next = toggleSavedCard(readSavedCards(prefs.getString("cards", null)), card)
            prefs.edit().putString("cards", savedCardsJson(next.values)).apply()
            savedCards = next
        },
        onDownloadForReview = viewModel::installFile,
        downloadProgress = state.downloadProgress,
        requestInFlight = state.isDownloading,
        downloadError = state.error,
        downloadErrorUrl = state.downloadErrorUrl,
        onOpenExternal = { url -> uriHandler.openUri(url) },
        onBrowserHandoff = { url -> NexusBrowserLauncher.open(context, url) },
        requestedFileId = requestedFileId,
        showLegacyBottomBar = showLegacyBottomBar,
        records = state.downloadRecords,
        isLoadingFiles = state.isLoadingFiles,
        resolvingFileId = state.resolvingFileId,
        admissionMessage = state.admissionMessage,
        onRetryFiles = viewModel::retryDetails,
        onOpenDownloads = onOpenDownloads
    )
}

@Composable
private fun ModDetailCover(mod: RemoteMod) {
    val providerImage = NexR2Display.imageUrl(mod.pictureUrl)
    if (providerImage != null) Box(Modifier.fillMaxWidth().heightIn(max = 176.dp).height(160.dp)
        .clip(RoundedCornerShape(12.dp)).background(Dark.Paper2).testTag("cinderbox.mod-detail.cover")) {
        AsyncImage(model = providerImage, contentDescription = "Provider image for " + mod.name,
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    } else Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(Dark.Paper2)
        .testTag("cinderbox.mod-detail.cover"), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Extension, "No provider image", tint = Dark.Faint, modifier = Modifier.size(32.dp))
    }
}

@Composable
fun ApprovedModDetailContent(
    mod: RemoteMod,
    files: List<RemoteModFile>,
    requirements: ModRequirementsReport,
    fileError: String?,
    saved: Boolean,
    onBack: () -> Unit,
    onReviewFiles: () -> Unit,
    onSelectTab: (BottomTab) -> Unit,
    onToggleSaved: () -> Unit,
    onDownloadForReview: (String) -> Unit = {},
    downloadProgress: ModDownloadProgress = ModDownloadProgress(),
    requestInFlight: Boolean = false,
    downloadError: String? = null,
    downloadErrorUrl: String? = null,
    onOpenExternal: (String) -> Unit = {},
    onBrowserHandoff: (String) -> Unit = {},
    requestedFileId: String? = null,
    showLegacyBottomBar: Boolean = true,
    records: List<ModDownloadRecord> = emptyList(),
    isLoadingFiles: Boolean = false,
    resolvingFileId: String? = null,
    admissionMessage: String? = null,
    onRetryFiles: () -> Unit = {},
    onOpenDownloads: () -> Unit = {}
) {
    val context = LocalContext.current
    val preferenceRevision by ModDownloadPreferences.revision.collectAsState()
    val approvalRequired = remember(context, preferenceRevision) { ModDownloadPreferences.requiresApproval(context) }
    var fileIdQuery by rememberSaveable(mod.modId, requestedFileId) { mutableStateOf(requestedFileId.orEmpty()) }
    val selectedFile = requestedFileId?.let { NexusDownloadPresentation.exactFile(mod.modId, it, files) }
    val visibleFiles = remember(fileIdQuery, files) { if (fileIdQuery.isBlank()) files else files.filter { it.fileId == fileIdQuery.trim() } }
    val displayedGroups = remember(files, visibleFiles, fileIdQuery) {
        if (fileIdQuery.isBlank()) NexR2Display.groupedFiles(files) else NexR2Display.groupedFiles(visibleFiles)
    }
    val duplicateIds = remember(files) { files.groupingBy { it.fileId }.eachCount().filterValues { it > 1 }.keys }
    val recordsByFile = remember(records) {
        records.groupBy { it.fileId }.mapValues { (id, rows) -> NexusDownloadPresentation.latestForFile(id, rows) }
    }
    val downloadBusy = requestInFlight
    val busy = requestInFlight
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // There are exactly three overview items and one optional exact-file item before the files heading.
    val filesIndex = 3 + if (requestedFileId != null) 1 else 0
    Column(Modifier.fillMaxSize().background(Dark.Background).testTag("cinderbox.screen.mod-detail")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("cinderbox.mod-detail.back")) {
                Icon(Icons.Outlined.ArrowBack, "Back", tint = Dark.Ink)
            }
            Text("Nexus mod", color = Dark.Muted, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { scope.launch { scroll.animateScrollToItem(filesIndex) } },
                modifier = Modifier.testTag("cbfinal09.detail.jump-files")) {
                Icon(Icons.Outlined.FolderOpen, "Jump to files", tint = Dark.Ink)
            }
            IconButton(onClick = onOpenDownloads, modifier = Modifier.testTag("cbfinal09.detail.downloads")) {
                Icon(Icons.Outlined.FileDownload, "Open downloads", tint = Dark.Ink)
            }
            IconButton(onClick = onToggleSaved, modifier = Modifier.testTag("cinderbox.mod-detail.saved")) {
                Icon(if (saved) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkBorder,
                    if (saved) "Remove saved mod" else "Save mod", tint = if (saved) Dark.Forest else Dark.Ink)
            }
        }
        // Immediate feedback belongs to the selected request, not a different transfer elsewhere.
        if (requestInFlight || downloadError != null || admissionMessage != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                if (requestInFlight) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("Resolving file ${resolvingFileId.orEmpty()}…", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                }
                admissionMessage?.let { Text(it, color = Dark.Forest, style = MaterialTheme.typography.bodySmall) }
                downloadError?.let { Text(it, color = Dark.Danger, style = MaterialTheme.typography.bodySmall) }
                downloadErrorUrl?.takeIf { NexusModPageLinks.safeExternalHttps(it) != null }?.let { fallback ->
                    TextButton(onClick = { onBrowserHandoff(fallback) }) { Text("Open selected file in Iceraven") }
                }
            }
        }
        LazyColumn(state = scroll, modifier = Modifier.weight(1f).testTag("cinderbox.mod-detail.list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (requestedFileId != null) item(key = "requested") {
                Column(Modifier.fillMaxWidth().testTag("cbnx01.id-lookup.result"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Requested Nexus file #$requestedFileId", color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
                    if (selectedFile == null) {
                        Text(if (isLoadingFiles) "Loading exact file…" else "This exact file is not in the loaded provider list (or is ambiguous). No different file will be selected.", color = Dark.Warn)
                        if (fileError != null) Text("Nexus file list unavailable.", color = Dark.Warn)
                    } else {
                        Text(NexR2Display.text(selectedFile.fileName, 120), color = Dark.Ink)
                        Text("Verified in the current provider file list · ID ${selectedFile.fileId}", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                        val blocked = NexusDownloadPresentation.blocksNewAdmission(recordsByFile[selectedFile.fileId])
                        Button(enabled = !downloadBusy && !isLoadingFiles && !blocked && fileError == null,
                            onClick = { onDownloadForReview(selectedFile.fileId) },
                            modifier = Modifier.fillMaxWidth().testTag("cbnx01.id-lookup.download")) {
                            Text(if (approvalRequired) "Download exact file for review" else "Download exact file")
                        }
                        NexusBrowserHandoff.createUrl(mod.modId, selectedFile.fileId)?.let { url ->
                            TextButton(onClick = { onBrowserHandoff(url) }, enabled = !blocked,
                                modifier = Modifier.testTag("cbnx01.id-lookup.browser")) { Text("Open exact file in Iceraven") }
                        }
                    }
                }
            }
            item(key = "hero") {
                ModDetailCover(mod)
                Spacer(Modifier.height(8.dp))
                Text(NexR2Display.text(mod.name, 120), color = Dark.Ink, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold))
                Text(listOfNotNull(NexR2Display.text(mod.author, 80), NexR2Display.text(mod.version, 32).takeIf { it.isNotBlank() },
                    NexR2Display.text(mod.categoryName, 60).takeIf { it.isNotBlank() }).joinToString(" · "), color = Dark.Muted)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.FileDownload, "Provider downloads", tint = Dark.Muted, modifier = Modifier.size(18.dp))
                    Text(NexR2Display.compactCount(mod.downloads), color = Dark.Ink)
                    Icon(Icons.Outlined.ThumbUp, "Provider endorsements", tint = Dark.Muted, modifier = Modifier.size(18.dp))
                    Text(NexR2Display.compactCount(mod.endorsements), color = Dark.Ink)
                    if (requirements.installedSourceMatched) Icon(Icons.Outlined.CheckCircle, "Locally matched manifest", tint = Dark.Forest)
                }
                NexR2Display.dateUtc(mod.lastUpdated)?.let { Text("Updated $it UTC", color = Dark.Muted, style = MaterialTheme.typography.bodySmall) }
            }
            item(key = "description") {
                val description = mod.description?.takeIf { it.isNotBlank() } ?: mod.summary
                if (description.isBlank()) Text("Provider description unavailable.", color = Dark.Muted)
                else RichNexusDescription(description, Modifier.testTag("nex.r2.detail.description"))
            }
            item(key = "compatibility") {
                Column(Modifier.fillMaxWidth().testTag("cinderbox.mod-detail.compatibility"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Compatibility", color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
                    Text(when (requirements.overall) {
                        RequirementVerdict.BLOCKED -> "Blocked by local requirements"
                        RequirementVerdict.REVIEW -> "Review needed"
                        else -> "Compatibility not verified"
                    }, color = if (requirements.overall == RequirementVerdict.BLOCKED) Dark.Danger else Dark.Warn)
                    Text("Local manifest evidence only; game, loader and Android runtime support are not verified.", color = Dark.Muted,
                        style = MaterialTheme.typography.bodySmall)
                    var expanded by rememberSaveable(mod.modId) { mutableStateOf(false) }
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Hide requirement evidence" else "Inspect requirement evidence")
                        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                    }
                    if (expanded) requirements.findings.forEach { finding ->
                        Text(finding.title, color = Dark.Ink, style = MaterialTheme.typography.titleSmall)
                        Text(finding.expected + " · " + finding.observed, color = Dark.Muted)
                        Text(finding.explanation + " · Source: " + finding.source, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item(key = "files-heading") {
                Text("Files & versions", color = Dark.Ink, style = MaterialTheme.typography.titleLarge)
                if (isLoadingFiles) LinearProgressIndicator(Modifier.fillMaxWidth())
                else Text(if (files.isEmpty()) "No provider files loaded" else "${files.size} provider files", color = Dark.Muted)
                TextField(value = fileIdQuery, onValueChange = { fileIdQuery = it.take(24) }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = if (fileIdQuery.isNotBlank()) { { IconButton(onClick = { fileIdQuery = "" }) { Icon(Icons.Outlined.Close, "Clear file ID") } } } else null,
                    placeholder = { Text("Find exact file ID") }, modifier = Modifier.fillMaxWidth().testTag("cbnx01.detail.file-id-filter"),
                    colors = com.sdvsync.ui.components.flatFieldColors())
                if (fileIdQuery.isNotBlank() && visibleFiles.isEmpty() && !isLoadingFiles)
                    Text("No provider file matches ID ${fileIdQuery.trim()}. Other files are hidden, not substituted.", color = Dark.Warn)
                if (duplicateIds.isNotEmpty()) Text("Ambiguous provider file IDs cannot be downloaded until refreshed.", color = Dark.Warn)
                if (fileError != null) {
                    Text("Provider file list unavailable.", color = Dark.Warn)
                    TextButton(onClick = onRetryFiles, enabled = !isLoadingFiles && !requestInFlight) { Text("Retry files") }
                }
                Text(if (approvalRequired) "A download is staged for mandatory review; it never silently installs."
                    else "Validated downloads may install automatically. Unsafe archives remain for review.",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            }
            displayedGroups.forEach { group ->
                item(key = "group:${group.kind.name}") {
                    Text(group.kind.title, color = Dark.Muted, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.testTag("nex.r2.files.group"))
                }
                items(group.files, key = { "file:${it.fileId}" }) { file ->
                    val record = recordsByFile[file.fileId]
                    val exact = NexusDownloadPresentation.exactFile(mod.modId, file.fileId, files) != null
                    val blocked = NexusDownloadPresentation.blocksNewAdmission(record)
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(NexR2Display.text(file.fileName, 120), color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
                                Text(listOfNotNull(NexR2Display.text(file.fileVersion, 35).takeIf { it.isNotBlank() }?.let { "v$it" },
                                    NexR2Display.fileSize(file.fileSize), NexR2Display.dateUtc(file.uploadedAt)?.let { "$it UTC" }).joinToString(" · "),
                                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                                Text("File ID: ${file.fileId}", color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
                            }
                            NexusBrowserHandoff.createUrl(mod.modId, file.fileId)?.let { handoff ->
                                IconButton(onClick = { onBrowserHandoff(handoff) }, enabled = exact && !blocked,
                                    modifier = Modifier.testTag("cbnx01.browser-handoff")) {
                                    Icon(Icons.Outlined.OpenInNew, "Browser + NXM for ${file.fileName}")
                                }
                            }
                            IconButton(onClick = { onDownloadForReview(file.fileId) },
                                enabled = !busy && !isLoadingFiles && fileError == null && exact && !blocked,
                                modifier = Modifier.testTag("nex.r5.download-for-review")) {
                                Icon(Icons.Outlined.FileDownload, if (approvalRequired) "Download for review" else "Download and install",
                                    tint = if (!blocked && exact) Dark.Forest else Dark.Muted)
                            }
                        }
                        record?.let {
                            Text(it.status.lowercase().replace('_', ' ').replaceFirstChar { c -> c.uppercase() }, color = Dark.Forest,
                                style = MaterialTheme.typography.bodySmall)
                            if (it.status == "DOWNLOADING") {
                                if (it.total > 0) LinearProgressIndicator(progress = { (it.received.toFloat() / it.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                else LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                            if (it.status in setOf("REVIEW_REQUIRED", "BLOCKED")) TextButton(onClick = onOpenDownloads,
                                modifier = Modifier.testTag("nex.r5.review-required")) { Text("Open download review") }
                        }
                        val hasNotes = file.description.isNotBlank() || !file.changelogHtml.isNullOrBlank()
                        if (hasNotes) {
                            var expanded by rememberSaveable(file.fileId) { mutableStateOf(false) }
                            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide file notes" else "Read file notes") }
                            if (expanded) {
                                if (file.description.isNotBlank()) RichNexusDescription(file.description.take(20_000))
                                file.changelogHtml?.takeIf { it.isNotBlank() }?.let {
                                    Text("Changelog", color = Dark.Ink); RichNexusDescription(it.take(20_000))
                                }
                            }
                        }
                    }
                }
            }
            item(key = "more-files") {
                // Legacy explicit options remain available until the legacy cleanup overlay.
                if (downloadProgress.state == ModDownloadState.REVIEW_REQUIRED && records.isEmpty())
                    Text("Downloaded. Open Downloads to review file changes.", color = Dark.Forest,
                        modifier = Modifier.testTag("nex.r5.review-required"))
                TextButton(onClick = onReviewFiles, modifier = Modifier.testTag("cinderbox.mod-detail.files")) { Text("More file download options") }
            }
            item(key = "media") {
                Text("Media", color = Dark.Ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("nex.r5.media"))
                NexusModPageLinks.forTab(mod.modId, "images")?.let { url ->
                    TextButton(onClick = { onOpenExternal(url) }, modifier = Modifier.testTag("nex.r5.images")) { Text("View images on Nexus") }
                }
                NexusModPageLinks.forTab(mod.modId, "videos")?.let { url ->
                    TextButton(onClick = { onOpenExternal(url) }, modifier = Modifier.testTag("nex.r5.videos")) { Text("View videos on Nexus") }
                }
            }
            item(key = "posts") {
                Text("Posts", color = Dark.Ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("nex.r5.posts"))
                Text("Mod-specific posts are not exposed by a verified API contract.", color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                NexusModPageLinks.forTab(mod.modId, "posts")?.let { url ->
                    TextButton(onClick = { onOpenExternal(url) }, modifier = Modifier.testTag("nex.r5.open-posts")) { Text("Read posts on Nexus") }
                }
            }
        }
        if (showLegacyBottomBar) StardewBottomBar(selectedTab=BottomTab.MODS,onTabSelected=onSelectTab)
    }
}

/** Read-only formatted provider text; URL spans are filtered to safe HTTPS destinations. */
@Composable
private fun RichNexusDescription(raw: String, modifier: Modifier = Modifier) {
    val bounded = raw.take(32_000)
    val formatted = remember(bounded) { toHtmlIfFormatted(bounded) }
    if (formatted == null) {
        Text(bounded, color = Dark.Ink, style = MaterialTheme.typography.bodyMedium,
            modifier = modifier)
    } else {
        HtmlText(html = formatted, textColor = Dark.Ink.toArgb(),
            linkColor = Dark.Forest.toArgb(),
            textSizeSp = MaterialTheme.typography.bodyMedium.fontSize.value,
            modifier = modifier)
    }
}
