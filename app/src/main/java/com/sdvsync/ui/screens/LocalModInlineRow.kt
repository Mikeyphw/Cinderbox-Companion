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
import com.sdvsync.ui.theme.CinderboxColors as Dark
import com.sdvsync.ui.viewmodels.ModManagerState
import java.text.DateFormat
import java.util.Date

private val NEXUS_INSTALL_SOURCE = Regex("(?i)^nexus:([1-9][0-9]{0,11})$")

internal fun localModRowKey(mod: InstalledMod, duplicate: Boolean = false): String {
    mod.localInstanceId?.let { return "instance:$it" }
    val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
    return "mod:" + id + if (duplicate) "\u0000" + mod.folderName else ""
}

/** Narrow row inputs: unrelated inventory or queue changes do not become row inputs. */
@Immutable
internal data class LocalModRowPresentation(
    val selection: Boolean,
    val selected: Boolean,
    val selectable: Boolean,
    val desired: Boolean,
    val pending: Boolean,
    val applying: Boolean,
    val error: Pair<Boolean, String>?,
    val expandAllowed: Boolean,
    val profileName: String,
    val checkUpdatesAllowed: Boolean,
    val updateStatus: String,
    val lastUpdateCheckMs: Long,
    val updateError: String?
)

internal fun localModRowPresentation(mod: InstalledMod, state: ModManagerState, duplicate: Boolean,
    update: ModUpdateInfo?, expanded: Boolean, busy: Boolean, anyInstalled: Boolean): LocalModRowPresentation {
    val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
    val selectable = !duplicate && com.sdvsync.mods.AdvancedLoadoutPolicy.validId(id) &&
        state.folderScope != null && !state.projectionPending && state.error == null
    val status = if (!expanded) "" else when {
        duplicate -> "Update identity is ambiguous"
        update != null -> "${update.installedVersion} → ${update.latestVersion}"
        state.ignoredUpdates.values.any { it.uniqueID.equals(mod.manifest.uniqueID, true) && it.installedVersion == mod.manifest.version } -> "Update ignored"
        else -> ModUpdateInsight.observationFor(mod.manifest.uniqueID, mod.manifest.version, state.updateObservations)
            ?.let { ModUpdateInsight.label(it.status) } ?: "Update status unknown"
    }
    return LocalModRowPresentation(state.selectionMode, id in state.selectedModIds, selectable,
        state.effectiveEnabled(mod), id in state.pendingMembership && !state.rootWorkspace.enabled,
        id in state.pendingMembership && state.membershipApplying, state.membershipErrors[id],
        !busy || state.membershipApplying || state.inventoryReconciling || state.projectionPending,
        if (expanded) state.effectiveProfileName else "",
        expanded && !busy && !state.isCheckingUpdates && anyInstalled, status,
        if (expanded) state.lastUpdateCheckMs else 0L, if (expanded) state.updateError else null)
}

/** Uses the existing inventory and update cache. Expanding never starts IO or navigates. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun LocalModInlineRow(
    mod: InstalledMod,
    presentation: LocalModRowPresentation,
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
    onLongSelect: () -> Unit = {},
    toggleBusy: Boolean = busy
) {
    val requirements = remember(mod.manifest) { ModDependencyPolicy.requirements(mod.manifest) }
    val selection = presentation.selection
    val open = expanded
    val blocking = duplicate || issues.any { it.blocking }
    val nexusId = if (open) remember(mod.manifest.updateKeys, mod.installedFrom) {
        ProfileWorkspacePolicy.nexusId(mod)
            ?: mod.installedFrom?.let { NEXUS_INSTALL_SOURCE.matchEntire(it)?.groupValues?.get(1) }
    } else null
    val uriHandler = LocalUriHandler.current
    Column(Modifier.fillMaxWidth()
        .background(if (presentation.selected) Dark.Forest.copy(alpha = 0.12f) else if (open) Dark.Ink.copy(alpha = 0.055f) else Color.Transparent, RoundedCornerShape(12.dp))
        .testTag("cbfinal10.r1.mod.row")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 2.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (selection) Checkbox(checked = presentation.selected, enabled = presentation.selectable,
                onCheckedChange = { onSelect() })
            Column(Modifier.weight(1f).combinedClickable(enabled = if (selection) presentation.selectable else presentation.expandAllowed,
                role = Role.Button, onClickLabel = if (selection) { if (presentation.selected) "Deselect mod" else "Select mod" } else if (open) "Collapse details" else "Expand details",
                onLongClickLabel = "Select mod", onLongClick = if (presentation.selectable) onLongSelect else null,
                onClick = if (selection) onSelect else onExpand)
                .semantics { stateDescription = if (selection) { if (presentation.selected) "Selected" else "Not selected" } else if (open) "Expanded" else "Collapsed" }
                .testTag("cbfinal10.r1.mod.expand").padding(vertical = 6.dp, horizontal = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(mod.manifest.name, color = Dark.Ink, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f), maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                    if (!selection) Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                        tint = Dark.Muted, modifier = Modifier.size(18.dp))
                }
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
                    if (presentation.pending) InlineStateIcon(Icons.Outlined.Schedule, if (presentation.applying) "Applying" else "Pending deployment", Dark.Muted)
                    if (blocking || issues.isNotEmpty()) InlineStateIcon(
                        if (blocking) Icons.Outlined.Warning else Icons.Outlined.Info,
                        if (duplicate) "Duplicate UniqueID" else "Compatibility finding", if (blocking) Dark.Danger else Dark.Warn)
                    if (update != null && !duplicate) InlineStateIcon(Icons.Outlined.SystemUpdate, "Update available", Dark.Forest)
                    if (mod.hasConfig == true) InlineStateIcon(Icons.Outlined.Settings, "Has configuration", Dark.Muted)
                    if (requirements.isNotEmpty()) InlineStateIcon(Icons.Outlined.Extension, "Has requirements", Dark.Muted)
                }
            }
            if (!selection) {
                Switch(checked = presentation.desired, enabled = !duplicate && com.sdvsync.mods.AdvancedLoadoutPolicy.validId(ModSelectionPolicy.normalized(mod.manifest.uniqueID)) && !toggleBusy, onCheckedChange = onToggle,
                    modifier = Modifier.testTag("cbfinal08.mod.toggle").semantics {
                        contentDescription = "Enable ${mod.manifest.name} in active profile"
                    })
            }
        }
        presentation.error?.let { (requested, message) ->
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(message, color = Dark.Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(enabled = !toggleBusy && !duplicate, onClick = { onToggle(requested) }) { Text("Retry") }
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
                InlineAction(Icons.Outlined.SystemUpdate, "Check updates for installed mods",
                    presentation.checkUpdatesAllowed && !selection, onCheckUpdates)
                InlineAction(Icons.Outlined.Inventory2, "Back up mod", !busy && !selection && !duplicate, onBackup)
                InlineAction(Icons.Outlined.DeleteOutline, "Remove mod", !busy && !selection && !duplicate, onRemove, Dark.Danger)
                InlineAction(Icons.Outlined.MoreHoriz, "Advanced mod actions", !busy && !selection && !duplicate, onAdvanced)
            }
            InlineFact("Profile", "${presentation.profileName} · ${if (mod.enabled) "Enabled" else "Disabled"}")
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
            Text(presentation.updateStatus, color = if (update != null) Dark.Forest else Dark.Ink, style = MaterialTheme.typography.bodyMedium)
            Text(ModUpdateInsight.freshness(presentation.lastUpdateCheckMs, System.currentTimeMillis()),
                color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
            presentation.updateError?.let { Text(it, color = Dark.Warn, style = MaterialTheme.typography.bodySmall) }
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
    if (action.backup || action.busy) return
    AlertDialog(
        onDismissRequest = model::dismissLocalModAction,
        title = { Text("Remove ${action.mod.manifest.name}?") },
        text = { Text("Remove ${action.mod.folderName} from Mods. A verified backup will be retained.") },
        confirmButton = { TextButton(onClick = { model.confirmLocalModAction(true) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = model::dismissLocalModAction) { Text("Cancel") } }
    )
}
