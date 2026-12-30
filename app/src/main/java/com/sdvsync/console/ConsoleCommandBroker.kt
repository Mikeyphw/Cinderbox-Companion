package com.sdvsync.console

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class CommandSuggestion(val name: String, val description: String)
internal data class CommandBridgeState(
    val enabled: Boolean = false, val connected: Boolean = false, val ready: Boolean = false,
    val suggestions: List<CommandSuggestion> = emptyList(), val history: List<String> = emptyList(),
    val feedback: String = "Enable commands to connect the bridge", val busy: Boolean = false,
    val diagnostics: BridgeDiagnostics? = null
)
internal data class CommandRequest(val id: String, val command: String)

/** One outstanding request at a time. A delivered request is never replayed. */
internal class CommandBroker(private val now: () -> Long) {
    private val mutable = MutableStateFlow(CommandBridgeState())
    val state = mutable.asStateFlow()
    private var session: String? = null
    private var lastSeen = 0L
    private var pending: CommandRequest? = null
    private var delivered = false
    private var requestedAt = 0L

    @Synchronized fun enable(enabled: Boolean) {
        if (mutable.value.enabled == enabled) return
        val uncertain = pending != null && delivered
        pending = null; delivered = false; session = null
        mutable.value = CommandBridgeState(enabled = enabled, history = mutable.value.history,
            feedback = if (uncertain) "Previous command outcome unknown; not retried" else if (enabled) "Waiting for Cinderbox bridge mod" else "Commands disabled")
    }

    @Synchronized fun expire() {
        if (session != null && now() - lastSeen > 5_000) {
            val uncertain = pending != null && delivered
            pending = null; delivered = false; session = null
            mutable.value = mutable.value.copy(connected = false, ready = false, busy = false, suggestions = emptyList(), diagnostics = null,
                feedback = if (uncertain) "Command outcome unknown; not retried" else "Bridge disconnected")
        } else if (pending != null && now() - requestedAt > 8_000) {
            pending = null
            mutable.value = mutable.value.copy(busy = false, feedback = if (delivered) "Command outcome unknown; not retried" else "Command expired before delivery")
            delivered = false
        }
    }

    @Synchronized fun submit(raw: String): Boolean {
        expire()
        val command = raw.trim()
        val s = mutable.value
        if (!s.enabled || !s.ready || !s.connected || pending != null || command.isEmpty() || command.length > 1024 || command.any { it.isISOControl() }) return false
        pending = CommandRequest(UUID.randomUUID().toString(), command)
        requestedAt = now(); delivered = false
        mutable.value = s.copy(busy = true, feedback = "Waiting for game", history = (listOf(command) + s.history.filterNot { it == command }).take(50))
        return true
    }

    @Synchronized fun poll(newSession: String, ready: Boolean, catalog: List<CommandSuggestion>?, ackId: String?, ack: String?,
        diagnostics: BridgeDiagnostics? = null): CommandRequest? {
        expire()
        if (!mutable.value.enabled) return null
        if (session != newSession) {
            val uncertain = pending != null && delivered
            pending = null; delivered = false; session = newSession
            mutable.value = mutable.value.copy(busy = false, suggestions = emptyList(), feedback = if (uncertain) "Previous command outcome unknown; not retried" else "Bridge connected")
        }
        lastSeen = now()
        if (ackId != null && delivered && pending?.id == ackId && ack in setOf("queued", "rejected")) {
            pending = null; delivered = false
            mutable.value = mutable.value.copy(busy = false, feedback = if (ack == "queued") "Accepted by SMAPI queue; see live log for output" else "Game rejected command")
        }
        val canDeliver = ready && diagnostics?.allowsCommands != false
        val suggestions = if (diagnostics != null && diagnostics.catalog != BridgeCatalogStatus.READY)
            emptyList() else catalog ?: mutable.value.suggestions
        mutable.value = mutable.value.copy(connected = true, ready = canDeliver, suggestions = suggestions,
            diagnostics = diagnostics)
        if (!canDeliver || delivered) return null
        return pending?.also { delivered = true }
    }
}

internal val consoleCommands = CommandBroker { SystemClock.elapsedRealtime() }
