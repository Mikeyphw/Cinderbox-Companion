package com.sdvsync.qualification

import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.LocalFolderGrouping
import com.sdvsync.mods.LocalFolderRow
import com.sdvsync.ui.screens.LocalModInlineRow
import com.sdvsync.ui.screens.localFolderRowKey
import com.sdvsync.ui.screens.localModRowPresentation
import com.sdvsync.ui.viewmodels.LocalLibraryProjection
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Real production compact row and lazy content keys, in a synthetic flat list.
 * Physical scroll events are paced by wall clock; no live game storage is written. */
@RunWith(AndroidJUnit4::class)
class CbUx08ComposeDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun scroll523() = benchmark(523)
    @Test fun scroll1000() = benchmark(1000)
    @Test fun scroll2000() = benchmark(2000)

    private fun benchmark(size: Int) {
        CbUx08Evidence.enabled()
        val rows = CbUx08Fixtures.rows(size)
        val initial = CbUx08Fixtures.state(rows).copy(folderGrouping = LocalFolderGrouping.NONE)
        val projection = LocalLibraryProjection.project(initial).folderProjection
        val hosts = rows.associate { it.manifest.uniqueID to it.manifest.name }
        val issues = initial.compatibilityIssues.groupBy { it.uniqueId }
        val feedback = mutableListOf<Long>()
        var waitingFor: Pair<String, Boolean>? = null
        var startedAt = 0L
        var anchor: Pair<Int, Int> = 0 to 0
        lateinit var scrollState: androidx.compose.foundation.lazy.LazyListState
        rule.setContent {
            MaterialTheme {
                val scroll = rememberLazyListState()
                scrollState = scroll
                var overlay by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
                val state = initial.copy(pendingMembership = overlay)
                LazyColumn(state = scroll, modifier = Modifier.fillMaxSize().testTag("cbux08.fixture.list")) {
                    items(projection.rows, key = { localFolderRowKey(it, emptySet()) }, contentType = { "mod" }) { row ->
                        val mod = (row as LocalFolderRow.Mod).mod
                        val id = mod.manifest.uniqueID
                        val update = initial.updates[id]
                        val presentation = localModRowPresentation(mod, state, false, update, false, false, true)
                        LocalModInlineRow(mod, presentation, issues[id].orEmpty(), update, false, false, false,
                            {}, {}, { enabled ->
                                startedAt = System.nanoTime()
                                waitingFor = id to enabled
                                overlay = overlay + (id to enabled)
                            }, {}, {}, {}, {}, {},
                            contentPackHostName = mod.manifest.contentPackFor?.uniqueID?.let(hosts::get))
                        SideEffect {
                            if (waitingFor == (id to presentation.desired)) {
                                feedback += ((System.nanoTime() - startedAt) / 1_000L).coerceAtLeast(0)
                                waitingFor = null
                            }
                        }
                    }
                }
            }
        }
        val list = rule.onNodeWithTag("cbux08.fixture.list")
        list.performScrollToIndex(size / 2)
        rule.waitForIdle()
        rule.runOnIdle { anchor = scrollState.firstVisibleItemIndex to scrollState.firstVisibleItemScrollOffset }
        repeat(40) {
            rule.onAllNodesWithTag("cbfinal08.mod.toggle").onFirst().performClick()
            rule.waitForIdle()
        }
        rule.runOnIdle {
            assertEquals(40, feedback.size)
            assertEquals(anchor, scrollState.firstVisibleItemIndex to scrollState.firstVisibleItemScrollOffset)
        }
        CbUx08Evidence.samples(size, "synthetic_toggle_compose_commit", feedback.toList(),
            JSONObject().put("anchor_unchanged", true).put("lane", "synthetic_row_callback_to_side_effect"))

        list.performScrollToIndex(0)
        rule.waitForIdle()
        val frameDurations = Collections.synchronizedList(mutableListOf<Long>())
        val lateFrames = AtomicInteger()
        val missedCallbacks = AtomicInteger()
        val deadlineFrames = AtomicInteger()
        val worker = HandlerThread("cbux08-frame-metrics").apply { start() }
        val handler = Handler(worker.looper)
        val window = rule.activity.window
        @Suppress("DEPRECATION")
        val refreshRate = rule.activity.windowManager.defaultDisplay.refreshRate.toDouble()
        require(refreshRate.isFinite() && refreshRate > 0)
        val budgetNs = (1_000_000_000.0 / refreshRate).toLong()
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            missedCallbacks.addAndGet(dropped)
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (duration > 0L && metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
                val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else -1L
                if (deadline > 0L) deadlineFrames.incrementAndGet()
                if (duration > (deadline.takeIf { it > 0 } ?: budgetNs)) lateFrames.incrementAndGet()
                frameDurations.add(duration / 1_000L)
            }
        }
        try {
            rule.runOnIdle { window.addOnFrameMetricsAvailableListener(listener, handler) }
            repeat(8) { pacedSwipe() }
            rule.waitForIdle()
            rule.runOnIdle { assertTrue(scrollState.firstVisibleItemIndex > 0) }
        } finally {
            rule.runOnIdle { window.removeOnFrameMetricsAvailableListener(listener) }
            val drained = CountDownLatch(1)
            handler.post { drained.countDown() }
            check(drained.await(5, TimeUnit.SECONDS)) { "Frame metrics callback queue did not drain" }
            worker.quitSafely()
            worker.join(5_000L)
        }
        val measured = synchronized(frameDurations) { frameDurations.toList() }
        assertTrue("No actual window frame metrics were captured", measured.isNotEmpty())
        CbUx08Evidence.samples(size, "synthetic_scroll_frame", measured, JSONObject()
            .put("refresh_hz", refreshRate).put("late_frames", lateFrames.get())
            .put("deadline_frames", deadlineFrames.get()).put("metric_callbacks_dropped", missedCallbacks.get())
            .put("lane", "debug_window_flat_production_rows"))
        val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        CbUx08Evidence.emit(JSONObject().put("kind", "memory").put("size", size).put("lane", "compose")
            .put("pss_kib", mem.totalPss).put("java_used_bytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()))
        CbUx08Evidence.emit(JSONObject().put("kind", "complete").put("lane", "compose").put("size", size))
    }

    private fun pacedSwipe() {
        val input = InstrumentationRegistry.getInstrumentation()
        val origin = IntArray(2)
        var width = 0
        var height = 0
        rule.runOnIdle {
            val view = rule.activity.window.decorView
            view.getLocationOnScreen(origin)
            width = view.width
            height = view.height
        }
        require(width > 0 && height > 0)
        val x = origin[0] + width * 0.35f
        val startY = origin[1] + height * 0.75f
        val endY = origin[1] + height * 0.25f
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, y: Float) {
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try { e.source = InputDevice.SOURCE_TOUCHSCREEN; input.sendPointerSync(e) }
            finally { e.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, startY)
        for (step in 1..24) {
            SystemClock.sleep(16)
            event(MotionEvent.ACTION_MOVE, startY + (endY - startY) * step / 24f)
        }
        event(MotionEvent.ACTION_UP, endY)
        SystemClock.sleep(150)
    }
}
