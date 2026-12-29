package com.sdvsync.console

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.sdvsync.BuildConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** System-installed Quick Settings affordance, never a second console reader. */
class ConsoleTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onTileAdded() { super.onTileAdded(); render(ConsoleOverlayService.status.value) }

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch { ConsoleOverlayService.status.collect { render(it) } }
    }

    override fun onStopListening() {
        listening?.cancel(); listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render(status: OverlayStatus) {
        val tile = qsTile ?: return
        tile.state = when {
            BuildConfig.CBNX_LAB || status == OverlayStatus.STARTING -> Tile.STATE_UNAVAILABLE
            status == OverlayStatus.RUNNING -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = when (status) {
            OverlayStatus.RUNNING -> "Tap to close"
            OverlayStatus.STARTING -> "Starting"
            OverlayStatus.FAILED -> "Tap to retry"
            OverlayStatus.OFF -> "Tap to show"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (BuildConfig.CBNX_LAB) return
        if (isLocked) unlockAndRun { handleClick() } else handleClick()
    }

    private fun handleClick() {
        when (ConsoleOverlayService.status.value) {
            OverlayStatus.RUNNING -> ConsoleOverlayService.stop(this)
            OverlayStatus.STARTING -> return
            else -> {
                // Foreground trampoline, not a background FGS start. Android 15+
                // no longer grants the overlay-permission exemption without a visible overlay.
                val launch = Intent(this, ConsoleShortcutActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(
                    this, 1101, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                else collapseLegacy(launch)
            }
        }
    }

    // The PendingIntent overload was introduced in API 34. This is the only
    // supported collapse API on older releases; keep the lint exception local
    // and independently guard the deprecated overload against API 34+.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun collapseLegacy(launch: Intent) {
        check(Build.VERSION.SDK_INT < 34)
        startActivityAndCollapse(launch)
    }

    companion object {
        internal fun refresh(context: Context) {
            if (!BuildConfig.CBNX_LAB) runCatching {
                TileService.requestListeningState(context, ComponentName(context, ConsoleTileService::class.java))
            }
        }
    }
}
