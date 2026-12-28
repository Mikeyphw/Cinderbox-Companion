package com.sdvsync.fileaccess

import android.content.Context
import com.sdvsync.BuildConfig
import com.sdvsync.saves.SaveFileManager
import android.os.Build
import android.os.Environment
import androidx.core.content.edit
import com.sdvsync.logging.AppLogger

class FileAccessDetector(private val context: Context) {

    companion object {
        private const val TAG = "FileAccessDetector"
        private const val PREF_NAME = "file_access"
        private const val KEY_PREFERRED = "preferred_strategy"
        private const val KEY_CINDERBOX_MODE = "cinderbox_mode"
        private const val KEY_SETUP_COMPLETED = "setup_completed"
        private const val KEY_SETUP_TYPE = "setup_type"
        private const val KEY_LAYOUT_DONT_ASK = "cinderbox_layout_dont_ask"
    }

    /** Auto-detection never asks for superuser privileges. */
    fun isRootExplicitlyEnabled(): Boolean = !BuildConfig.CBNX_LAB && getPreferredStrategy().equals("root", ignoreCase = true)

    /** Default order prioritizes the user-granted SAF tree over global/privileged access. */
    fun detectBestStrategy(): FileAccessStrategy {
        if (BuildConfig.CBNX_LAB) return ManualFileAccess()
        SAFFileAccess.createInstance(context)?.takeIf { safMatchesActiveInstallation(it) }?.let {
            AppLogger.d(TAG, "detectBestStrategy: selected ${it.name}")
            return it
        }
        if (isAllFilesUsable()) {
            AppLogger.d(TAG, "detectBestStrategy: selected All Files")
            return AllFilesAccess()
        }
        if (ShizukuFileAccess.isAvailable()) {
            AppLogger.d(TAG, "detectBestStrategy: selected Shizuku")
            return ShizukuFileAccess()
        }
        // No root probe or request in automatic mode.
        AppLogger.d(TAG, "detectBestStrategy: falling back to Manual")
        return ManualFileAccess()
    }

    /**
     * Resolve strategy: use user preference if set and available, else auto-detect.
     */
    fun resolveStrategy(): FileAccessStrategy {
        if (BuildConfig.CBNX_LAB) return ManualFileAccess()
        val preferred = getPreferredStrategy() ?: return detectBestStrategy()
        // A staging tree is only used when explicitly chosen. Never remap a Cinderbox
        // save operation to an unrelated live installation's persisted SAF tree.
        if (preferred.equals("saf", true) || preferred.equals("saf (staging)", true)) {
            val saf = SAFFileAccess.createInstance(context)
            if (saf != null && (safMatchesActiveInstallation(saf) || saf.basePath == SAFFileAccess.STAGING_BASE_PATH)) return saf
            return detectBestStrategy()
        }
        val available = availableMethods()
        if (available.any { it.equals(preferred, ignoreCase = true) }) {
            AppLogger.d(TAG, "resolveStrategy: using preferred '$preferred'")
            return getStrategy(preferred)
        }
        AppLogger.d(TAG, "resolveStrategy: preferred '$preferred' not available, auto-detecting")
        return detectBestStrategy()
    }

    private fun safMatchesActiveInstallation(saf: SAFFileAccess): Boolean =
        SafSaveTreePolicy.usableAutomatically(when (saf.basePath) {
            SaveFileManager.CINDERBOX_SAVE_PATH -> SafSaveTreePolicy.Destination.CINDERBOX
            SaveFileManager.SDV_SAVE_PATH -> SafSaveTreePolicy.Destination.OFFICIAL
            else -> SafSaveTreePolicy.Destination.STAGING
        }, isCinderboxMode())

    /**
     * Get a specific strategy by name.
     */
    fun getStrategy(name: String): FileAccessStrategy = if (BuildConfig.CBNX_LAB) ManualFileAccess() else when (name.lowercase()) {
        "root" -> if (isRootExplicitlyEnabled() && RootFileAccess.isAvailable()) {
            RootFileAccess()
        } else {
            detectBestStrategy()
        }
        "shizuku" -> ShizukuFileAccess()
        "all files" -> AllFilesAccess()
        "saf", "saf (staging)" -> SAFFileAccess.createInstance(context)
            ?.takeIf { safMatchesActiveInstallation(it) || it.basePath == SAFFileAccess.STAGING_BASE_PATH }
            ?: detectBestStrategy()
        "manual" -> ManualFileAccess()
        else -> detectBestStrategy()
    }

    /**
     * Check which access methods are currently available.
     */
    fun availableMethods(): List<String> {
        if (BuildConfig.CBNX_LAB) return listOf("Manual")
        val methods = mutableListOf<String>()
        if (SAFFileAccess.isAvailable(context)) methods.add("SAF")
        if (isAllFilesUsable()) methods.add("All Files")
        if (ShizukuFileAccess.isAvailable()) methods.add("Shizuku")
        if (isRootExplicitlyEnabled() && RootFileAccess.isAvailable()) methods.add("Root")
        methods.add("Manual") // Always available as fallback
        return methods
    }

    fun getPreferredStrategy(): String? = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .getString(KEY_PREFERRED, null)

    fun setPreferredStrategy(name: String?) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit {
                if (name == null) {
                    remove(KEY_PREFERRED)
                } else {
                    putString(KEY_PREFERRED, name)
                }
            }
    }

    fun isCinderboxMode(): Boolean = if (BuildConfig.CBNX_LAB) true else context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_CINDERBOX_MODE, true)

    fun setCinderboxMode(enabled: Boolean) {
        if (BuildConfig.CBNX_LAB) {
            check(enabled) { "LAB_CINDERBOX_MODE_CANNOT_BE_DISABLED" }
            return
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_CINDERBOX_MODE, enabled) }
    }

    // AllFilesAccess.isAvailable() probes the official SDV dir, which Android 14+ blocks.
    fun isAllFilesUsable(): Boolean = !BuildConfig.CBNX_LAB && (AllFilesAccess.isAvailable() ||
        (isCinderboxMode() && AllFilesAccess.isPermissionGranted()))

    fun hasObservedAllFilesAccess(): Boolean {
        if (!isAllFilesUsable()) return false
        val path = if (isCinderboxMode()) SaveFileManager.CINDERBOX_SAVE_PATH else SaveFileManager.SDV_SAVE_PATH
        val folder = java.io.File(path)
        return folder.isDirectory && folder.canRead() && folder.list() != null
    }

    fun isCinderboxMigrationDontAsk(): Boolean = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_LAYOUT_DONT_ASK, false)

    fun setCinderboxMigrationDontAsk(dontAsk: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_LAYOUT_DONT_ASK, dontAsk) }
    }

    fun isSetupCompleted(): Boolean = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_SETUP_COMPLETED, false)

    fun setSetupCompleted(type: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit {
                putBoolean(KEY_SETUP_COMPLETED, true)
                    .putString(KEY_SETUP_TYPE, type)
            }
    }

    fun getSetupType(): String? = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        .getString(KEY_SETUP_TYPE, null)

    fun clearSetupChoice() {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit {
                remove(KEY_SETUP_COMPLETED)
                    .remove(KEY_SETUP_TYPE)
            }
    }

    /**
     * Whether the current configuration needs MANAGE_EXTERNAL_STORAGE but doesn't have it.
     * Cinderbox path (/storage/emulated/0/StardewValley/desktop/Saves) is external storage
     * and requires this permission on Android 11+.
     */
    fun needsStoragePermission(cinderboxMode: Boolean = isCinderboxMode()): Boolean {
        if (BuildConfig.CBNX_LAB) return false
        if (Build.VERSION.SDK_INT < 30) return false
        if (!cinderboxMode) return false
        if (Environment.isExternalStorageManager()) return false
        val strategy = resolveStrategy()
        if (strategy is RootFileAccess || strategy is ShizukuFileAccess ||
            (strategy is SAFFileAccess && safMatchesActiveInstallation(strategy))) return false
        return true
    }
}
