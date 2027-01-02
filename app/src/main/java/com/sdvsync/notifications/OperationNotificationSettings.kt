package com.sdvsync.notifications

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Explicit permission/settings action. Do not repeatedly prompt on background work. */
@Composable
internal fun OperationNotificationSettings() {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    var enabled by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    var promoted by remember { mutableStateOf(true) }
    fun refresh() {
        enabled = manager.areNotificationsEnabled()
        OperationNotifications.refreshPresentation()
        promoted = Build.VERSION.SDK_INT < 36 || runCatching { manager.canPostPromotedNotifications() }.getOrDefault(false)
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    LifecycleResumeEffect(context) {
        refresh()
        onPauseOrDispose { }
    }
    if (!enabled) {
        TextButton(onClick = {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            request.launch(Manifest.permission.POST_NOTIFICATIONS)
        else openSettings(context, false)
    }) { Text("Enable operation notifications") }
        TextButton(onClick = { openSettings(context, false) }) { Text("Notification settings") }
    } else if (Build.VERSION.SDK_INT >= 36) TextButton(onClick = { openSettings(context, true) }) {
        Text(if (promoted) "Live Updates settings" else "Enable Android Live Updates")
    }
}

private fun openSettings(context: Context, promoted: Boolean) {
    val intent = Intent(if (promoted && Build.VERSION.SDK_INT >= 36)
        Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName)
    runCatching { context.startActivity(intent) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName)) }
    }
}
