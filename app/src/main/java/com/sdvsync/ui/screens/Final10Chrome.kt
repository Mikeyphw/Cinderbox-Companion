package com.sdvsync.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark

/** Shared flat components for live Game/Saves/Settings workflows, without pixel chrome. */
@Composable
internal fun WorkspaceSection(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
                              content: @Composable ColumnScope.() -> Unit) {
    Column(if (onClick == null) modifier.fillMaxWidth() else modifier.fillMaxWidth()
        .clickable(role = Role.Button, onClick = onClick), content = content)
}

@Composable
internal fun WorkspacePageBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, "Back") }
        Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun WorkspaceActionRow(icon: ImageVector, title: String, detail: String? = null,
                                tag: String = "", onClick: () -> Unit) {
    val row = Modifier.fillMaxWidth().then(if (tag.isBlank()) Modifier else Modifier.testTag(tag))
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp)
    Row(row, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = Dark.Forest, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Dark.Ink, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            if (!detail.isNullOrBlank()) Text(detail, color = Dark.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = Dark.Muted, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun WorkspacePrimaryButton(onClick: () -> Unit, modifier: Modifier = Modifier,
    variant: com.sdvsync.ui.components.StardewButtonVariant = com.sdvsync.ui.components.StardewButtonVariant.Primary,
    enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val danger = variant == com.sdvsync.ui.components.StardewButtonVariant.Danger
    Button(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled,
        colors = if (danger) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(), content = content)
}

@Composable
internal fun WorkspaceSecondaryButton(onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled, content = content)
}

@Composable
internal fun WorkspaceProgress(progress: Float, modifier: Modifier = Modifier) {
    LinearProgressIndicator(progress = { if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f },
        modifier = modifier.fillMaxWidth())
}
