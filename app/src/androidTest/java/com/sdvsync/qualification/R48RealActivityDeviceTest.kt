package com.sdvsync.qualification

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.MainActivity
import com.sdvsync.ui.policy.Workspace
import com.sdvsync.ui.policy.WorkspaceTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * R48A: actual MainActivity and both Navigation Compose graphs on an isolated,
 * freshly provisioned GitHub emulator. No credentials, game files, mods, saves,
 * permission grants, root, live Steam session, update, install or publication.
 * This is NOT physical-device, TalkBack or real-game acceptance.
 */
@RunWith(AndroidJUnit4::class)
class R48RealActivityDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun workspace(workspace: Workspace) {
        rule.onNodeWithTag("cbwork01.switcher").performClick()
        rule.onNodeWithTag("cbwork01.workspace.${workspace.key}").performClick()
    }

    private fun tab(tab: WorkspaceTab) = rule.onNodeWithTag(tab.testTag)

    private fun select(tab: WorkspaceTab) {
        workspace(tab.workspace)
        tab(tab).performClick().assertIsSelected().assertIsDisplayed()
    }

    private fun overview() {
        rule.onNodeWithTag("cbwork01.switcher").performClick()
        rule.onNodeWithTag("cbwork01.global.overview").performClick()
        rule.onNodeWithText("Your valley, beautifully organized.").assertExists()
    }

    private fun enterOffline() {
        select(WorkspaceTab.LIBRARY)
        rule.onNodeWithText("Continue offline").assertDoesNotExist()
        overview()
    }

    /**
     * Fixed, non-user-content checkpoint values only. If a hosted test fails,
     * the collector permits only this bounded diagnostic instead of raw logs.
     */
    private fun checkpoint(test: String, phase: String) {
        require(test == "tabs" || test == "operations" || test == "navigation")
        require(phase.matches(Regex("[a-z0-9_]{1,48}")))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ctx.openFileOutput("r48-checkpoint-$test.txt", Context.MODE_PRIVATE).use {
            it.write(phase.toByteArray(Charsets.US_ASCII))
        }
    }

    private fun assertAnyScreenState(vararg choices: String) {
        rule.waitUntil(10_000) {
            choices.any { label ->
                rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    private fun screenshot(name: String) {
        // All captures are of real UI in a zero-account, isolated, hosted emulator.
        // Never use these helpers on user hardware or a restored/private test profile.
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        assertTrue(bitmap.width >= 320 && bitmap.height >= 480)
        ctx.openFileOutput("r48-real-$name-320dp-fs160.png", Context.MODE_PRIVATE).use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun realOfflineFiveTabNavigationAndPrivatePreviews() {
        checkpoint("tabs", "enter_offline")
        enterOffline()
        checkpoint("tabs", "home")
        assertEquals(15, WorkspaceTab.entries.size)
        rule.onNodeWithTag("cbwork08.shell.stacked").assertIsDisplayed()
        rule.onNodeWithTag("cbwork07.global.activity").assertIsDisplayed()
        rule.onNodeWithTag("cbwork01.global.downloads").assertIsDisplayed()
        screenshot("home")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val areas = listOf(
            Triple(WorkspaceTab.GAME_FILES, "Stardew Valley", "game"),
            Triple(WorkspaceTab.SAVES, "My saves", "saves"),
            Triple(WorkspaceTab.LIBRARY, "My Mods", "mods")
        )
        for ((dest, heading, imageName) in areas) {
            checkpoint("tabs", "select_$imageName")
            select(dest)
            checkpoint("tabs", "content_$imageName")
            when (dest) {
                WorkspaceTab.SAVES -> {
                    // A fresh offline emulator has no real saves. The guide is
                    // displayed ONLY when the save list is populated. Loading,
                    // empty and bounded error states are valid, not test failures.
                    rule.onNodeWithText("My saves").assertExists()
                    assertAnyScreenState(
                        heading, "Loading your saves",
                        ctx.getString(com.sdvsync.R.string.dashboard_no_saves),
                        "Saves could not be loaded"
                    )
                }
                WorkspaceTab.LIBRARY -> {
                    rule.onNodeWithTag("cbmod11.local.title").assertExists()
                    // As with Saves, the Mods guide exists only for a nonempty
                    // inventory. Test the real page's safe no-data states.
                    assertAnyScreenState(
                        heading, "Loading installed mods",
                        ctx.getString(com.sdvsync.R.string.mods_empty_title),
                        "Mods could not be loaded"
                    )
                }
                else -> rule.onNodeWithText(heading).assertExists()
            }
            checkpoint("tabs", "capture_$imageName")
            for (other in WorkspaceTab.entries.filter { it != dest }) {
                if (other.workspace == dest.workspace) tab(other).assertIsDisplayed()
                else tab(other).assertDoesNotExist()
            }
            screenshot(imageName)
        }
        checkpoint("tabs", "select_more")
        rule.onNodeWithTag("cbwork01.global.settings").performClick()
        rule.onNodeWithText("Connections, preferences and support.").assertExists()
        screenshot("more")
        checkpoint("tabs", "independent_discover")
        select(WorkspaceTab.LIBRARY)
        rule.onNodeWithTag("cinderbox.screen.mods").assertExists()
        rule.onNodeWithText("Nexus connection required").assertDoesNotExist()
        rule.onNodeWithTag("cinderbox.mods.search").assertDoesNotExist()
        rule.onNodeWithTag("cinderbox.mods.section.discover").performClick()
        rule.onNodeWithTag("cinderbox.screen.discover").assertExists()
        rule.onNodeWithTag("cinderbox.screen.mods").assertDoesNotExist()
        tab(WorkspaceTab.EXPLORE).assertIsSelected()
        tab(WorkspaceTab.SAVED).performClick().assertIsSelected()
        checkpoint("tabs", "remember_workspace_tabs")
        workspace(Workspace.LOCAL)
        tab(WorkspaceTab.LIBRARY).assertIsSelected()
        tab(WorkspaceTab.PROFILES).performClick().assertIsSelected()
        workspace(Workspace.DISCOVER)
        tab(WorkspaceTab.SAVED).assertIsSelected()
        workspace(Workspace.LOCAL)
        tab(WorkspaceTab.PROFILES).assertIsSelected()
        // The current workplace and tab are restored across activity recreation.
        checkpoint("tabs", "recreate")
        rule.activityRule.scenario.recreate()
        rule.waitForIdle()
        tab(WorkspaceTab.PROFILES).assertIsSelected()
        // Every declared workspace tab is a reachable destination, not a disabled label.
        checkpoint("tabs", "all_workspace_tabs")
        for (destination in WorkspaceTab.entries) {
            select(destination)
            for (other in WorkspaceTab.entries.filter { it.workspace != destination.workspace })
                tab(other).assertDoesNotExist()
        }
        checkpoint("tabs", "return_home")
        overview()
        checkpoint("tabs", "done")
    }

    @Test fun realHomeShortcutsAndNestedBackNavigation() {
        checkpoint("navigation", "enter_offline")
        enterOffline()
        checkpoint("navigation", "library")
        select(WorkspaceTab.LIBRARY)
        overview()
        checkpoint("navigation", "back_from_home")
        Espresso.pressBack()
        tab(WorkspaceTab.LIBRARY).assertIsSelected()
        checkpoint("navigation", "game")
        select(WorkspaceTab.GAME_FILES)
        // Switching via an overlay must not save Overview as part of the
        // Game files stack, and returning to a live start tab must not
        // accidentally restore that other workspace instead.
        overview()
        checkpoint("navigation", "switch_from_home")
        select(WorkspaceTab.LIBRARY)
        checkpoint("navigation", "restore_game")
        select(WorkspaceTab.GAME_FILES)
        rule.onNodeWithText("Stardew Valley").assertExists()
        checkpoint("navigation", "home_shortcut")
        overview()
        rule.onNodeWithText("Installation health").performScrollTo().performClick()
        checkpoint("navigation", "health")
        rule.onNodeWithText("Read-only checks. Detection is not cryptographic integrity verification.")
            .assertExists()
        checkpoint("navigation", "back_from_health")
        Espresso.pressBack()
        rule.onNodeWithText("Your valley, beautifully organized.").assertExists()
        checkpoint("navigation", "done")
    }

    @Test fun realPreLoginSettingsBackRequiresNoSteam() {
        // UX-00: local settings are accessible without Steam; back returns Home.
        enterOffline()
        rule.onNodeWithTag("cbwork01.global.settings").performClick()
        rule.onNodeWithText("Dark · default").performScrollTo().assertExists()
        overview()
        rule.onNodeWithText("Your valley, beautifully organized.").assertExists()
    }

    @Test fun realOperationCenterReadOnlyReturn() {
        checkpoint("operations", "enter_offline")
        enterOffline()
        checkpoint("operations", "open_center")
        rule.onNodeWithText("All activity").performScrollTo().performClick()
        checkpoint("operations", "expect_title")
        assertAnyScreenState("Activity across all workspaces")
        checkpoint("operations", "expect_no_auto_retry")
        assertAnyScreenState(
            "Read-only status. No automatic retries, installation or recovery."
        )
        checkpoint("operations", "press_back")
        Espresso.pressBack()
        // The operation center belongs to the parent NavHost. Restoration of
        // the nested MainScreen can span an animated navigation transition.
        checkpoint("operations", "expect_home")
        assertAnyScreenState("Your valley, beautifully organized.")
        checkpoint("operations", "expect_home_tab")
        rule.onNodeWithText("Your valley, beautifully organized.").assertExists()
        // The global shortcut must work independently of the legacy Home card.
        rule.onNodeWithTag("cbwork07.global.activity").performClick()
        rule.onNodeWithTag("cinderbox.screen.operation-center").assertExists()
        assertAnyScreenState("Mod transfers")
        rule.onNodeWithText("Open downloads").performScrollTo().performClick()
        rule.onNodeWithTag("cinderbox.screen.download-queue-v2").assertExists()
        rule.onNodeWithText("Open operation center").performScrollTo().performClick()
        rule.onNodeWithTag("cinderbox.screen.operation-center").assertExists()
        // Queue -> Activity reuses the immediately preceding Activity instance.
        Espresso.pressBack()
        assertAnyScreenState("Your valley, beautifully organized.")
        checkpoint("operations", "done")
    }
}
