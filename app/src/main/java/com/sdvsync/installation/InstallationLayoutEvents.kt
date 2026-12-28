package com.sdvsync.installation

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Invalidate only observers of the backend whose layout was actually changed. */
object InstallationLayoutEvents {
    private val changes = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val changed = changes.asSharedFlow()

    fun notifyChanged(installationId: String) {
        changes.tryEmit(installationId)
    }
}
