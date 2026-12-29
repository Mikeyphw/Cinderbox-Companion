package com.sdvsync.ui.screens

import com.sdvsync.util.JsonText

import androidx.compose.runtime.remember
import com.sdvsync.mods.ModDownloadJournal
import com.sdvsync.mods.ModReviewQueue

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.sdvsync.mods.models.RemoteMod
import com.sdvsync.mods.api.NexusCatalogFilters
import com.sdvsync.mods.api.NexusCatalogSort
import com.sdvsync.mods.api.NexR2Display
import com.sdvsync.mods.api.NexusIdJumpPolicy
import com.sdvsync.ui.components.CinderboxBrandTopBar
import com.sdvsync.ui.policy.WorkspaceTab
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.CatalogSurface
import com.sdvsync.ui.viewmodels.BrowseCategory
import com.sdvsync.ui.viewmodels.ModBrowseViewModel
import com.sdvsync.ui.viewmodels.NexusErrorAction
import com.sdvsync.ui.viewmodels.remoteModSourceIdentifier
import org.json.JSONArray
import org.json.JSONObject
import org.koin.androidx.compose.koinViewModel

/** Discover owns remote catalog and bookmark state; local management is a separate destination. */
private enum class DiscoverFilter(val label: String) {
    ALL("All"), INSTALLED("Installed"), SAVED("Saved")
}

internal data class ModCardData(
    val sourceId: String,
    val modId: String,
    val name: String,
    val author: String,
    val version: String,
    val categoryName: String?,
    val pictureUrl: String?,
    val summary: String = "",
    val endorsements: Int = 0,
    val downloads: Int = 0,
    val lastUpdated: Long = 0
) {
    val id: String get() = remoteModSourceIdentifier(sourceId, modId)
}

internal fun RemoteMod.asCard(): ModCardData = ModCardData(
    sourceId, modId, NexR2Display.text(name, 120), NexR2Display.text(author, 80),
    NexR2Display.text(version, 32), categoryName?.let { NexR2Display.text(it, 60) },
    NexR2Display.imageUrl(pictureUrl), NexR2Display.text(summary, 180),
    endorsements.coerceAtLeast(0), downloads.coerceAtLeast(0), lastUpdated)

/** Bounded on-device metadata only; no mod file/archive content or API keys. */
internal fun readSavedCards(raw: String?): Map<String, ModCardData> = runCatching {
    val arr = JSONArray(JsonText.comments(raw ?: "[]"))
    val found = linkedMapOf<String, ModCardData>()
    for (i in 0 until minOf(arr.length(), 256)) {
        val item = arr.optJSONObject(i) ?: continue
        val source = item.optString("source").take(40)
        val id = item.optString("id").take(80)
        if (source.isBlank() || id.isBlank()) continue
        val card = ModCardData(source, id, item.optString("name").take(120),
            item.optString("author").take(80), item.optString("version").take(32),
            item.optString("category").take(60).ifBlank { null },
            NexR2Display.imageUrl(item.optString("picture")),
            NexR2Display.text(item.optString("summary"), 180),
            item.optInt("endorsements", 0).coerceAtLeast(0),
            item.optInt("downloads", 0).coerceAtLeast(0),
            item.optLong("lastUpdated", 0L))
        found[card.id] = card
    }
    found.toMap()
}.getOrDefault(emptyMap())

internal fun savedCardsJson(cards: Collection<ModCardData>): String = JSONArray().apply {
    cards.take(256).forEach { card ->
        put(JSONObject().apply {
            put("source", card.sourceId)
            put("id", card.modId)
            put("name", card.name)
            put("author", card.author)
            put("version", card.version)
            put("category", card.categoryName ?: "")
            put("picture", NexR2Display.imageUrl(card.pictureUrl) ?: "")
            put("summary", NexR2Display.text(card.summary, 180))
            put("endorsements", card.endorsements.coerceAtLeast(0))
            put("downloads", card.downloads.coerceAtLeast(0))
            put("lastUpdated", card.lastUpdated)
        })
    }
}.toString()

internal fun toggleSavedCard(current: Map<String, ModCardData>, card: ModCardData): Map<String, ModCardData> =
    if (card.id in current) current - card.id
    else (current + (card.id to card)).entries.toList().takeLast(256).associate { it.key to it.value }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovedDiscoverScreen(
    onBack: () -> Unit,
    onBrowseMods: () -> Unit,
    onOpenRemoteMod: (String, String) -> Unit,
    onOpenQueue: () -> Unit = {},
    browseViewModel: ModBrowseViewModel = koinViewModel(),
    onOpenOperationCenter: () -> Unit = {},
    onOpenExactNexusSelection: (String, String) -> Unit = { _, _ -> },
    workspaceTab: WorkspaceTab? = null,
    onOpenSearch: () -> Unit = {}
) {
    val browse by browseViewModel.state.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(browseViewModel) {
        browseViewModel.configureWorkspace(workspaceTab?.let { CatalogSurface.valueOf(it.name) })
        browseViewModel.setCatalogVisible(workspaceTab != WorkspaceTab.SAVED)
        if (workspaceTab == WorkspaceTab.SAVED) browseViewModel.refreshCatalogAccess()
        onPauseOrDispose { browseViewModel.setCatalogVisible(false) }
    }
    val ctx = LocalContext.current
    // Persist only public provider/mod identifiers, never account data or API keys.
    val bookmarks = androidx.compose.runtime.remember(ctx) {
        ctx.getSharedPreferences("ux05_mod_bookmarks", Context.MODE_PRIVATE)
    }
    var savedCards by androidx.compose.runtime.remember(bookmarks) {
        mutableStateOf(readSavedCards(bookmarks.getString("cards", null)))
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(bookmarks) {
        savedCards = readSavedCards(bookmarks.getString("cards", null))
        onPauseOrDispose {}
    }
    val savedIds = savedCards.keys
    // Exact-file lookup belongs to Discover, independent of catalog results.
    var idLookupOpen by rememberSaveable { mutableStateOf(false) }
    var idLookupMod by rememberSaveable { mutableStateOf("") }
    var idLookupFile by rememberSaveable { mutableStateOf("") }
    val idLookupTarget = NexusIdJumpPolicy.parse(idLookupMod, idLookupFile)
    if (idLookupOpen) {
        ModalBottomSheet(onDismissRequest = { idLookupOpen = false },
            containerColor = Dark.Paper, contentColor = Dark.Ink) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Open by Nexus ID", style = MaterialTheme.typography.titleLarge)
                Text("Jump straight to a Stardew Valley mod and optionally one exact file.",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                TextField(value = idLookupMod,
                    onValueChange = { idLookupMod = it.take(24) },
                    label = { Text("Mod ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("cbnx01.id-lookup.mod"), colors = com.sdvsync.ui.components.flatFieldColors())
                TextField(value = idLookupFile,
                    onValueChange = { idLookupFile = it.take(24) },
                    label = { Text("File ID (optional)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("cbnx01.id-lookup.file"), colors = com.sdvsync.ui.components.flatFieldColors())
                if (idLookupTarget == null && (idLookupMod.isNotBlank() || idLookupFile.isNotBlank())) {
                    Text("Use positive decimal IDs of at most 12 digits; no leading zeros.",
                        color = Dark.Warn, style = MaterialTheme.typography.bodySmall)
                }
                if (!browse.hasApiKey) Text("Nexus access is needed to load live mod and file data.",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                Button(enabled = idLookupTarget != null,
                    modifier = Modifier.fillMaxWidth().testTag("cbnx01.id-lookup.open"),
                    onClick = {
                        idLookupTarget?.let { target ->
                            idLookupOpen = false
                            if (target.fileId == null) onOpenRemoteMod(target.modId, "nexus")
                            else onOpenExactNexusSelection(target.modId, target.fileId)
                        }
                    }) { Text("Open exact selection") }
                Text("Opening details never starts a download or installs a mod.",
                    color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    var filter by rememberSaveable { mutableStateOf(
        if (workspaceTab == WorkspaceTab.SAVED) DiscoverFilter.SAVED else DiscoverFilter.ALL
    ) }
    var gridMode by rememberSaveable { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val fontScale = LocalDensity.current.fontScale
    val columns = if (!gridMode || configuration.screenWidthDp < 340 || fontScale > 1.25f) 1
        else if (configuration.screenWidthDp >= 700 && fontScale <= 1.1f) 3 else 2
    var savedQuery by rememberSaveable { mutableStateOf("") }
    var savedByName by rememberSaveable { mutableStateOf(false) }
    var directoryQuery by rememberSaveable { mutableStateOf("") }
    var directoryOpen by rememberSaveable { mutableStateOf(false) }
    if (directoryOpen && workspaceTab == WorkspaceTab.CATEGORIES) {
        ModalBottomSheet(onDismissRequest = { directoryOpen = false },
            containerColor = Dark.Paper, contentColor = Dark.Ink) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("Nexus categories", style = MaterialTheme.typography.titleLarge)
                TextField(directoryQuery, { directoryQuery = it.take(64) },
                    label = { Text("Find category") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = com.sdvsync.ui.components.flatFieldColors())
                if (browse.directoryLoading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                browse.directoryError?.let { Text(androidx.compose.ui.res.stringResource(it.messageRes), color = Dark.Warn) }
                TextButton(onClick = browseViewModel::loadCategoryDirectory,
                    enabled = browse.hasApiKey && !browse.directoryLoading) { Text("Refresh category directory") }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(browse.directory.filter { it.contains(directoryQuery, true) }, key = { it }) { category ->
                        ModsChoice(category, browse.filters.categoryName == category) {
                            browseViewModel.selectDirectoryCategory(category)
                            directoryOpen = false
                        }
                    }
                }
            }
        }
    }
    var filterOpen by rememberSaveable { mutableStateOf(false) }
    // Source-bound local bookmark identity only; no remote mod route when offline.
    var offlineSavedId by rememberSaveable { mutableStateOf<String?>(null) }
    val bookmarkToggle: (ModCardData) -> Unit = { mod ->
        val latest = readSavedCards(bookmarks.getString("cards", null))
        val next = toggleSavedCard(latest, mod)
        bookmarks.edit().putString("cards", savedCardsJson(next.values)).apply()
        savedCards = next
    }

    // A saved card must be inspectable even without credentials. This sheet
    // shows ONLY bounded local bookmark metadata, never file/install claims.
    val offlineSavedCard = offlineSavedId?.let { savedCards[it] }
    if (offlineSavedCard != null) {
        ModalBottomSheet(
            onDismissRequest = { offlineSavedId = null },
            containerColor = Dark.Paper, contentColor = Dark.Ink
        ) {
            Column(Modifier.fillMaxWidth().testTag("nex.r4.offline-saved-detail")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Saved mod · offline", style = MaterialTheme.typography.titleMedium)
                Text(offlineSavedCard.name, color = Dark.Ink,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("nex.r4.offline-title"))
                Text("by " + offlineSavedCard.author, color = Dark.Muted)
                offlineSavedCard.categoryName?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = Dark.Forest)
                }
                if (offlineSavedCard.version.isNotBlank()) {
                    Text("Version " + offlineSavedCard.version, color = Dark.Muted)
                }
                if (offlineSavedCard.summary.isNotBlank()) {
                    Text(offlineSavedCard.summary, color = Dark.Ink)
                }
                Text("Saved metadata only. Live details, files and downloads require Nexus access.",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
                if (browse.hasApiKey) Button(onClick = {
                    offlineSavedId = null
                    onOpenRemoteMod(offlineSavedCard.modId, offlineSavedCard.sourceId)
                }, modifier = Modifier.fillMaxWidth()) { Text("Open live Nexus details") }
                else Button(onClick = onBrowseMods, modifier = Modifier.fillMaxWidth()
                    .testTag("nex.r4.configure-nexus")) { Text("Configure Nexus access") }
                OutlinedButton(onClick = { offlineSavedId = null },
                    modifier = Modifier.fillMaxWidth().testTag("nex.r4.offline-close"), border = null) {
                    Text("Close")
                }
            }
        }
    }

    // Local-only selections are explicit; all provider refinements are sent to Nexus.
    var draftCategory by rememberSaveable { mutableStateOf("") }
    var draftIncludeTag by rememberSaveable { mutableStateOf("") }
    var draftExcludeTag by rememberSaveable { mutableStateOf("") }
    var draftDays by rememberSaveable { mutableStateOf(0) }
    var draftDownloads by rememberSaveable { mutableStateOf(0) }
    var draftEndorsements by rememberSaveable { mutableStateOf(0) }
    var draftSort by rememberSaveable { mutableStateOf(NexusCatalogSort.ENDORSEMENTS.name) }
    var draftLocalFilter by rememberSaveable { mutableStateOf(filter) }
    fun openFilters() {
        val f = browse.filters
        draftCategory = f.categoryName
        draftIncludeTag = f.includeTag
        draftExcludeTag = f.excludeTag
        draftDays = f.updatedWithinDays
        draftDownloads = f.minDownloads
        draftEndorsements = f.minEndorsements
        draftSort = f.sort.name
        draftLocalFilter = filter
        filterOpen = true
    }

    if (filterOpen) {
        ModalBottomSheet(onDismissRequest = { filterOpen = false },
            containerColor = Dark.Paper, contentColor = Dark.Ink) {
            Column(Modifier.fillMaxWidth().testTag("nex.r1.filter.sheet")
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).padding(bottom = 25.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Refine discovery", style = MaterialTheme.typography.titleLarge)
                Text("Nexus catalog filters · all matching mods", color = Dark.Muted)
                DiscoverChoiceMenu("Sort", NexusCatalogSort.entries.map { it.name to it.label }, draftSort) { draftSort = it }
                TextField(value = draftCategory, onValueChange = { draftCategory = it.take(64) },
                    label = { Text("Category (exact Nexus name)") },
                    modifier = Modifier.fillMaxWidth().testTag("nex.r1.filter.category"), singleLine = true, colors = com.sdvsync.ui.components.flatFieldColors())
                val suggestedCategories = browse.mods.mapNotNull { it.categoryName?.takeIf(String::isNotBlank) }
                    .distinct().sorted().take(8)
                if (suggestedCategories.isNotEmpty()) {
                    Text("Suggestions from loaded cards, not the full category list", color = Dark.Muted,
                        style = MaterialTheme.typography.bodySmall)
                    suggestedCategories.forEach { suggestion ->
                        ModsChoice(suggestion, draftCategory == suggestion) { draftCategory = suggestion }
                    }
                }
                TextField(value = draftIncludeTag,
                    onValueChange = { draftIncludeTag = it.take(64) },
                    label = { Text("Include tag") }, modifier = Modifier.fillMaxWidth()
                        .testTag("nex.r1.filter.include-tag"), singleLine = true, colors = com.sdvsync.ui.components.flatFieldColors())
                TextField(value = draftExcludeTag,
                    onValueChange = { draftExcludeTag = it.take(64) },
                    label = { Text("Exclude tag (e.g. Translation)") },
                    modifier = Modifier.fillMaxWidth().testTag("nex.r1.filter.exclude-tag"),
                    singleLine = true, colors = com.sdvsync.ui.components.flatFieldColors())
                DiscoverChoiceMenu("Updated within", listOf(0 to "Any time", 7 to "7 days", 30 to "30 days", 365 to "1 year"), draftDays) { draftDays = it }
                DiscoverChoiceMenu("Minimum downloads", listOf(0, 100, 1000, 10000).map { it to if (it == 0) "Any" else "$it+" }, draftDownloads) { draftDownloads = it }
                DiscoverChoiceMenu("Minimum endorsements", listOf(0, 10, 100, 1000).map { it to if (it == 0) "Any" else "$it+" }, draftEndorsements) { draftEndorsements = it }
                DiscoverChoiceMenu("On loaded results", DiscoverFilter.entries.filter { workspaceTab == null || it != DiscoverFilter.SAVED }.map { it to it.label }, draftLocalFilter) { draftLocalFilter = it }
                OutlinedButton(onClick = {
                    draftCategory = ""; draftIncludeTag = ""; draftExcludeTag = ""
                    draftDays = 0; draftDownloads = 0; draftEndorsements = 0
                    draftSort = NexusCatalogSort.ENDORSEMENTS.name
                    draftLocalFilter = DiscoverFilter.ALL
                }, modifier = Modifier.fillMaxWidth().testTag("nex.r1.filter.clear"), border = null) {
                    Text("Clear provider filters")
                }
                Button(onClick = {
                    filter = draftLocalFilter
                    if (filter == DiscoverFilter.INSTALLED) browseViewModel.refreshInstalledSourceIds()
                    browseViewModel.applyFilters(NexusCatalogFilters(
                        categoryName = draftCategory, includeTag = draftIncludeTag,
                        excludeTag = draftExcludeTag, updatedWithinDays = draftDays,
                        minDownloads = draftDownloads, minEndorsements = draftEndorsements,
                        sort = NexusCatalogSort.valueOf(draftSort)))
                    filterOpen = false
                }, modifier = Modifier.fillMaxWidth().testTag("nex.r1.filter.apply")) {
                    Text("Apply filters to Nexus")
                }
            }
        }
    }

    // The Saved view is independent of the currently loaded Nexus category.
    val cardsFromProvider = remember(browse.mods) { browse.mods.map { it.asCard() }.distinctBy { it.id } }
    val browseCandidates = if (filter == DiscoverFilter.SAVED) {
        val matches = savedCards.values.toList().filter { card ->
            listOf(card.name, card.author, card.categoryName.orEmpty(), card.modId)
                .any { it.contains(savedQuery.trim(), ignoreCase = true) }
        }
        if (savedByName) matches.sortedBy { it.name.lowercase(java.util.Locale.ROOT) } else matches.reversed()
    } else cardsFromProvider
    val visibleBrowse = browseCandidates.filter { mod ->
        when (filter) {
            DiscoverFilter.ALL -> true
            DiscoverFilter.INSTALLED -> mod.id in browse.installedSourceIds
            DiscoverFilter.SAVED -> mod.id in savedIds
        }
    }
    // Retain LazyListState (including its Saver) while returning from mod details.
    val discoverScroll = rememberLazyListState()
    LazyColumn(
        state = discoverScroll,
        modifier = Modifier.fillMaxSize().background(Dark.Background)
            .testTag("cinderbox.screen.discover"),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 18.dp, end = 18.dp, top = 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (workspaceTab == null)
            item { CinderboxBrandTopBar(subtitle = "NEXUS MODS", onOpenOperationCenter = onOpenOperationCenter) }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(workspaceTab?.title ?: "Discover", color = Dark.Ink, style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.weight(1f).semantics { heading() })
                if (workspaceTab != WorkspaceTab.SAVED) {
                    IconButton(onClick = { idLookupOpen = true }, modifier = Modifier.testTag("cbnx01.mods.open-by-id")) {
                        Icon(Icons.Outlined.Tag, "Open by Nexus ID", tint = Dark.Ink)
                    }
                }
                if (workspaceTab != null) IconButton(onClick = onOpenQueue) { Icon(Icons.Outlined.FileDownload, "Downloads", tint = Dark.Ink) }
                IconButton(onClick = onBrowseMods) { Icon(Icons.Outlined.Key, "Manage Nexus access", tint = Dark.Ink) }
                if (workspaceTab == null)
                    IconButton(onClick = onBack, modifier = Modifier.testTag("cbmod11.discover.back")) { Icon(Icons.Outlined.ArrowBack, "Back") }
            }
        }
        if (workspaceTab == null) item { ModQueueActivity(onOpenQueue) }
        if (workspaceTab == WorkspaceTab.SAVED) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(savedQuery, { savedQuery = it.take(120) }, singleLine = true,
                    placeholder = { Text("Search saved mods") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    modifier = Modifier.weight(1f).testTag("cbwork05.saved.search"), colors = com.sdvsync.ui.components.flatFieldColors())
                IconButton(onClick = { savedByName = !savedByName }) {
                    Icon(Icons.Outlined.Sort, if (savedByName) "Sort by recently saved" else "Sort by name",
                        tint = if (savedByName) Dark.Forest else Dark.Muted)
                }
            }
        }
        if (workspaceTab == WorkspaceTab.CATEGORIES) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    directoryOpen = true
                    if (browse.directory.isEmpty()) browseViewModel.loadCategoryDirectory()
                }, enabled = browse.hasApiKey, modifier = Modifier.weight(1f).testTag("cbwork05.categories.directory")) {
                    Text(browse.filters.categoryName.ifBlank { "Choose Nexus category" })
                    Icon(Icons.Outlined.ArrowDropDown, null)
                }
                IconButton(onClick = { openFilters() }, modifier = Modifier.testTag("cinderbox.mods.filter")) {
                    Icon(Icons.Outlined.FilterList, "Refine category results")
                }
            }
        }
        if (workspaceTab == null || workspaceTab == WorkspaceTab.SEARCH) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextField(value = browse.searchQuery, onValueChange = { browseViewModel.search(it) },
                    enabled = browse.hasApiKey, modifier = Modifier.weight(1f).testTag("cinderbox.mods.search"),
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = if (browse.searchQuery.isNotBlank()) {
                        { IconButton(onClick = { browseViewModel.search("") }) { Icon(Icons.Outlined.Close, "Clear search") } }
                    } else null, placeholder = { Text("Search mod names…") }, singleLine = true,
                    isError = browse.searchNeedsMoreCharacters,
                    supportingText = if (browse.searchNeedsMoreCharacters) { { Text("Enter more characters to search") } } else null,
                    colors = com.sdvsync.ui.components.flatFieldColors())
                IconButton(onClick = { openFilters() }, modifier = Modifier.testTag("cinderbox.mods.filter")) {
                    Icon(Icons.Outlined.FilterList, "Refine results", tint = if (browse.filters.hasRefinements) Dark.Forest else Dark.Ink)
                }
            }
        }
        if (workspaceTab == WorkspaceTab.EXPLORE) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpenSearch, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Search, null); Spacer(Modifier.width(8.dp)); Text("Search mods")
                }
                IconButton(onClick = { openFilters() }, modifier = Modifier.testTag("cbwork05.explore.refine")) {
                    Icon(Icons.Outlined.FilterList, "Refine Explore", tint = if (browse.filters.hasRefinements) Dark.Forest else Dark.Ink)
                }
            }
        }
        if (workspaceTab == null || workspaceTab == WorkspaceTab.EXPLORE) item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(BrowseCategory.TRENDING to "Trending",
                    BrowseCategory.LATEST to "New",
                    BrowseCategory.RECENTLY_UPDATED to "Updated").forEach { (category,label) ->
                    ModsSmallChip(label, browse.category == category && browse.searchQuery.isBlank()) {
                        browseViewModel.loadCategory(category)
                        filter = DiscoverFilter.ALL
                    }
                }
                if (workspaceTab == null) ModsSmallChip("Saved", filter == DiscoverFilter.SAVED) {
                    filter = if (filter == DiscoverFilter.SAVED) DiscoverFilter.ALL else DiscoverFilter.SAVED
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val resultsLabel = if (filter != DiscoverFilter.ALL) "${visibleBrowse.size} local"
                    else if (browse.totalResults > 0) "${visibleBrowse.size}/${browse.totalResults} matches"
                    else if (browse.mods.isNotEmpty()) "${visibleBrowse.size} shown · total unavailable"
                    else if (browse.isLoading) "Loading…" else "0 matches"
                Text(resultsLabel, color = Dark.Muted, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f))
                if (workspaceTab != WorkspaceTab.SAVED) {
                    IconButton(onClick = browseViewModel::refreshInstalledSourceIds) {
                        Icon(Icons.Outlined.Inventory2, if (browse.installedStatusKnown) "Refresh installed status" else "Check installed status",
                            tint = if (browse.installedStatusKnown) Dark.Forest else Dark.Muted)
                    }
                    IconButton(onClick = browseViewModel::retry, enabled = browse.hasApiKey && !browse.isLoading &&
                        (workspaceTab != WorkspaceTab.SEARCH || browse.searchQuery.isNotBlank()) &&
                        (workspaceTab != WorkspaceTab.CATEGORIES || browse.filters.categoryName.isNotBlank())) {
                        Icon(Icons.Outlined.Refresh, "Refresh results")
                    }
                }
                IconButton(onClick = { gridMode = !gridMode },
                    enabled = configuration.screenWidthDp >= 340 && fontScale <= 1.25f,
                    modifier = Modifier.testTag("cinderbox.mods.layout")) {
                    Icon(if (columns > 1) Icons.Outlined.ViewList else Icons.Outlined.GridView,
                        if (columns > 1) "List layout" else "Grid layout")
                }
            }
        }
        if (browse.filters.hasRefinements && filter != DiscoverFilter.SAVED) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Server filters active", color = Dark.Muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        browseViewModel.applyFilters(NexusCatalogFilters())
                    }, modifier = Modifier.testTag("nex.r1.filters.clear-active")) {
                        Text("Clear all")
                    }
                }
            }
        }
        if (!browse.hasApiKey && filter != DiscoverFilter.SAVED) {
            item {
                ModsPanel("Nexus connection required",
                    "Add a Nexus API key to browse community listings. Steam is not required.") {
                    Button(onClick = onBrowseMods, modifier = Modifier.fillMaxWidth()) {
                        Text("Configure Nexus access")
                    }
                }
            }
        } else if (browse.isLoading && filter != DiscoverFilter.SAVED) {
            item { ModsPanel("Loading community mods", "Retrieving metadata from Nexus Mods.") }
        } else if (browse.error != null && filter != DiscoverFilter.SAVED) {
            item {
                ModsPanel("Mod catalog unavailable",
                    androidx.compose.ui.res.stringResource(browse.error!!.messageRes)) {
                    when (browse.error!!.action) {
                        NexusErrorAction.RETRY -> Button(onClick = browseViewModel::retry) { Text("Retry") }
                        NexusErrorAction.REPLACE_API_KEY -> Button(onClick = onBrowseMods) { Text("Manage Nexus access") }
                        NexusErrorAction.NONE -> Unit
                    }
                }
            }
        } else if (browse.searchNeedsMoreCharacters && filter != DiscoverFilter.SAVED) {
            item { ModsPanel("Keep typing", "Nexus search needs a longer query.") }
        } else if (workspaceTab == WorkspaceTab.SEARCH && browse.searchQuery.isBlank() && filter != DiscoverFilter.SAVED) {
            item { ModsPanel("Search Nexus Mods", "Enter a mod name to search the catalog.") }
        } else if (workspaceTab == WorkspaceTab.CATEGORIES && browse.filters.categoryName.isBlank() && filter != DiscoverFilter.SAVED) {
            item { ModsPanel("Choose a category", "Load the Nexus category directory or enter an exact category name.") }
        } else if (filter == DiscoverFilter.INSTALLED && !browse.installedStatusKnown) {
            item { ModsPanel("Installed status unavailable", "Refresh local installed status to match downloaded mods with these listings.") {
                TextButton(onClick = browseViewModel::refreshInstalledSourceIds) { Text("Refresh installed status") }
            } }
        } else if (visibleBrowse.isEmpty()) {
            item { ModsPanel(if (filter == DiscoverFilter.SAVED) "No saved mods match" else "No matching mods",
                if (filter == DiscoverFilter.SAVED) "Save mods in Explore or Search, or change your local search."
                else "Try another filter, search, or category.") }
        } else {
            val rows = visibleBrowse.chunked(columns)
            items(rows, key = { row -> "catalog:" + row.joinToString("|") { it.id } }) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { mod ->
                        val id = remoteModSourceIdentifier(mod.sourceId, mod.modId)
                        RemoteModCard(mod = mod, saved = id in savedIds,
                            isInstalled = id in browse.installedSourceIds,
                            compact = columns == 1,
                            offlineMetadataOnly = filter == DiscoverFilter.SAVED,
                            modifier = Modifier.weight(1f),
                            onBookmark = { bookmarkToggle(mod) },
                            onOpen = {
                                if (filter == DiscoverFilter.SAVED)
                                    offlineSavedId = id
                                else onOpenRemoteMod(mod.modId, mod.sourceId)
                            })
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        if (filter != DiscoverFilter.SAVED &&
            (browse.hasMore || browse.isLoadingMore || browse.loadMoreError != null)) {
            item {
                if (browse.loadMoreError != null) {
                    ModsPanel("More results unavailable", "Your existing results are preserved.") {
                        Button(onClick = browseViewModel::loadMore) { Text("Retry more results") }
                    }
                } else {
                    OutlinedButton(onClick = browseViewModel::loadMore,
                        enabled = !browse.isLoadingMore,
                        modifier = Modifier.fillMaxWidth().testTag("cinderbox.mods.load-more"), border = null) {
                        Text(if (browse.isLoadingMore) "Loading…" else "Load more results")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModQueueActivity(onOpenQueue: () -> Unit) {
    val ctx = LocalContext.current
    val journalRevision by ModDownloadJournal.revision.collectAsState()
    val downloadRecords = remember(journalRevision) { ModDownloadJournal(ctx).list() }
    val reviewCount = remember(journalRevision) { ModReviewQueue(ctx.filesDir).pendingCount() }
    val activeTransfers = downloadRecords.count { it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING") }
    val attentionTransfers = downloadRecords.count { it.status in setOf("REVIEW_REQUIRED", "BLOCKED", "FAILED") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onOpenQueue, modifier = Modifier.testTag("cinderbox.mods.download-queue")
            .semantics { contentDescription = "Open mod download queue" }) { Text("Download queue", color = Dark.Forest) }
        if (reviewCount > 0 || activeTransfers > 0 || attentionTransfers > 0) {
            TextButton(onClick = onOpenQueue, modifier = Modifier.testTag("cbnx02.mods.download-activity")) {
                Text("$activeTransfers active · $reviewCount awaiting review · $attentionTransfers need attention")
            }
        }
    }
}

@Composable
internal fun ModsSmallChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(color = if (selected) Dark.Mint else Dark.Paper,
        shape = RoundedCornerShape(12.dp),
        border = null,
        modifier = Modifier.heightIn(min = 48.dp).selectable(selected = selected,
            role = Role.Button, onClick = onClick)) {
        Box(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (selected) Dark.Forest else Dark.Ink,
                maxLines = 1, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun ModsChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (selected) Dark.Forest else Dark.Ink, modifier = Modifier.weight(1f))
        if (selected) Icon(Icons.Outlined.Check, "Selected", tint = Dark.Forest)
    }
}

@Composable
private fun <T> DiscoverChoiceMenu(label: String, choices: List<Pair<T, String>>, selected: T, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = true },
            verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = Dark.Muted, modifier = Modifier.weight(1f))
            Text(choices.firstOrNull { it.first == selected }?.second.orEmpty(), color = Dark.Ink)
            Icon(Icons.Outlined.ArrowDropDown, "Choose $label")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (value, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { onChange(value); open = false },
                    trailingIcon = if (value == selected) { { Icon(Icons.Outlined.Check, "Selected") } } else null)
            }
        }
    }
}

@Composable
private fun RemoteModCard(mod: ModCardData, saved: Boolean, isInstalled: Boolean,
    compact: Boolean, offlineMetadataOnly: Boolean, modifier: Modifier,
    onBookmark: () -> Unit, onOpen: () -> Unit) {
    val cover: @Composable (Modifier) -> Unit = { imageModifier ->
        Box(imageModifier.clip(RoundedCornerShape(10.dp)).background(Dark.Paper2), contentAlignment = Alignment.Center) {
            // Never fetch provider images for a locally saved offline card.
            if (!offlineMetadataOnly && !mod.pictureUrl.isNullOrBlank())
                AsyncImage(model = mod.pictureUrl, contentDescription = null,
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Outlined.Extension, null, tint = Dark.Faint, modifier = Modifier.size(28.dp))
        }
    }
    val bookmark: @Composable () -> Unit = {
        IconButton(onClick = onBookmark) {
            Icon(if (saved) Icons.Outlined.BookmarkAdded else Icons.Outlined.BookmarkBorder,
                if (saved) "Remove saved mod" else "Save mod", tint = if (saved) Dark.Forest else Dark.Muted)
        }
    }
    val info: @Composable (Modifier) -> Unit = { infoModifier ->
        Column(infoModifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(mod.name, color = Dark.Ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            Text(mod.author, color = Dark.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall)
            val metadata = listOfNotNull(mod.categoryName?.takeIf { it.isNotBlank() }, mod.version.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (metadata.isNotBlank()) Text(metadata, color = Dark.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (isInstalled) Icon(Icons.Outlined.CheckCircle, "Installed locally", tint = Dark.Forest, modifier = Modifier.size(16.dp))
                if (offlineMetadataOnly) Icon(Icons.Outlined.OfflinePin, "Saved metadata available offline", tint = Dark.Muted, modifier = Modifier.size(16.dp))
                if (mod.downloads > 0) {
                    Icon(Icons.Outlined.FileDownload, "Provider downloads", tint = Dark.Muted, modifier = Modifier.size(14.dp))
                    Text(NexR2Display.compactCount(mod.downloads), color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
                }
                if (mod.endorsements > 0 && compact) {
                    Icon(Icons.Outlined.ThumbUp, "Provider endorsements", tint = Dark.Muted, modifier = Modifier.size(14.dp))
                    Text(NexR2Display.compactCount(mod.endorsements), color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    if (compact) {
        Row(modifier.testTag("nex.r2.card").clickable(role = Role.Button, onClick = onOpen)
            .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            cover(Modifier.size(68.dp))
            info(Modifier.weight(1f))
            bookmark()
        }
    } else {
        Column(modifier.testTag("nex.r2.card").clickable(role = Role.Button, onClick = onOpen)
            .padding(bottom = 6.dp)) {
            cover(Modifier.fillMaxWidth().height(104.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                info(Modifier.weight(1f).padding(top = 6.dp))
                bookmark()
            }
        }
    }
}

@Composable
internal fun ModsSummary(label: String, count: String, modifier: Modifier = Modifier) {
    Surface(modifier = modifier, color = Dark.Paper, shape = RoundedCornerShape(14.dp),
        border = null) {
        Column(Modifier.padding(10.dp)) {
            Text(label, color = Dark.Muted, style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp))
            Spacer(Modifier.height(4.dp))
            Text(count, color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
internal fun ModsSectionHeading(title: String, subtitle: String) {
    Column {
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
        Text(subtitle, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun ModsPanel(title: String, subtitle: String, content: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
        Text(subtitle, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        content()
    }
}

@Composable
internal fun ModsEntry(title: String, detail: String, status: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
        Text(detail, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        Text(status, color = Dark.Forest, style = MaterialTheme.typography.labelSmall)
    }
}
