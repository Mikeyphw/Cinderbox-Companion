package com.sdvsync.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/** Process-local telemetry, not a transaction lock or installation authority. */
enum class WorkspaceActivityKind {
    MOD_INSTALL, MOD_BULK, MOD_RESTORE, MOD_PROFILE, SYNC_PREVIEW, SYNC_TRANSFER, SAVE_BACKUP, SAVE_RESTORE
}

object WorkspaceActivity {
    private val counts = MutableStateFlow<Map<WorkspaceActivityKind, Int>>(emptyMap())
    val active = counts.asStateFlow()

    fun begin(kind: WorkspaceActivityKind): AutoCloseable {
        counts.update { it + (kind to ((it[kind] ?: 0) + 1)) }
        val closed = AtomicBoolean(false)
        return object : AutoCloseable {
            override fun close() {
                if (closed.compareAndSet(false, true)) counts.update {
                    val remaining = (it[kind] ?: 1) - 1
                    if (remaining == 0) it - kind else it + (kind to remaining)
                }
            }
        }
    }
}
