package com.sdvsync.installation

import com.sdvsync.BuildConfig
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.cinderbox.CinderboxPaths
import com.sdvsync.local.CinderboxDownloadDestination
import com.sdvsync.local.InstallHealth
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** No real game directory, Steam request or permission check is used. */
class GameInstallationAdapterTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun cinderboxKeepsExactlyExistingRolePaths() {
        assumeFalse(BuildConfig.CBNX_LAB)
        val adapter = CinderboxInstallationAdapter
        assertEquals("cinderbox", adapter.id)
        assertEquals(File(CinderboxPaths.ROOT_DIR), adapter.location(InstallationLocation.ROOT))
        assertEquals(File(CinderboxPaths.GAME_FILES_DIR),
            adapter.requireLocation(InstallationLocation.GAME, InstallationCapability.STEAM_GAME_DEPLOYMENT))
        assertEquals(File(CinderboxPaths.MODS_DIR),
            adapter.requireLocation(InstallationLocation.MODS, InstallationCapability.MANAGE_MODS))
        assertEquals(File(CinderboxPaths.SAVES_DIR),
            adapter.requireLocation(InstallationLocation.SAVES, InstallationCapability.SAVE_PROFILE_BINDINGS))
        assertEquals(File(CinderboxPaths.SMAPI_DIR),
            adapter.requireLocation(InstallationLocation.LOADER, InstallationCapability.LOADER_SETUP))
        assertTrue(CinderboxDownloadDestination.isExactDestination(CinderboxPaths.GAME_FILES_DIR))
        assertFalse(CinderboxDownloadDestination.isExactDestination(temporary.root.path))
    }

    @Test fun externalGameIsReadOnlyEvenWhenStructurallyValid() {
        val game = temporary.newFolder("game")
        for (name in listOf("Stardew Valley.dll", "StardewValley.GameData.dll",
            "BmFont.dll", "xTile.dll", "Lidgren.Network.dll")) File(game, name).writeText("fixture")
        File(game, "Content").apply { mkdir() }.resolve("fixture.xnb").writeText("fixture")
        val before = game.walkTopDown().filter { it.isFile }.associate { it.relativeTo(game).path to it.readText() }
        val adapter = ExternalGameInstallationAdapter(game)
        assertEquals(setOf(InstallationCapability.INSPECT_GAME), adapter.capabilities)
        assertEquals(InstallHealth.STRUCTURALLY_VALID, adapter.inspectGame().health)
        assertFalse(adapter.inspectGame().usable)
        assertNull(adapter.location(InstallationLocation.MODS))
        assertNull(adapter.location(InstallationLocation.SAVES))
        assertNull(adapter.location(InstallationLocation.LOADER))
        for (capability in InstallationCapability.entries.filter { it != InstallationCapability.INSPECT_GAME }) {
            assertTrue(runCatching {
                adapter.requireLocation(InstallationLocation.GAME, capability)
            }.isFailure)
        }
        assertEquals(before, game.walkTopDown().filter { it.isFile }.associate { it.relativeTo(game).path to it.readText() })
    }

    @Test fun unsafeOrRelativeExternalPathNeverBecomesUsable() {
        assertEquals(InstallHealth.INACCESSIBLE,
            ExternalGameInstallationAdapter(File("relative-game")).inspectGame().health)
        val actual = temporary.newFolder("actual")
        val link = File(temporary.root, "linked-game")
        Files.createSymbolicLink(link.toPath(), actual.toPath())
        val adapter = ExternalGameInstallationAdapter(link)
        assertEquals(InstallHealth.INACCESSIBLE, adapter.inspectGame().health)
        assertFalse(adapter.inspectGame().usable)
        if (!BuildConfig.CBNX_LAB) assertFalse(CinderboxDownloadDestination.isExactDestination(link.path))
    }

    @Test fun destinationIdentityDoesNotAcceptAlternateDirectory() {
        val adapter = ExternalGameInstallationAdapter(temporary.newFolder("one"))
        assertTrue(adapter.ownsLocation(InstallationLocation.GAME,
            checkNotNull(adapter.location(InstallationLocation.GAME))))
        assertFalse(adapter.ownsLocation(InstallationLocation.GAME, temporary.newFolder("two")))
        assertFalse(adapter.ownsLocation(InstallationLocation.MODS, temporary.root))
    }
}
