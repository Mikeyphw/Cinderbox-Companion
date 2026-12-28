package com.sdvsync.cinderbox

import com.sdvsync.installation.InstallationLayoutEvents
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/** Compatibility for the Cinderbox-specific migration and settings screens. */
object CinderboxLayoutEvents {
    val changed = InstallationLayoutEvents.changed
        .filter { it == CinderboxInstallationAdapter.id }.map { Unit }

    fun notifyChanged() {
        InstallationLayoutEvents.notifyChanged(CinderboxInstallationAdapter.id)
    }
}
