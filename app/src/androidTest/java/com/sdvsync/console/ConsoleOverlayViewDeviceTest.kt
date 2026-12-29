package com.sdvsync.console

import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Pure synthetic native controls; does not request overlay permission or start the service. */
@RunWith(AndroidJUnit4::class)
class ConsoleOverlayViewDeviceTest {
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    @Test fun sharedSnapshotMinimizeRestoreAndControlCallbacks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            var pauses = 0
            var closes = 0
            lateinit var panel: ConsoleOverlayView
            var minimized = false
            panel = ConsoleOverlayView(instrumentation.targetContext, 75,
                onOpacity = {}, onPause = { if (it) pauses++ },
                onMinimize = { minimized = !minimized; panel.setMinimized(minimized) },
                onClose = { closes++ }, onMove = { _, _, _ -> }, onResize = { _, _, _ -> })
            fun byLabel(label: String) = descendants(panel).single { it.contentDescription == label }
            val list = descendants(panel).filterIsInstance<ListView>().single()
            val first = ConsoleSession("s1", "Synthetic", 1, 2, listOf("[INFO] first"))
            panel.render(LiveConsoleState(status = ConsoleStatus.WATCHING, current = first))
            assertEquals(1, list.adapter.count)
            byLabel("Pause live console").performClick()
            assertEquals(1, pauses)
            byLabel("Minimize console").performClick()
            assertTrue(minimized)
            assertEquals(View.VISIBLE, byLabel("Restore floating console").visibility)
            panel.render(LiveConsoleState(status = ConsoleStatus.WATCHING,
                current = first.copy(lines = listOf("[INFO] first", "[WARN] second"))))
            byLabel("Restore floating console").performClick()
            assertFalse(minimized)
            assertEquals(2, list.adapter.count)
            byLabel("Close console").performClick()
            assertEquals(1, closes)
        }
    }
}
