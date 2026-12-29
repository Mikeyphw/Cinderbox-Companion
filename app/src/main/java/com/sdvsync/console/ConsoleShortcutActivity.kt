package com.sdvsync.console

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import com.sdvsync.BuildConfig
import com.sdvsync.MainActivity

/** Non-exported foreground entry used only by the user-clicked tile. Returns to the game. */
class ConsoleShortcutActivity : Activity() {
    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launched = savedInstanceState?.getBoolean("launched") == true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || isFinishing) return
        if (launched || BuildConfig.CBNX_LAB) { finish(); return }
        launched = true
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Display over other apps in Console, then start the overlay.", Toast.LENGTH_LONG).show()
            startActivity(openConsoleIntent(this))
        } else if (!ConsoleOverlayService.start(this)) {
            Toast.makeText(this, "Could not start floating console. Open Console to retry.", Toast.LENGTH_LONG).show()
            startActivity(openConsoleIntent(this))
        }
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("launched", launched)
        super.onSaveInstanceState(outState)
    }

    companion object {
        internal const val EXTRA_OPEN_CONSOLE = "cinderbox_open_console"
        internal fun openConsoleIntent(context: Context) = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_OPEN_CONSOLE, true)
    }
}
