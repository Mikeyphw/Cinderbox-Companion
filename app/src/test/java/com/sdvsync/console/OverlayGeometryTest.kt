package com.sdvsync.console

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayGeometryTest {
    @Test fun dragAndRotationKeepWindowReachable() {
        val original = OverlayRect(850, 950, 600, 500)
        assertEquals(OverlayRect(400, 500, 600, 500),
            original.fit(1000, 1000, 260, 205))
        assertEquals(OverlayRect(0, 0, 400, 300),
            original.fit(400, 300, 260, 205))
        assertEquals(original, original.copy().fit(2000, 2000, 260, 205))
    }

    @Test fun resizeKeepsTopLeftAndRespectsAvailableSpace() {
        val base = OverlayRect(200, 100, 300, 250)
        assertEquals(OverlayRect(200, 100, 600, 400),
            base.resize(900, 900, 800, 500, 260, 205))
        assertEquals(OverlayRect(200, 100, 260, 205),
            base.resize(-900, -900, 800, 500, 260, 205))
    }

    @Test fun smallerThanMinimumAndBubbleStayOnScreen() {
        assertEquals(OverlayRect(0, 0, 120, 90),
            OverlayRect(-10, 1000, 500, 500).fit(120, 90, 260, 205))
        assertEquals(OverlayRect(344, 244, 56, 56),
            OverlayRect(900, 900, 56, 56).fit(400, 300, 56, 56))
    }
}
