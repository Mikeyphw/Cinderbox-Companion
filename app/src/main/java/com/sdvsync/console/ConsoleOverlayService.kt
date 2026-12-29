package com.sdvsync.console

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Display
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sdvsync.BuildConfig
import com.sdvsync.R
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import org.koin.android.ext.android.inject

internal enum class OverlayStatus { OFF, STARTING, RUNNING, FAILED }

/** Explicitly started from the visible Console screen. Never restarts after process death.
 * The platform overlay is not game-process injection and does not track other apps. */
class ConsoleOverlayService : Service() {
    companion object {
        private const val CHANNEL = "smapi_console_overlay"
        private const val NOTIFICATION = 31
        private const val START = "com.sdvsync.console.START_OVERLAY"
        private const val STOP = "com.sdvsync.console.STOP_OVERLAY"
        private const val PAUSE = "com.sdvsync.console.PAUSE_OVERLAY"
        private const val RESUME = "com.sdvsync.console.RESUME_OVERLAY"
        private const val MINIMIZE = "com.sdvsync.console.MINIMIZE_OVERLAY"
        private const val RESTORE = "com.sdvsync.console.RESTORE_OVERLAY"
        private const val SESSION = "overlay_session"
        private val state = MutableStateFlow(OverlayStatus.OFF)
        internal val status = state.asStateFlow()

        private fun publish(context: Context, status: OverlayStatus) {
            state.value = status
            ConsoleTileService.refresh(context)
        }

        internal fun start(context: Context): Boolean {
            if (BuildConfig.CBNX_LAB || !Settings.canDrawOverlays(context)) return false
            if (state.value == OverlayStatus.STARTING || state.value == OverlayStatus.RUNNING) return true
            publish(context, OverlayStatus.STARTING)
            return try {
                ContextCompat.startForegroundService(context, Intent(context, ConsoleOverlayService::class.java).setAction(START))
                true
            } catch (_: RuntimeException) {
                publish(context, OverlayStatus.FAILED); false
            }
        }

        internal fun stop(context: Context) {
            if (!context.stopService(Intent(context, ConsoleOverlayService::class.java)))
                publish(context, OverlayStatus.OFF)
        }
    }

    private val engine: LiveConsoleEngine by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }
    private val windowContext by lazy {
        if (Build.VERSION.SDK_INT >= 30) {
            val display = checkNotNull(displayManager.getDisplay(Display.DEFAULT_DISPLAY))
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else this
    }
    private val wm by lazy { windowContext.getSystemService(WindowManager::class.java) }
    private var displayRegistered = false
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) stopSelf()
        }
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && panel != null) layout()
        }
    }
    private val prefs by lazy { getSharedPreferences("console_overlay_v1", MODE_PRIVATE) }
    private var panel: ConsoleOverlayView? = null
    private var params: WindowManager.LayoutParams? = null
    private var lease: AutoCloseable? = null
    private var registered = false
    private var failed = false
    private var minimized = false
    private val session = UUID.randomUUID().toString()
    private var lastNotification: Pair<Boolean, Boolean>? = null
    private var preferred = OverlayRect(0, 0, 1, 1)
    private var bubbleX = 0
    private var bubbleY = 0
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != START) {
            // Old notification actions can never revive a stopped/new overlay.
            if (panel == null) { stopSelf(); return START_NOT_STICKY }
            if (intent?.getStringExtra(SESSION) != session) return START_NOT_STICKY
            when (intent?.action) {
                STOP -> stopSelf()
                PAUSE -> engine.pause(true)
                RESUME -> engine.pause(false)
                MINIMIZE -> if (!minimized) toggleMinimized()
                RESTORE -> if (minimized) toggleMinimized()
            }
            return START_NOT_STICKY
        }
        if (panel != null) return START_NOT_STICKY
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "SMAPI floating console",
                NotificationManager.IMPORTANCE_LOW))
            startForeground(NOTIFICATION, notification())
            if (BuildConfig.CBNX_LAB || !Settings.canDrawOverlays(this)) {
                fail(); return START_NOT_STICKY
            }

            preferred = OverlayRect(dp(prefs.getInt("x", 12)), dp(prefs.getInt("y", 32)),
                dp(prefs.getInt("width", 350)), dp(prefs.getInt("height", 330)))
            val view = ConsoleOverlayView(windowContext, prefs.getInt("opacity", 85),
                onPause = { engine.pause(it) },
                onOpacity = { prefs.edit().putInt("opacity", it).apply() },
                onMinimize = { toggleMinimized() }, onClose = { stopSelf() },
                onMove = { dx, dy, finish -> move(dx, dy, finish) },
                onResize = { dx, dy, finish -> resize(dx, dy, finish) },
                onCommandFocus = { focus -> commandFocus(focus) },
                onCommand = { consoleCommands.submit(it) })
            panel = view
            val lp = WindowManager.LayoutParams(1, 1,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT }
            params = lp
            layout(update = false)
            wm.addView(view, lp)
            ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
            displayRegistered = true
            lease = engine.acquire()
            publish(this, OverlayStatus.RUNNING)
            scope.launch { engine.state.collect { view.render(it); refreshNotification() } }
            scope.launch { consoleCommands.state.collect { view.renderCommands(it) } }
            scope.launch { while (isActive) { consoleCommands.expire(); delay(500) } }
            scope.launch {
                while (isActive) {
                    delay(1000)
                    if (!Settings.canDrawOverlays(this@ConsoleOverlayService)) { fail(); break }
                }
            }
        } catch (_: RuntimeException) { fail() }
        return START_NOT_STICKY
    }

    private fun notificationAction(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getService(this, requestCode,
            Intent(this, ConsoleOverlayService::class.java).setAction(action)
                .setData(android.net.Uri.parse("cinderbox-console://overlay/$session/$requestCode"))
                .putExtra(SESSION, session),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(): android.app.Notification {
        val paused = engine.state.value.status == ConsoleStatus.PAUSED
        val open = PendingIntent.getActivity(this, 1102, ConsoleShortcutActivity.openConsoleIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        lastNotification = paused to minimized
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_console_shortcut)
            .setContentTitle("SMAPI floating console")
            .setContentText(if (paused) "Read-only console paused" else "Read-only console active")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, if (paused) "Resume" else "Pause",
                notificationAction(if (paused) RESUME else PAUSE, 1103))
            .addAction(android.R.drawable.ic_menu_view, if (minimized) "Restore" else "Minimize",
                notificationAction(if (minimized) RESTORE else MINIMIZE, 1104))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close overlay", notificationAction(STOP, 1105))
            .build()
    }

    private fun refreshNotification() {
        if (panel != null && lastNotification != ((engine.state.value.status == ConsoleStatus.PAUSED) to minimized)) {
            runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification()) }
        }
    }

    private fun dp(n: Int) = (n * windowContext.resources.displayMetrics.density + .5f).toInt()
    private fun asDp(n: Int) = (n / windowContext.resources.displayMetrics.density + .5f).toInt()

    @Suppress("DEPRECATION")
    private fun space(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1) to
                (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        }
        val point = android.graphics.Point()
        wm.defaultDisplay.getSize(point)
        return point.x.coerceAtLeast(1) to point.y.coerceAtLeast(1)
    }

    private fun fitted(): OverlayRect {
        val (w, h) = space()
        return if (minimized) OverlayRect(bubbleX, bubbleY, dp(56), dp(56)).fit(w, h, dp(56), dp(56))
        else preferred.fit(w, h, dp(260), dp(205))
    }

    private fun layout(update: Boolean = true) {
        val view = panel ?: return
        val lp = params ?: return
        try {
            val rect = fitted()
            lp.x = rect.x; lp.y = rect.y; lp.width = rect.width; lp.height = rect.height
            if (update) wm.updateViewLayout(view, lp)
        } catch (error: RuntimeException) {
            if (!update) throw error
            fail()
        }
    }

    private fun commandFocus(focus: Boolean) {
        val lp = params ?: return
        if (focus && !minimized) lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        layout()
    }

    private fun toggleMinimized() {
        val old = fitted()
        if (!minimized) { bubbleX = old.x; bubbleY = old.y }
        else preferred = preferred.copy(x = old.x, y = old.y)
        minimized = !minimized
        panel?.setMinimized(minimized)
        layout()
        if (!minimized) saveGeometry()
        refreshNotification()
    }

    private fun move(dx: Int, dy: Int, finish: Boolean) {
        val (w, h) = space()
        val rect = fitted().let { it.copy(x = it.x + dx, y = it.y + dy) }
        if (minimized) {
            val next = rect.fit(w, h, dp(56), dp(56))
            bubbleX = next.x; bubbleY = next.y
        } else {
            val next = rect.fit(w, h, dp(260), dp(205))
            // Dragging must not destroy a larger preferred size after rotation.
            preferred = preferred.copy(x = next.x, y = next.y)
        }
        layout()
        if (finish && !minimized) saveGeometry()
    }

    private fun resize(dx: Int, dy: Int, finish: Boolean) {
        if (minimized) return
        val (w, h) = space()
        preferred = fitted().resize(dx, dy, w, h, dp(260), dp(205))
        layout()
        if (finish) saveGeometry()
    }

    private fun saveGeometry() {
        prefs.edit().putInt("x", asDp(preferred.x)).putInt("y", asDp(preferred.y))
            .putInt("width", asDp(preferred.width)).putInt("height", asDp(preferred.height)).apply()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        panel?.post { if (panel != null) layout() }
    }

    private fun fail() {
        failed = true
        publish(this, OverlayStatus.FAILED)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        panel?.finishCommandInput()
        lease?.close(); lease = null
        if (registered) runCatching { unregisterReceiver(receiver) }
        if (displayRegistered) runCatching { displayManager.unregisterDisplayListener(displayListener) }
        panel?.let { runCatching { wm.removeViewImmediate(it) } }
        panel = null; params = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        publish(this, if (failed) OverlayStatus.FAILED else OverlayStatus.OFF)
        super.onDestroy()
    }
}

