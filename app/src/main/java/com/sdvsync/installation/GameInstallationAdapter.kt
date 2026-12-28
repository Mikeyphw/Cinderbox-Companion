package com.sdvsync.installation

import android.content.Context
import com.sdvsync.local.InstallAssessment
import com.sdvsync.local.InstallationScanner
import com.sdvsync.mods.GameSessionObservation
import java.io.File

/** Roles describe storage, not proof of access or authority to modify it. */
enum class InstallationLocation { ROOT, GAME, MODS, SAVES, LOADER }

enum class InstallationCapability {
    INSPECT_GAME, MANAGE_MODS, SAVE_PROFILE_BINDINGS, STEAM_GAME_DEPLOYMENT,
    LOADER_SETUP, LAYOUT_MIGRATION
}

/**
 * A fixed installation backend. An adapter must never change its destination
 * while an operation, approval, journal or workspace model is alive.
 *
 * Capabilities denote implemented operations only. They do not grant Android
 * file access, bypass review, or prove a game is stopped or compatible.
 */
interface GameInstallationAdapter {
    val id: String
    val displayName: String
    val capabilities: Set<InstallationCapability>

    fun location(role: InstallationLocation): File?

    fun supports(capability: InstallationCapability): Boolean = capability in capabilities

    fun requireLocation(role: InstallationLocation, capability: InstallationCapability): File {
        check(supports(capability)) { "$displayName does not support ${capability.name.lowercase()}" }
        val path = checkNotNull(location(role)) { "$displayName has no ${role.name.lowercase()} directory" }
        check(path.isAbsolute && path.toPath().normalize() == path.toPath()) {
            "Installation directory is not an absolute normalized path"
        }
        return path
    }

    /** Exact backend-owned path, without treating aliases as a new destination. */
    fun ownsLocation(role: InstallationLocation, candidate: File): Boolean =
        location(role)?.let { expected ->
            candidate.isAbsolute && candidate.path == expected.path &&
                runCatching { candidate.canonicalFile == expected.canonicalFile }.getOrDefault(false)
        } ?: false

    /** Bounded read-only observation; never an integrity or write approval. */
    fun inspectGame(): InstallAssessment =
        InstallationScanner.game(requireLocation(InstallationLocation.GAME, InstallationCapability.INSPECT_GAME))

    /** Unknown is deliberately not evidence of a stopped game. */
    suspend fun observeGameSession(context: Context): GameSessionObservation = GameSessionObservation.UNKNOWN
}

/**
 * A user-selected directory for discovery only. No inferred Mods, Saves,
 * SMAPI, package identity, launch or write capability.
 */
class ExternalGameInstallationAdapter(private val directory: File) : GameInstallationAdapter {
    override val id = "external-game-inspection"
    override val displayName = "Other game folder"
    override val capabilities = setOf(InstallationCapability.INSPECT_GAME)
    override fun location(role: InstallationLocation): File? =
        if (role == InstallationLocation.GAME) directory else null

    override fun inspectGame(): InstallAssessment = InstallationScanner.game(directory)
}
