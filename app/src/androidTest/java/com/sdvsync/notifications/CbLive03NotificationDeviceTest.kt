package com.sdvsync.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic platform notifications only; no network, install or real notification actions. */
@RunWith(AndroidJUnit4::class)
class CbLive03NotificationDeviceTest {
    @Test fun platformProgressPauseResumeAndRemoval() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(NotificationManager::class.java)
        assertTrue("Allow Companion notifications before this test", manager.areNotificationsEnabled())
        val channel = "cb-live03-fixture"
        val tag = "cb-live03-fixture"
        val id = 39003
        manager.createNotificationChannel(NotificationChannel(channel, "Live Update test", NotificationManager.IMPORTANCE_LOW))
        val destination = PendingIntent.getActivity(context, id, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val transfer = listOf(OperationNotifications.Control("Pause", destination),
            OperationNotifications.Control("Cancel", destination))
        val pause = listOf(OperationNotifications.Control("Resume", destination),
            OperationNotifications.Control("Cancel", destination))

        fun await(detail: String?): Notification? {
            val deadline = SystemClock.elapsedRealtime() + 8000L
            while (SystemClock.elapsedRealtime() < deadline) {
                val current = manager.activeNotifications.firstOrNull { it.tag == tag && it.id == id }?.notification
                if (detail == null && current == null) return null
                if (detail != null && current?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == detail) return current
                SystemClock.sleep(100)
            }
            throw AssertionError("Fixture notification did not reach requested state")
        }
        fun post(detail: String, percent: Int?, controls: List<OperationNotifications.Control>,
                 promote: Boolean = true, showProgress: Boolean = true): Notification {
            val built = OperationNotifications.build(context, channel, "Synthetic transfer", detail, destination,
                percent, controls = controls, promote = promote, showProgress = showProgress)
            assertTrue(built.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertEquals(controls.map { it.title }, built.actions.orEmpty().map { it.title.toString() })
            if (Build.VERSION.SDK_INT >= 36 && promote) {
                assertTrue(built.extras.getBoolean("android.requestPromotedOngoing"))
                assertTrue("Notification must have promotable characteristics", built.hasPromotableCharacteristics())
            }
            manager.notify(tag, id, built)
            // Android notification update rate is bounded, not a rapid fixture burst.
            SystemClock.sleep(350)
            return requireNotNull(await(detail))
        }

        try {
            val active = post("Downloading", 37, transfer)
            if (Build.VERSION.SDK_INT >= 36) {
                Log.i("CBLIVE03", "sdk=36+ permission=${manager.canPostPromotedNotifications()} actual_promoted=${active.flags and Notification.FLAG_PROMOTED_ONGOING != 0}")
            } else {
                assertEquals(37, active.extras.getInt(Notification.EXTRA_PROGRESS))
                assertEquals(100, active.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            }
            val paused = post("Paused", null, pause, promote = false, showProgress = false)
            assertEquals(listOf("Resume", "Cancel"), paused.actions.orEmpty().map { it.title.toString() })
            assertFalse(paused.extras.getBoolean("android.requestPromotedOngoing"))
            if (Build.VERSION.SDK_INT >= 36) assertEquals(0, paused.flags and Notification.FLAG_PROMOTED_ONGOING)
            assertEquals(0, paused.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            post("Resumed", null, transfer)
            val protected = post("Validating", null, emptyList())
            assertTrue(protected.actions.orEmpty().isEmpty())
            manager.cancel(tag, id)
            assertNull(await(null))
        } finally {
            manager.cancel(tag, id)
            manager.deleteNotificationChannel(channel)
        }
    }
}
