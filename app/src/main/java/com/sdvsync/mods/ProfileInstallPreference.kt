package com.sdvsync.mods

import android.content.Context

/** Synchronously visible to both foreground and service archive review/commit. */
object ProfileInstallPreference {
    private fun prefs(context: Context) = context.getSharedPreferences("profile_install_policy", Context.MODE_PRIVATE)
    fun autoEnable(context: Context): Boolean = prefs(context).getBoolean("enable_new_mods", true)
    fun setAutoEnable(context: Context, enabled: Boolean) {
        check(prefs(context).edit().putBoolean("enable_new_mods", enabled).commit()) { "Preference could not be saved" }
    }
}
