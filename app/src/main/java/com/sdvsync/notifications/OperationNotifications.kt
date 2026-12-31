package com.sdvsync.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.sdvsync.MainActivity
import com.sdvsync.diagnostics.WorkspaceActivity
import com.sdvsync.diagnostics.WorkspaceActivityKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import com.sdvsync.download.GameDownloadManager

/** Platform-owned Live Updates; foreground service and transaction authority are unchanged. */
internal object OperationNotifications {
    private const val CHANNEL = "workspace-operation-progress"
    private const val ID = 407
    private const val IMPORT_ID = 408
    // Public Android extras protocol; the convenience Builder method is API 36.1.
    private const val PROMOTION = "android.requestPromotedOngoing"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val importActive = MutableStateFlow(false)
    private const val SMAPI_ID = 409
    private const val CINDERBOX_ID = 410

    fun build(context: Context, channel: String, title: String, detail: String,
              intent: PendingIntent, percent: Int?, ongoing: Boolean = true): Notification {
        val p = percent?.coerceIn(0,100)
        return if (Build.VERSION.SDK_INT >= 36 && ongoing) {
            Api36.build(context,channel,title,detail,intent,p)
        } else NotificationCompat.Builder(context,channel)
            .setContentTitle(title).setContentText(detail)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(intent).setOngoing(ongoing).setOnlyAlertOnce(true)
            .apply { if (ongoing) setProgress(if (p == null) 0 else 100,p ?: 0,p == null) }
            .build()
    }

    @RequiresApi(36)
    private object Api36 {
        fun build(context: Context, channel: String, title: String, detail: String,
                  intent: PendingIntent, p: Int?): Notification {
            val style = Notification.ProgressStyle().apply {
                setProgressIndeterminate(p == null)
                if (p != null) {
                    setProgressSegments(listOf(Notification.ProgressStyle.Segment(100)))
                    setProgress(p)
                }
            }
            return Notification.Builder(context,channel)
                .setContentTitle(title).setContentText(detail)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentIntent(intent).setOngoing(true).setOnlyAlertOnce(true)
                .addExtras(Bundle().apply { putBoolean(PROMOTION,true) })
                .setStyle(style).build()
        }
    }

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java).also {
            it.createNotificationChannel(NotificationChannel(CHANNEL,"Active operations",NotificationManager.IMPORTANCE_LOW))
        }
    private fun destination(context: Context, downloads: Boolean = false): PendingIntent =
        PendingIntent.getActivity(context,if (downloads) IMPORT_ID else ID,
            Intent(context,MainActivity::class.java).apply {
                putExtra(if (downloads) "cinderbox_open_downloads" else "cinderbox_open_operations",true)
            },PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun start(context: Context) {
        val app = context.applicationContext
        scope.launch {
            WorkspaceActivity.active.combine(importActive) { active, importing -> active to importing }.collect { (active, importing) ->
                runCatching {
                    val manager = manager(app)
                    val kinds = active.keys.filter { it != WorkspaceActivityKind.SYNC_PREVIEW }
                    if (kinds.isEmpty() || importing) manager.cancel(ID)
                    else {
                        val title = if (kinds.size == 1) when (kinds.single()) {
                            WorkspaceActivityKind.MOD_INSTALL -> "Installing mods"
                            WorkspaceActivityKind.MOD_BULK -> "Updating mod states"
                            WorkspaceActivityKind.MOD_RESTORE -> "Restoring mod snapshot"
                            WorkspaceActivityKind.MOD_PROFILE -> "Switching mod profile"
                            WorkspaceActivityKind.SYNC_TRANSFER -> "Transferring saves"
                            WorkspaceActivityKind.SAVE_BACKUP -> "Backing up saves"
                            WorkspaceActivityKind.SAVE_RESTORE -> "Restoring saves"
                            WorkspaceActivityKind.SYNC_PREVIEW -> "Preparing sync"
                        } else "Cinderbox operations"
                        manager.notify(ID,build(app,CHANNEL,title,"In progress",destination(app),null))
                    }
                }
            }
        }
        scope.launch {
            GameDownloadManager._smapiProgress.collect { p ->
                runCatching {
                    val manager = manager(app)
                    if (p.isDownloading || p.isRunning) {
                        val percent = when {
                            p.isDownloading && p.totalDownloadBytes > 0 -> (p.downloadedBytes.toDouble() * 100 / p.totalDownloadBytes).toInt()
                            p.isRunning && p.totalFiles > 0 -> (p.extractedFiles.toDouble() * 100 / p.totalFiles).toInt()
                            else -> null
                        }
                        manager.notify(SMAPI_ID,build(app,CHANNEL,
                            if (p.isDownloading) "Downloading SMAPI" else "Installing SMAPI",
                            if (p.isDownloading) "Downloading archive" else "Preparing game setup",destination(app),percent))
                    } else manager.cancel(SMAPI_ID)
                }
            }
        }
        scope.launch {
            GameDownloadManager._cinderboxProgress.collect { p ->
                runCatching {
                    val manager = manager(app)
                    if (p.isDownloading) manager.notify(CINDERBOX_ID,build(app,CHANNEL,"Downloading Cinderbox",
                        "Transferring APK",destination(app),if (p.totalBytes > 0)
                            (p.downloadedBytes.toDouble() * 100 / p.totalBytes).toInt() else null))
                    else manager.cancel(CINDERBOX_ID)
                }
            }
        }
    }
    fun importProgress(context: Context, done: Int?, total: Int?) {
        importActive.value = true
        runCatching {
            val manager = manager(context)
            manager.cancel(ID)
            val percent = if (done != null && total != null && total > 0) (done * 100 / total).coerceIn(0,100) else null
            // A per-container count is not global install completion.
            manager.notify(IMPORT_ID,build(context,CHANNEL,"Importing mod archives",
                if (percent == null) "Reading archive" else "Preparing current batch · $done/$total",
                destination(context,true),percent))
        }
    }
    fun endImport(context: Context) {
        importActive.value = false
        runCatching { manager(context).cancel(IMPORT_ID) }
    }
}
