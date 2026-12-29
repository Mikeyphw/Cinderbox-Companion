package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.ModCompatibilityIssue
import com.sdvsync.mods.ModDependencyPolicy
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.mods.ModUpdateInsight
import com.sdvsync.mods.ProfileWorkspacePolicy
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModUpdateInfo
import com.sdvsync.ui.formatBytes
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.ModManagerState
import java.text.DateFormat
import java.util.Date

internal fun localModRowKey(mod: InstalledMod, duplicate: Boolean = false): String {
    val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
    return "mod:" + id + if (duplicate) "\u0000" + mod.folderName else ""
}

/** Uses the existing inventory and update cache. Expanding never starts IO or navigates. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun LocalModInlineRow(
    mod: InstalledMod,
    state: ModManagerState,
    issues: List<ModCompatibilityIssue>,
    update: ModUpdateInfo?,
    duplicate: Boolean,
    expanded: Boolean,
    busy: Boolean,
    onExpand: () -> Unit,
    onSelect: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onOpenNexus: (String) -> Unit,
    onCheckUpdates: () -> Unit,
    onBackup: () -> Unit,
    onRemove: () -> Unit,
    onAdvanced: () -> Unit,
    contentPackHostName: String? = null,
    onLongSelect: () -> Unit = {}
) {
    val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
    val requirements = remember(mod.manifest) { ModDependencyPolicy.requirements(mod.manifest) }
    val selection = state.selectionMode
    val open = expanded && !selection
    val blocking = duplicate || issues.any { it.blocking }
    val nexusId = ProfileWorkspacePolicy.nexusId(mod)
        ?: mod.installedFrom?.let { Regex("(?i)^nexus:([1-9][0-9]{0,11})$").matchEntire(it)?.groupValues?.get(1) }
    val uriHandler = LocalUriHandler.current
    Column(Modifier.fillMaxWidth()
        .background(if (open) Dark.Ink.copy(alpha = 0.055f) else Color.Transparent, RoundedCornerShape(12.dp))
        .testTag("cbfinal10.r1.mod.row")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (selection) Checkbox(checked = id in state.selectedModIds, enabled = !busy && !duplicate,
                onCheckedChange = { onSelect() })
            Column(Modifier.weight(1f).combinedClickable(enabled = !busy && (!selection || !duplicate),
                role = Role.Button, onClickLabel = if (selection) "Select mod" else if (open) "Collapse details" else "Expand details",
                onLongClickLabel = "Select mod", onLongClick = if (duplicate) null else onLongSelect,
                onClick = if (selection) onSelect else onExpand)
                .semantics { if (!selection) stateDescription = if (open) "Expanded" else "Collapsed" }
                .testTag("cbfinal10.r1.mod.expand").padding(vertical = 6.dp, horizontal = 4.dp)) {
                Text(mod.manifest.name, color = Dark.Ink, style = MaterialTheme.typography.titleMedium,
                    maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                Text("${mod.manifest.author.ifBlank { "Unknown author" }} · ${mod.manifest.version}",
                    color = Dark.Muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                Text(mod.manifest.uniqueID, color = Dark.Muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                mod.manifest.contentPackFor?.let { host ->
                    Text("Content pack for: " + (contentPackHostName ?: host.uniqueID), color = Dark.Muted,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (blocking || issues.isNotEmpty()) InlineStateIcon(
                        if (blocking) Icons.Outlined.Warning else Icons.Outlined.Info,
                        if (duplicate) "Duplicate UniqueID" else "Compatibility finding", if (blocking) Dark.Danger else Dark.Warn)
                    if (update != null && !duplicate) InlineStateIcon(Icons.Outlined.SystemUpdate, "Update available", Dark.Forest)
                    if (mod.hasConfig == true) InlineStateIcon(Icons.Outlined.Settings, "Has configuration", Dark.Muted)
                    if (requirements.isNotEmpty()) InlineStateIcon(Icons.Outlined.Extension, "Has requirements", Dark.Muted)
                }
            }
            if (!selection) {
                InlineAction(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    if (open) "Collapse details" else "Expand details", !busy, onExpand)
                Switch(checked = state.pendingMembership[id] ?: mod.enabled, enabled = !duplicate && !busy, onCheckedChange = onToggle,
                    modifier = Modifier.testTag("cbfinal08.mod.toggle").semantics {
                        contentDescription = "Enable ${mod.manifest.name} in active profile"
                    })
            }
        }
        if (open) Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 12.dp)
            .testTag("cbfinal10.r1.mod.details"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (mod.manifest.description.isNotBlank()) Text(mod.manifest.description, color = Dark.Ink,
                style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                nexusId?.let { InlineAction(Icons.Outlined.OpenInNew, "Open Nexus listing", !busy, { onOpenNexus(it) }) }
                ModUpdateInsight.safeUpdateUrl(update?.updateUrl)?.let { url ->
                    InlineAction(Icons.Outlined.Download, "View available update", !busy && !duplicate, { uriHandler.openUri(url) })
                }
                InlineAction(Icons.Outlined.SystemUpdate, "Check updates for enabled mods",
                    !busy && !state.isCheckingUpdates && state.installedMods.any { it.enabled }, onCheckUpdates)
                InlineAction(Icons.Outlined.Inventory2, "Back up mod", !busy && !duplicate, onBackup)
                InlineAction(Icons.Outlined.DeleteOutline, "Remove mod", !busy && !duplicate, onRemove, Dark.Danger)
                InlineAction(Icons.Outlined.MoreHoriz, "Advanced mod actions", !busy && !duplicate, onAdvanced)
            }
            InlineFact("Profile", "${state.activeProfileName ?: "Default"} · ${if (mod.enabled) "Enabled" else "Disabled"}")
            if (duplicate || issues.isNotEmpty()) {
                InlineHeading("Compatibility")
                if (duplicate) Text("Duplicate UniqueID — compare the installed folders before changing this mod.",
                    color = Dark.Danger, style = MaterialTheme.typography.bodySmall)
                issues.forEach { issue -> Text(issue.message, color = if (issue.blocking) Dark.Danger else Dark.Warn,
                    style = MaterialTheme.typography.bodySmall) }
            }
            if (requirements.isNotEmpty()) {
                InlineHeading("Requirements")
                ModDependencyPolicy.contentPackFor(mod.manifest)?.let {
                    InlineFact(it.uniqueID, listOfNotNull("Content pack host", it.minimumVersion?.let { v -> "≥ $v" }).joinToString(" · "))
                }
                ModDependencyPolicy.dependencies(mod.manifest).forEach {
                    InlineFact(it.uniqueID, listOfNotNull(if (it.isRequired) "Required" else "Optional",
                        it.minimumVersion?.let { v -> "≥ $v" }).joinToString(" · "))
                }
            }
            InlineHeading("Updates")
            val observation = if (duplicate) null else ModUpdateInsight.observationFor(
                mod.manifest.uniqueID, mod.manifest.version, state.updateObservations)
            val ignored = state.ignoredUpdates.values.any {
                it.uniqueID.equals(mod.manifest.uniqueID, true) && it.installedVersion == mod.manifest.version
            }
            Text(when {
                duplicate -> "Update identity is ambiguous"
                update != null -> "${update.installedVersion} → ${update.latestVersion}"
                ignored -> "Update ignored"
                observation != null -> ModUpdateInsight.label(observation.status)
                else -> "Update status unknown"
            }, color = if (update != null) Dark.Forest else Dark.Ink, style = MaterialTheme.typography.bodyMedium)
            Text(ModUpdateInsight.freshness(state.lastUpdateCheckMs, System.currentTimeMillis()),
                color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            state.updateError?.let { Text(it, color = Dark.Warn, style = MaterialTheme.typography.bodySmall) }
            var showChangelog by remember(mod.folderName, update) { mutableStateOf(false) }
            ModUpdateInsight.plainChangelog(update?.changelogHtml)?.let { changelog ->
                TextButton(onClick = { showChangelog = !showChangelog }) { Text(if (showChangelog) "Hide changelog" else "Changelog") }
                if (showChangelog) Text(changelog, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            }
            InlineHeading("Installation")
            InlineFact("Configuration", when (mod.hasConfig) { true -> "Configuration file present"; false -> "No configuration file"; null -> "Not checked" })
            InlineFact("Folder", mod.folderPath)
            var technical by remember(mod.folderName) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button,
                onClickLabel = if (technical) "Hide technical details" else "Show technical details") { technical = !technical },
                verticalAlignment = Alignment.CenterVertically) {
                Text("Technical details", color = Dark.Muted, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f))
                InlineAction(if (technical) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    if (technical) "Hide technical details" else "Show technical details", true, { technical = !technical })
            }
            if (technical) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InlineFact("Unique ID", mod.manifest.uniqueID)
                InlineFact("Size", if (mod.fileSize > 0) formatBytes(mod.fileSize) else "Not measured")
                if (mod.installedAt > 0) InlineFact("Installed", DateFormat.getDateInstance().format(Date(mod.installedAt)))
                mod.manifest.entryDll?.let { InlineFact("Entry DLL", it) }
                mod.manifest.minimumApiVersion?.let { InlineFact("Declared SMAPI version (not evaluated)", it) }
                if (mod.manifest.updateKeys.isNotEmpty()) InlineFact("Update keys", mod.manifest.updateKeys.joinToString())
            }

        }
    }
}

@Composable
private fun InlineHeading(label: String) {
    Text(label, color = Dark.Ink, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun InlineFact(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, color = Dark.Muted, style = MaterialTheme.typography.labelSmall)
        Text(value, color = Dark.Ink, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InlineStateIcon(icon: ImageVector, label: String, tint: Color) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        Icon(icon, label, tint = tint, modifier = Modifier.size(16.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InlineAction(icon: ImageVector, label: String, enabled: Boolean, action: () -> Unit, tint: Color = Dark.Ink) {
    TooltipBox(positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState()) {
        IconButton(onClick = action, enabled = enabled) { Icon(icon, label, tint = if (enabled) tint else Dark.Muted.copy(alpha = .45f)) }
    }
}

/** The same provider-bound preview and reviewed snapshot/removal as the existing detail page. */
@Composable
internal fun LocalModActionDialog(state: ModManagerState, model: com.sdvsync.ui.viewmodels.ModManagerViewModel) {
    val action = state.localModAction ?: return
    val review = action.review
    var stopped by remember(review) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = model::dismissLocalModAction,
        title = { Text(if (action.backup) "Back up ${action.mod.manifest.name}?" else "Remove ${action.mod.manifest.name}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                action.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (review != null) {
                    Text("${review.folder} · ${review.version}")
                    Text("Access: ${review.provider}. " + if (action.backup) "A verified snapshot will be retained." else "A verified snapshot will be retained before removal.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = stopped, onCheckedChange = { stopped = it }, enabled = !action.busy)
                        Text("Cinderbox and Stardew Valley are fully closed")
                    }
                }
            }
        },
        confirmButton = {
            if (review != null) TextButton(onClick = { model.confirmLocalModAction(stopped) },
                enabled = stopped && !action.busy && !state.profileRecoveryPending) { Text(if (action.backup) "Back up" else "Remove") }
            else if (!action.busy) TextButton(onClick = { model.reviewLocalModAction(action.mod, action.backup) }) { Text("Review again") }
        },
        dismissButton = { TextButton(onClick = model::dismissLocalModAction, enabled = !action.busy) { Text("Cancel") } }
    )
}
