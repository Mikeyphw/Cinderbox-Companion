package com.sdvsync.local

import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.installation.InstallationCapability
import com.sdvsync.installation.InstallationLocation
import java.io.File

/**
 * R43: one production game destination. This is a filesystem guard, not an Android
 * permission grant or authority to replace an existing Cinderbox installation.
 *
 * All reads in [inspect] are non-mutating. The separate explicit start operation
 * checks writable storage after the destination and ownership gates have passed.
 */
object CinderboxDownloadDestination {
    enum class Code {
        READY_NEW_INSTALL,
        WRONG_DESTINATION,
        UNSAFE_PATH,
        CINDERBOX_NOT_CONFIGURED,
        DESKTOP_NOT_CONFIGURED,
        STORAGE_INACCESSIBLE,
        EMPTY_GAME_DIRECTORY_PRESENT,
        EXISTING_GAME_PROTECTED
    }

    data class Assessment(val code: Code, val explanation: String) {
        val canStartNewDownload: Boolean get() = code == Code.READY_NEW_INSTALL
    }

    val destination: File get() = CinderboxInstallationAdapter.requireLocation(
        InstallationLocation.GAME, InstallationCapability.STEAM_GAME_DEPLOYMENT)

    fun isExactDestination(path: String): Boolean = path == destination.path

    fun inspect(selected: File): Assessment = inspectForLayout(
        selected,
        CinderboxInstallationAdapter.location(InstallationLocation.ROOT),
        checkNotNull(destination.parentFile),
        destination
    )

    /** Isolated fixture seam: production always uses [inspect] with fixed paths. */
    internal fun inspectForLayout(
        selected: File, root: File, desktop: File, gameFiles: File
    ): Assessment {
        if (!selected.isAbsolute || selected.path != gameFiles.absolutePath) {
            return Assessment(Code.WRONG_DESTINATION,
                "Downloads can only be installed in Cinderbox's GameFiles folder.")
        }
        if (!PlatformStoragePaths.inspect(selected).safe) {
            return Assessment(Code.UNSAFE_PATH,
                "Cinderbox's game path contains an unsafe or unavailable storage link.")
        }
        // Missing and inaccessible must not be conflated: Android may conceal a
        // directory even when the permission flag is present.
        when (LocalFolderReadPolicy.state(root)) {
            LocalFolderState.MISSING -> return Assessment(Code.CINDERBOX_NOT_CONFIGURED,
                "Cinderbox's storage folder was not found. Open Cinderbox to set it up first.")
            LocalFolderState.READABLE -> Unit
            else -> return Assessment(Code.STORAGE_INACCESSIBLE,
                "Cinderbox's storage folder cannot be inspected. Check Android file access.")
        }
        when (LocalFolderReadPolicy.state(desktop)) {
            LocalFolderState.MISSING -> return Assessment(Code.DESKTOP_NOT_CONFIGURED,
                "Cinderbox's desktop folder was not found. Open Cinderbox before downloading.")
            LocalFolderState.READABLE -> Unit
            else -> return Assessment(Code.STORAGE_INACCESSIBLE,
                "Cinderbox's desktop folder cannot be inspected. Check Android file access.")
        }
        if (!desktop.canWrite()) return Assessment(Code.STORAGE_INACCESSIBLE,
            "Cinderbox's storage isn't accessible for writing. Check Android file access.")
        when (LocalFolderReadPolicy.state(selected)) {
            LocalFolderState.MISSING -> return Assessment(Code.READY_NEW_INSTALL,
                "Game files will be installed in Cinderbox. Write access will be checked when you start.")
            LocalFolderState.READABLE -> Unit
            LocalFolderState.UNSAFE -> return Assessment(Code.STORAGE_INACCESSIBLE,
                "Cinderbox's GameFiles path is unsafe. No game files were changed.")
            LocalFolderState.UNAVAILABLE -> return Assessment(Code.STORAGE_INACCESSIBLE,
                "Cinderbox's GameFiles folder cannot be accessed. No game files were changed.")
        }
        return when (M23InstallationDiscovery.game(selected).status) {
            M23InstallationDiscovery.Status.MISSING -> Assessment(
                Code.EMPTY_GAME_DIRECTORY_PRESENT,
                "GameFiles already exists. To protect existing data, automatic replacement is blocked."
            )
            M23InstallationDiscovery.Status.INACCESSIBLE -> Assessment(
                Code.STORAGE_INACCESSIBLE,
                "Cinderbox's GameFiles folder cannot be inspected. Check file access."
            )
            M23InstallationDiscovery.Status.UNSAFE_LINK -> Assessment(
                Code.UNSAFE_PATH,
                "Cinderbox's GameFiles folder contains unsafe links. No files were changed."
            )
            else -> Assessment(
                Code.EXISTING_GAME_PROTECTED,
                "An existing Cinderbox game was found. Updating it requires a safe rollback transaction, which is not enabled yet."
            )
        }
    }

    /** Explicit, temporary write probe. A privileged read is not a write grant.
     * Never probe an ancestor when the actual destination is ambiguous. */
    fun checkDirectWriteAccess(): StorageCheck {
        val target = destination
        val parent = requireNotNull(target.parentFile)
        val assessment = inspect(target)
        if (assessment.code !in setOf(Code.READY_NEW_INSTALL, Code.EMPTY_GAME_DIRECTORY_PRESENT,
                Code.EXISTING_GAME_PROTECTED)) return StorageCheck(false, assessment.explanation)
        return when (LocalFolderReadPolicy.state(target)) {
            LocalFolderState.READABLE -> StoragePreflight.check(target)
            LocalFolderState.MISSING -> if (LocalFolderReadPolicy.state(parent) == LocalFolderState.READABLE)
                StoragePreflight.check(parent) else StorageCheck(false, "GameFiles parent cannot be inspected")
            else -> StorageCheck(false, "GameFiles access cannot be verified safely")
        }
    }

    /**
     * The sole exception to an absent target is finalizing our own M24 promotion,
     * which must be proven by the private checkpoint and token in the caller.
     * This boolean is not an authority by itself; the manager/service must also
     * execute GameDownloadRecovery.requireMatching and isPromotedStage.
     */
    fun requireWritableForInstall(selected: File, ownedPromotedRecovery: Boolean = false) {
        val assessment = inspect(selected)
        check(assessment.canStartNewDownload ||
            (ownedPromotedRecovery && assessment.code == Code.EXISTING_GAME_PROTECTED)) {
            assessment.explanation
        }
        StoragePreflight.requireWritable(selected)
    }
}
