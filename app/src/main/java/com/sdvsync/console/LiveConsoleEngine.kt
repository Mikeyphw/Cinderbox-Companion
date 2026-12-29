package com.sdvsync.console

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

internal enum class ConsoleStatus { IDLE, DISCOVERING, WATCHING, NO_LOG, PAUSED }
internal data class LiveConsoleState(
    val mode: ConsoleMode = ConsoleMode.AUTO,
    val status: ConsoleStatus = ConsoleStatus.IDLE,
    val provider: String? = null,
    val current: ConsoleSession? = null,
    val history: List<ConsoleSession> = emptyList(),
    val historyError: Boolean = false,
    val sourceError: String? = null
)

/** Application singleton. One read loop irrespective of the number of visible clients.
 * No game/service process assumption, no background polling without a surface lease. */
internal class LiveConsoleEngine(context: Context) {
    private val access = ConsoleLogAccess(context.applicationContext)
    private val store = ConsoleHistory(File(context.filesDir, "smapi-console-history-v1"))
    private val tracker = ConsoleSessionTracker()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val selection = MutableStateFlow(access.saved())
    private val consumers = MutableStateFlow(0)
    private val paused = MutableStateFlow(false)
    private val control = MutableStateFlow(0L)
    private val purge = MutableStateFlow(0L)
    private val _state = MutableStateFlow(LiveConsoleState(mode = selection.value.mode))
    val state: StateFlow<LiveConsoleState> = _state.asStateFlow()

    private data class Config(val selected: ConsoleSelection, val active: Boolean, val paused: Boolean,
                              val retry: Long, val purge: Long)

    init {
        scope.launch {
            var history = try { store.load() } catch (_: Exception) {
                _state.update { it.copy(historyError = true) }; emptyList()
            }
            _state.update { it.copy(history = history) }
            var lastSelection = selection.value
            var cleared = 0L
            fun persist(session: ConsoleSession) {
                try { store.save(session) }
                catch (_: Exception) { _state.update { it.copy(historyError = true) } }
            }
            fun archive(session: ConsoleSession?) {
                if (session == null) return
                persist(session)
                history = (listOf(session) + history.filterNot { it.id == session.id })
                    .take(ConsoleHistory.LIMIT - 1)
            }
            combine(selection, consumers.map { it > 0 }.distinctUntilChanged(), paused, control, purge) {
                    selected, active, hold, retry, clear -> Config(selected, active, hold, retry, clear)
            }.collectLatest { config ->
                if (config.selected != lastSelection) {
                    archive(tracker.end("Source changed"))
                    lastSelection = config.selected
                    _state.update { it.copy(mode = config.selected.mode, current = null, provider = null,
                        history = history, sourceError = null) }
                }
                if (config.purge != cleared) {
                    cleared = config.purge
                    try {
                        store.clearExcept(tracker.current?.id)
                        history = emptyList()
                        _state.update { it.copy(history = history, historyError = false) }
                    } catch (_: Exception) { _state.update { it.copy(historyError = true) } }
                }
                if (!config.active || config.paused) {
                    _state.update { it.copy(status = if (config.paused) ConsoleStatus.PAUSED else ConsoleStatus.IDLE) }
                    return@collectLatest
                }
                if (tracker.current == null) _state.update { it.copy(status = ConsoleStatus.DISCOVERING) }
                while (currentCoroutineContext().isActive) {
                    val observation = try { access.read(config.selected) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                    currentCoroutineContext().ensureActive()
                    if (observation == null) {
                        _state.update { it.copy(status = ConsoleStatus.NO_LOG,
                            sourceError = if (config.selected.mode == ConsoleMode.AUTO) null
                                else "Selected log unavailable. Reopen it or switch to automatic discovery.") }
                    } else {
                        val previous = tracker.current
                        val result = tracker.accept(observation.log, System.currentTimeMillis())
                        archive(result.closed)
                        if (previous != result.current) {
                            persist(result.current)
                            history = history.filterNot { it.id == result.current.id }.take(ConsoleHistory.LIMIT - 1)
                        }
                        _state.update { it.copy(status = ConsoleStatus.WATCHING, provider = observation.provider,
                            current = result.current, history = history, sourceError = null) }
                    }
                    delay(if (observation?.provider == "Root") 2500L else if (observation == null) 3000L else 1200L)
                }
            }
        }
    }

    /** Reference-counted lease used by any screen or future overlay; close is idempotent. */
    fun acquire(): AutoCloseable {
        consumers.update { it + 1 }
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable { if (released.compareAndSet(false, true)) consumers.update { (it - 1).coerceAtLeast(0) } }
    }
    fun select(mode: ConsoleMode, uri: Uri? = null) {
        val next = runCatching { access.select(mode, uri) }.getOrNull()
        if (next == null) {
            _state.update { it.copy(sourceError = "Choose a SMAPI log or an exact Cinderbox ErrorLogs folder.") }
            return
        }
        access.requestDiscovery()
        selection.value = next
        paused.value = false
        control.update { it + 1 }
    }
    fun pause(hold: Boolean) { paused.value = hold }
    fun retry() { access.requestDiscovery(); control.update { it + 1 } }
    suspend fun uploadCurrentLog(): String {
        val selected = selection.value
        val provider = state.value.provider
        require(state.value.current != null && state.value.status != ConsoleStatus.NO_LOG) { "No readable live log" }
        val bytes = access.completeLog(selected, provider)
        check(selection.value == selected) { "Log source changed; retry" }
        return SmapiLogUploader.upload(bytes)
    }
    fun clearHistory() { purge.update { it + 1 } }
}
