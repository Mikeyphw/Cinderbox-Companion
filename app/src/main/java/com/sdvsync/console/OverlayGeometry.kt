package com.sdvsync.console

/** Physical pixels relative to the usable display. No Android dependency. */
internal data class OverlayRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun fit(screenWidth: Int, screenHeight: Int, minWidth: Int, minHeight: Int): OverlayRect {
        val sw = screenWidth.coerceAtLeast(1)
        val sh = screenHeight.coerceAtLeast(1)
        val w = width.coerceIn(minWidth.coerceIn(1, sw), sw)
        val h = height.coerceIn(minHeight.coerceIn(1, sh), sh)
        return OverlayRect(x.coerceIn(0, sw - w), y.coerceIn(0, sh - h), w, h)
    }

    fun resize(dx: Int, dy: Int, screenWidth: Int, screenHeight: Int,
               minWidth: Int, minHeight: Int): OverlayRect {
        val base = fit(screenWidth, screenHeight, minWidth, minHeight)
        val maxW = (screenWidth - base.x).coerceAtLeast(1)
        val maxH = (screenHeight - base.y).coerceAtLeast(1)
        return base.copy(
            width = (base.width + dx).coerceIn(minWidth.coerceIn(1, maxW), maxW),
            height = (base.height + dy).coerceIn(minHeight.coerceIn(1, maxH), maxH)
        )
    }
}
