package com.sdvsync.qualification

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.MainActivity
import com.sdvsync.ui.policy.PrimaryDestination
import com.sdvsync.ui.policy.PrimaryNavigationPolicy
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

    private fun primary(destination: PrimaryDestination) = rule.onNodeWithTag(destination.testTag)
    private fun tab(tab: WorkspaceTab) = rule.onNodeWithTag(tab.testTag)

    private fun awaitRoute(route: String) {
        // Selected bottom tab identifies the owner, not the exact tool/root.
        // Wait for the actual route to compose before acting on the next menu.
        val tag = "cbfinal.route.$route"
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag(tag).assertExists()
    }

    private fun selectPrimary(destination: PrimaryDestination) {
        primary(destination).performClick()
        awaitRoute(destination.route)
        primary(destination).assertIsSelected().assertIsDisplayed()
    }

    private fun select(tab: WorkspaceTab) {
        val owner = checkNotNull(PrimaryNavigationPolicy.owner(tab.route))
        selectPrimary(owner)
        if (tab.route != owner.route) {
            rule.onNodeWithTag("cbfinal.tools").performClick()
            tab(tab).performScrollTo().performClick()
            awaitRoute(tab.route)
            primary(owner).assertIsSelected()
            // The selected tool is reported in the menu, not as an extra bottom tab.
            rule.onNodeWithTag("cbfinal.tools").performClick()
            tab(tab).performScrollTo().assertIsDisplayed().assertIsSelected()
            Espresso.pressBack()
            rule.onNodeWithTag("cbfinal.tools.menu").assertDoesNotExist()
        }
    }

    private fun assertFivePrimaryTabs() {
        assertEquals(5, PrimaryDestination.entries.size)
        PrimaryDestination.entries.forEach { primary(it).assertIsDisplayed() }
    }

    private fun overview() {
        rule.onNodeWithTag("cbfinal.tools").performClick()
        rule.onNodeWithTag("cbwork01.global.overview").performScrollTo().performClick()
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
        require(test in setOf("tabs", "operations", "navigation", "settings"))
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
        assertFivePrimaryTabs()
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
            assertFivePrimaryTabs()
            PrimaryNavigationPolicy.tools(checkNotNull(PrimaryNavigationPolicy.owner(dest.route)))
                .forEach { tab(it).assertDoesNotExist() }
            screenshot(imageName)
        }
        checkpoint("tabs", "select_more")
        rule.onNodeWithTag("cbwork01.global.settings").performClick()
        checkpoint("tabs", "content_more")
        rule.onNodeWithTag("cinderbox.screen.more").assertIsDisplayed()
        rule.onNodeWithText("Settings").assertExists()
        rule.onNodeWithTag("cinderbox.more.steam-action").assertIsDisplayed()
        checkpoint("tabs", "capture_more")
        screenshot("more")
        checkpoint("tabs", "independent_discover")
        select(WorkspaceTab.LIBRARY)
        rule.onNodeWithTag("cinderbox.screen.mods").assertExists()
        rule.onNodeWithText("Nexus connection required").assertDoesNotExist()
        rule.onNodeWithTag("cinderbox.mods.search").assertDoesNotExist()
        checkpoint("tabs", "discover_shortcut")
        rule.onNodeWithTag("cinderbox.mods.section.discover").performScrollTo().assertIsDisplayed()
            .assert(hasContentDescription("Discover")).performClick()
        checkpoint("tabs", "discover_destination")
        rule.onNodeWithTag("cinderbox.screen.discover").assertExists()
        rule.onNodeWithTag("cinderbox.screen.mods").assertDoesNotExist()
        tab(WorkspaceTab.EXPLORE).assertIsSelected()
        select(WorkspaceTab.SAVED)
        checkpoint("tabs", "primary_roots")
        checkpoint("tabs", "primary_mods_from_saved")
        selectPrimary(PrimaryDestination.MODS)
        rule.onNodeWithTag("cinderbox.screen.mods").assertExists()
        tab(WorkspaceTab.LIBRARY).assertIsSelected()
        checkpoint("tabs", "primary_profiles_from_mods")
        select(WorkspaceTab.PROFILES)
        checkpoint("tabs", "primary_discover_from_profiles")
        selectPrimary(PrimaryDestination.DISCOVER)
        rule.onNodeWithTag("cinderbox.screen.discover").assertExists()
        tab(WorkspaceTab.EXPLORE).assertIsSelected()
        // Primary taps intentionally open their root, rather than the previous contextual page.
        checkpoint("tabs", "primary_mods_from_discover")
        selectPrimary(PrimaryDestination.MODS)
        rule.onNodeWithTag("cinderbox.screen.mods").assertExists()
        tab(WorkspaceTab.LIBRARY).assertIsSelected()
        checkpoint("tabs", "primary_profiles_final")
        select(WorkspaceTab.PROFILES)
        checkpoint("tabs", "recreate")
        rule.activityRule.scenario.recreate()
        rule.waitForIdle()
        primary(PrimaryDestination.MODS).assertIsSelected()
        rule.onNodeWithTag("cbfinal.tools").performClick()
        tab(WorkspaceTab.PROFILES).performScrollTo().assertIsDisplayed().assertIsSelected()
        Espresso.pressBack()
        // Every declared route is reachable from its owner. All five roots remain visible.
        checkpoint("tabs", "all_workspace_tabs")
        for (destination in WorkspaceTab.entries) {
            checkpoint("tabs", "route_" + destination.name.lowercase(java.util.Locale.ROOT))
            select(destination)
            assertFivePrimaryTabs()
        }
        checkpoint("tabs", "console")
        primary(PrimaryDestination.CONSOLE).performClick().assertIsSelected()
        rule.onNodeWithTag("cbfinal.console.screen").assertExists()
        rule.onNodeWithText("Select SMAPI log file").assertExists()
        assertFivePrimaryTabs()
        primary(PrimaryDestination.GAME).performClick().assertIsSelected()
        rule.onNodeWithText("Stardew Valley").assertExists()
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
        checkpoint("settings", "enter_offline")
        enterOffline()
        checkpoint("settings", "open_settings")
        rule.onNodeWithTag("cbwork01.global.settings").performClick()
        rule.onNodeWithTag("cinderbox.screen.more").assertIsDisplayed()
        rule.onNodeWithText("Not connected · Local mode").assertExists()
        checkpoint("settings", "open_app_preferences")
        rule.onNodeWithTag("cinderbox.more.notifications").performScrollTo().performClick()
        rule.onNodeWithText("App preferences").assertIsDisplayed()
        rule.onNodeWithText(if (android.os.Build.VERSION.SDK_INT >= 31) "Material You · dark" else "Dark · default").performScrollTo().assertIsDisplayed()
        checkpoint("settings", "back_to_settings")
        Espresso.pressBack()
        rule.onNodeWithTag("cinderbox.more.notifications").assertExists()
        checkpoint("settings", "back_to_overview")
        Espresso.pressBack()
        assertAnyScreenState("Your valley, beautifully organized.")
        assertFivePrimaryTabs()
        checkpoint("settings", "done")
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
        checkpoint("operations", "global_activity")
        rule.onNodeWithTag("cbwork07.global.activity").performClick()
        rule.onNodeWithTag("cinderbox.screen.operation-center").assertExists()
        assertAnyScreenState("Mod transfers")
        checkpoint("operations", "open_download_queue")
        rule.onNodeWithText("Open downloads").performScrollTo().performClick()
        rule.onNodeWithTag("cinderbox.screen.download-queue-v2").assertExists()
        checkpoint("operations", "open_download_options")
        rule.onNodeWithTag("cbfinal09.downloads.options").assertIsDisplayed().performClick()
        checkpoint("operations", "reuse_operation_center")
        rule.onNodeWithTag("cbfinal09.downloads.operations").assertIsDisplayed().performClick()
        rule.onNodeWithTag("cinderbox.screen.operation-center").assertExists()
        // Queue -> Activity reuses the immediately preceding Activity instance.
        checkpoint("operations", "back_from_reused_center")
        Espresso.pressBack()
        assertAnyScreenState("Your valley, beautifully organized.")
        checkpoint("operations", "done")
    }
}
