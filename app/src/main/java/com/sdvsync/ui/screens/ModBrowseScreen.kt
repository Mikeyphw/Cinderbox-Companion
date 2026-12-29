package com.sdvsync.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.sdvsync.R
import com.sdvsync.ui.components.flatFieldColors
import com.sdvsync.ui.theme.CinderboxDarkTokens as Dark
import com.sdvsync.ui.viewmodels.CatalogSurface
import com.sdvsync.ui.viewmodels.ModBrowseViewModel

/** The old browse route is now account access, not a second catalog or a second download flow. */
@Composable
fun ModBrowseScreen(viewModel: ModBrowseViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsState()
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) {
        viewModel.configureWorkspace(CatalogSurface.SAVED)
        viewModel.setCatalogVisible(false)
        viewModel.refreshCatalogAccess()
        onPauseOrDispose { viewModel.setCatalogVisible(false) }
    }
    val uriHandler = LocalUriHandler.current
    // Do not use rememberSaveable for a credential.
    var apiKeyInput by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var removeOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.hasApiKey) { if (state.hasApiKey) { apiKeyInput = ""; reveal = false } }
    if (removeOpen) AlertDialog(onDismissRequest = { removeOpen = false },
        title = { Text("Remove Nexus access?") },
        text = { Text("Saved mods and existing download records remain. A new key is required for live Nexus requests.") },
        confirmButton = { TextButton(onClick = { removeOpen = false; viewModel.removeApiKey() }) { Text("Remove key") } },
        dismissButton = { TextButton(onClick = { removeOpen = false }) { Text("Cancel") } })
    Column(Modifier.fillMaxSize().background(Dark.Background).padding(horizontal = 16.dp)
        .testTag("cbfinal09.nexus.access")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Outlined.ArrowBack, "Back") }
            Text("Nexus access", color = Dark.Ink, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (state.hasApiKey) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.CheckCircle, null, tint = Dark.Forest)
                    Text("API key saved", color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
                }
                Text("Live access is checked by Nexus when you use Discover. A saved key is not proof of a current connection.", color = Dark.Muted)
                Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Return to Discover") }
                TextButton(onClick = { removeOpen = true }) { Text("Remove or replace key", color = Dark.Danger) }
            } else {
                Text("Connect your Nexus account", color = Dark.Ink, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.mods_api_key_description), color = Dark.Muted)
                TextField(value = apiKeyInput, onValueChange = { apiKeyInput = it.take(512) },
                    enabled = !state.isValidatingKey, label = { Text(stringResource(R.string.mods_api_key_hint)) },
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { IconButton(onClick = { reveal = !reveal }) {
                        Icon(if (reveal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            if (reveal) "Hide API key" else "Show API key")
                    } }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("cbfinal09.nexus.key"),
                    colors = flatFieldColors(), isError = state.apiKeyErrorRes != null)
                state.apiKeyErrorRes?.let { Text(stringResource(it), color = Dark.Danger) }
                if (state.isValidatingKey) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button(enabled = apiKeyInput.isNotBlank() && !state.isValidatingKey,
                    onClick = { viewModel.validateAndSaveApiKey(apiKeyInput) },
                    modifier = Modifier.fillMaxWidth().testTag("cbfinal09.nexus.connect")) { Text("Validate and save key") }
                TextButton(onClick = { uriHandler.openUri("https://www.nexusmods.com/users/myaccount?tab=api+access") }) {
                    Icon(Icons.Outlined.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.mods_api_key_get))
                }
                Text("Steam is not required. Saved mods remain available without live Nexus access.", color = Dark.Muted,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
