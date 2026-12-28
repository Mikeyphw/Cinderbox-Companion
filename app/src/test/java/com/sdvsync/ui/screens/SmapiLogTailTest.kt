package com.sdvsync.ui.screens

import org.junit.Assert.*
import org.junit.Test

class SmapiLogTailTest {
    @Test fun onlyCompleteLinesAndNoPartialBoundary() {
        val data = "old fragment\n[08:15:00 INFO SMAPI] Ready\r\n[08:15:01 WARN Test] Writing".toByteArray()
        assertEquals(listOf("[08:15:00 INFO SMAPI] Ready"), decodeLogTail(data, data.size, true))
        assertEquals(LogLevel.INFO, logLevel("[08:15:00 INFO SMAPI] Ready"))
        assertEquals(LogLevel.ERROR, logLevel("[08:15:00 ERROR Test] Error"))
        assertEquals(LogLevel.ERROR, logLevel("[08:15:00 ALERT Test] Alert"))
        assertNull(logLevel("    stack trace"))
    }

    @Test fun retentionIsBoundedAndKeepsNewest() {
        val data = (0..600).joinToString("\n", postfix = "\n").toByteArray()
        val rows = decodeLogTail(data, data.size, false)
        assertEquals(500, rows.size)
        assertEquals("600", rows.last())
    }
}
