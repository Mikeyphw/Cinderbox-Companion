package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.sdvsync.mods.UserscriptProbe
import com.sdvsync.ui.components.StardewCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun UserscriptProbePanel() {
    val probe = UserscriptProbe.INSTANCE
    var state by remember { mutableStateOf(probe.snapshot()) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        while (true) {
            state = probe.snapshot()
            delay(500)
        }
    }
    StardewCard {
        Column(Modifier.fillMaxWidth().padding(12.dp).testTag("cbusf02.probe"),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Tampermonkey connection test", style = MaterialTheme.typography.titleSmall)
            Text("Experimental local probe only. No Nexus credentials, mods, downloads or installation access. Start here, then switch to Iceraven and open the userscript menu.",
                style = MaterialTheme.typography.bodySmall)
            if (state.listening) {
                Text("Window: ${state.seconds}s · authenticated replies: ${state.pings}",
                    modifier = Modifier.testTag("cbusf02.status"))
                val code = state.code
                if (code != null) {
                    Text("One-time code: $code", modifier = Modifier.testTag("cbusf02.code"))
                    Text("Enter within two minutes in Cinderbox: Pair & test.")
                } else if (!state.paired) {
                    Text("Code expired or attempts exhausted. Start a fresh window.")
                } else Text("Paired. Run Cinderbox: Test connection in Tampermonkey.")
            } else Text("Connection test is off.")
            if (failed) Text("Could not open local port 38473. Stop any other Cinderbox probe and retry.",
                color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { probe.start() } }
                        failed = result.isFailure
                        state = probe.snapshot()
                        busy = false
                    }
                }, modifier = Modifier.testTag("cbusf02.start")) {
                    Text(if (state.listening) "Restart test" else "Start test")
                }
                TextButton(enabled = !busy && state.listening, onClick = {
                    probe.stop()
                    state = probe.snapshot()
                }, modifier = Modifier.testTag("cbusf02.stop")) { Text("Stop / revoke") }
            }
            Text("Keep Cinderbox alive while testing. The window ends after ten minutes or process death.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
