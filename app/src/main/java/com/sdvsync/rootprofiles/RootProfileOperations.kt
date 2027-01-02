package com.sdvsync.rootprofiles

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.sdvsync.MainActivity
import com.sdvsync.notifications.OperationNotifications
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RootOperationProgress(
    val done: Int = 0, val total: Int = 0, val mod: String = "",
    val detail: String = "Checking storage and root access"
) {
    val percent: Int? get() = if (total > 0) (done.toLong() * 100 / total).toInt().coerceIn(0, 100) else null
    fun event(key: String, value: String): RootOperationProgress = when (key) {
        "progress" -> {
            val fields = value.split(':', limit = 3)
            val d = fields.getOrNull(0)?.toIntOrNull()
            val t = fields.getOrNull(1)?.toIntOrNull()
            if (d != null && t != null && t in 0..10000 && d in 0..t)
                copy(done = d, total = t, mod = fields.getOrNull(2).orEmpty(), detail = "Synchronizing mods · $d/$t")
            else this
        }
        "files" -> {
            val fields = value.split(':')
            val n = fields.getOrNull(1)?.toLongOrNull()?.takeIf { it >= 0 }
            val b = fields.getOrNull(2)?.toLongOrNull()?.takeIf { it >= 0 }
            if (n == null) this else copy(detail = if (fields.firstOrNull() == "copy")
                "Copying · $n entries · ${(b ?: 0)/1048576} MiB" else "Checking $n entries")
        }
        "phase" -> when (value) {
            "activating" -> copy(detail = "Activating isolated profile")
            "native_activating" -> copy(detail = "Publishing native profile")
            "native_downloading" -> copy(detail = "Downloading qualified native SMAPI")
            "native_installing" -> copy(detail = "Installing qualified native SMAPI")
            else -> this
        }
        else -> this
    }
}
internal data class RootOperationState(
    val busy: Boolean = false, val action: RootProfileAction? = null,
    val progress: RootOperationProgress = RootOperationProgress(), val result: RootProfileResult? = null,
    val failure: String? = null
)

/** User-initiated only; the pending request is process-local and never restored
 * after process death. The module journal handles interrupted mutations. */
internal object RootProfileOperations {
    data class Request(val action: RootProfileAction, val plan: RootProfilePlan?)
    private val mutable = MutableStateFlow(RootOperationState())
    val state = mutable.asStateFlow()
    private var pending: Request? = null

    @Synchronized fun start(context: Context, action: RootProfileAction, plan: RootProfilePlan?): Boolean {
        if (mutable.value.busy) return false
        require(action.needsPlan == (plan != null))
        pending = Request(action, plan)
        mutable.value = RootOperationState(busy = true, action = action)
        return try {
            ContextCompat.startForegroundService(context, Intent(context, RootProfileService::class.java))
            true
        } catch (e: Exception) {
            pending = null
            mutable.value = RootOperationState(failure = e.message ?: "Could not start root operation")
            false
        }
    }
    @Synchronized fun claim(): Request? = pending.also { pending = null }
    fun event(key: String, value: String) {
        val current = mutable.value
        if (current.busy) mutable.value = current.copy(progress = current.progress.event(key, value))
    }
    fun completed(result: RootProfileResult) { mutable.value = mutable.value.copy(busy = false, result = result) }
    fun failed(message: String) { mutable.value = mutable.value.copy(busy = false, failure = message) }
    fun interrupted() {
        if (mutable.value.busy) mutable.value = mutable.value.copy(busy = false,
            failure = "Root operation interrupted. Check status before retrying.")
    }
}

class RootProfileService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var lastUpdate = 0L
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job?.isActive == true) return START_NOT_STICKY
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Root profile operations", NotificationManager.IMPORTANCE_DEFAULT))
        val request = RootProfileOperations.claim()
        if (request == null) { stopSelf(startId); return START_NOT_STICKY }
        try { startForeground(ID, notification("Preparing root profile", "Checking storage", null, true)) }
        catch (_: Exception) { RootProfileOperations.interrupted(); stopSelf(startId); return START_NOT_STICKY }
        job = scope.launch {
            try {
                val events: (String, String) -> Unit = { key, value ->
                    RootProfileOperations.event(key, value)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUpdate >= 500 || key == "phase") {
                        lastUpdate = now
                        val p = RootProfileOperations.state.value.progress
                        runCatching { manager.notify(ID, notification("Root profile operation", p.detail, p.percent, true)) }
                    }
                }
                val result = if (request.action == RootProfileAction.NATIVE_LAUNCH) {
                    val status = NativeSmapiInstaller(this@RootProfileService).ensureReady(events)
                    if (!status.success) status else RootProfileClient().run(request.action, request.plan, events)
                } else RootProfileClient().run(request.action, request.plan, events)
                RootProfileOperations.completed(result)
                stopForeground(STOP_FOREGROUND_DETACH)
                if (result.launched) runCatching { android.widget.Toast.makeText(this@RootProfileService, if (result.nativeLaunch) "Native profile ready." else "Root profile ready. Press Play in Cinderbox.", android.widget.Toast.LENGTH_LONG).show() }
                val title = if (result.nativeLaunch) "Native profile ready" else if (result.launched) "Root profile ready — press Play" else if (result.success) "Root operation complete" else "Root operation stopped"
                runCatching { manager.notify(ID, notification(title, result.description, null, false)) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                RootProfileOperations.failed(e.message ?: "Root operation failed")
                stopForeground(STOP_FOREGROUND_REMOVE)
                runCatching { manager.notify(ID, notification("Root operation stopped", e.message ?: "Check Companion", null, false)) }
            }
            finally { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }

    private fun notification(title: String, detail: String, percent: Int?, ongoing: Boolean): android.app.Notification {
        val intent = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return OperationNotifications.build(this, CHANNEL, title, detail, intent, percent, ongoing)
    }
    override fun onDestroy() {
        RootProfileOperations.interrupted()
        scope.cancel()
        super.onDestroy()
    }
    private companion object {
        const val CHANNEL = "root-profile-operations"
        const val ID = 411
    }
}
