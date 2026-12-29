package com.sdvsync.ui.screens

import org.junit.Assert.*
import com.sdvsync.console.ConsoleSessionTracker
import com.sdvsync.console.LogWindow
import org.junit.Test

class SmapiLogTailTest {
    @Test fun onlyCompleteLinesAndNoPartialBoundary() {
        val data = "old fragment\n[08:15:00 INFO SMAPI] Ready\r\n[08:15:01 WARN Test] Writing".toByteArray()
        val tracker = ConsoleSessionTracker()
        val window = LogWindow("test", "1", 0, data.size.toLong() + 4, 4, byteArrayOf(), data)
        assertEquals(listOf("[08:15:00 INFO SMAPI] Ready"), tracker.accept(window, 1).current.lines)
        assertEquals(LogLevel.INFO, logLevel("[08:15:00 INFO SMAPI] Ready"))
        assertEquals(LogLevel.ERROR, logLevel("[08:15:00 ERROR Test] Error"))
        assertEquals(LogLevel.ERROR, logLevel("[08:15:00 ALERT Test] Alert"))
        assertNull(logLevel("    stack trace"))
    }

    @Test fun retentionIsBoundedAndKeepsNewest() {
        val data = (0..600).joinToString("\n", postfix = "\n").toByteArray()
        val rows = ConsoleSessionTracker().accept(LogWindow("test", "1", 0, data.size.toLong(), 0,
            data.copyOfRange(0, minOf(data.size, LogWindow.PREFIX)), data), 1).current.lines
        assertEquals(601, rows.size)
        assertEquals("600", rows.last())
    }
}
