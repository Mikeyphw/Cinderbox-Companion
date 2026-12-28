package com.sdvsync.cinderbox

import android.content.Context
import com.sdvsync.BuildConfig
import com.sdvsync.installation.GameInstallationAdapter
import com.sdvsync.installation.InstallationCapability
import com.sdvsync.installation.InstallationLocation
import com.sdvsync.mods.GameSessionObservation
import com.sdvsync.mods.OrganizationGameProbe
import java.io.File

/**
 * The existing supported writable backend. Resolve paths through the existing
 * lab boundary, not through a user-supplied install directory or preference.
 */
object CinderboxInstallationAdapter : GameInstallationAdapter {
    override val id = "cinderbox"
    override val displayName = "Cinderbox"
    const val PACKAGE_NAME = "com.game.cinderbox"
    override val capabilities = setOf(
        InstallationCapability.INSPECT_GAME,
        InstallationCapability.MANAGE_MODS,
        InstallationCapability.SAVE_PROFILE_BINDINGS,
        InstallationCapability.STEAM_GAME_DEPLOYMENT,
        InstallationCapability.LOADER_SETUP,
        InstallationCapability.LAYOUT_MIGRATION
    )

    override fun location(role: InstallationLocation): File = File(when (role) {
        InstallationLocation.ROOT -> CinderboxPaths.ROOT_DIR
        InstallationLocation.GAME -> CinderboxPaths.GAME_FILES_DIR
        InstallationLocation.MODS -> CinderboxPaths.MODS_DIR
        InstallationLocation.SAVES -> CinderboxPaths.SAVES_DIR
        InstallationLocation.LOADER -> CinderboxPaths.SMAPI_DIR
    })

    override suspend fun observeGameSession(context: Context): GameSessionObservation =
        if (BuildConfig.CBNX_LAB) GameSessionObservation.UNKNOWN else OrganizationGameProbe.observe(context)

    fun isLayoutConfigured(): Boolean = CinderboxPaths.isInstalled()

    /** Package visibility failure is distinct from known absence. */
    data class PackageObservation(val version: String?, val visibilityKnown: Boolean) {
        val installed: Boolean get() = version != null
    }

    @Suppress("DEPRECATION")
    fun observePackage(context: Context): PackageObservation = if (BuildConfig.CBNX_LAB) {
        // Lab fixtures intentionally do not inspect the real game app.
        PackageObservation(null, false)
    } else try {
        PackageObservation(context.packageManager.getPackageInfo(PACKAGE_NAME, 0).versionName ?: "installed", true)
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        PackageObservation(null, true)
    } catch (_: SecurityException) {
        PackageObservation(null, false)
    }
}
