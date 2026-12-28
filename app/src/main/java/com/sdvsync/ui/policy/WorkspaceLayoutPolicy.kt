package com.sdvsync.ui.policy

/** Effective width accounts for accessibility font scaling, not just hardware width. */
object WorkspaceLayoutPolicy {
    private fun effectiveWidth(widthDp: Float, fontScale: Float): Float =
        widthDp / fontScale.coerceAtLeast(1f)

    fun stackTopBar(widthDp: Float, fontScale: Float): Boolean =
        effectiveWidth(widthDp, fontScale) < 460f

    fun tabColumns(widthDp: Float, fontScale: Float): Int =
        if (effectiveWidth(widthDp, fontScale) < 350f) 3 else 5

    fun stackActions(widthDp: Float, fontScale: Float): Boolean =
        effectiveWidth(widthDp, fontScale) < 340f
}
