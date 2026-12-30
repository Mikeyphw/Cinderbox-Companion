package com.sdvsync.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.ui.viewmodels.ModManagerState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalModInlineRowDeviceTest {
    @get:Rule val rule = createComposeRule()

    private val mod = InstalledMod(ModManifest("Fixture Mod", "Author", "1.0", "Test.Fixture",
        "Inline description", minimumApiVersion = "999.0", dependencies = listOf(ModDependency("SMAPI", "999.0"))),
        "Fixture", "/mods/Fixture", true, hasConfig = true)

    @Test fun rowExpandsAndCollapsesWithoutAnyActionAndLoaderIsNotARequirement() {
        var advanced = 0
        var writes = 0
        rule.setContent { MaterialTheme {
            var open by remember { mutableStateOf(false) }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LocalModInlineRow(mod, localModRowPresentation(mod, ModManagerState(installedMods = listOf(mod), folderScope = "test"), false, null, open, false, true), emptyList(),
                    null, false, open, false, { open = !open }, {}, { writes++ }, {}, {},
                    { writes++ }, { writes++ }, { advanced++ })
            }
        } }
        rule.onNodeWithContentDescription("Has requirements").assertDoesNotExist()
        rule.onNodeWithTag("cbfinal10.r1.mod.details").assertDoesNotExist()
        rule.onNodeWithTag("cbfinal10.r1.mod.expand").performClick()
        rule.onNodeWithText("Inline description").assertExists()
        rule.onNodeWithText("Configuration file present").assertExists()
        rule.onNodeWithTag("cbfinal10.r1.mod.expand").performClick()
        rule.onNodeWithTag("cbfinal10.r1.mod.details").assertDoesNotExist()
        assertEquals(0, advanced)
        assertEquals(0, writes)
    }

    @Test fun duplicateRowsHaveReadOnlyDetails() {
        rule.setContent { MaterialTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LocalModInlineRow(mod, localModRowPresentation(mod, ModManagerState(installedMods = listOf(mod), folderScope = "test"), true, null, true, false, true), emptyList(),
                    null, true, true, false, {}, {}, {}, {}, {}, {}, {}, {})
            }
        } }
        rule.onNodeWithTag("cbfinal10.r1.mod.details").assertExists()
        rule.onNodeWithTag("cbfinal08.mod.toggle").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Back up mod").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Remove mod").assertIsNotEnabled()
    }

    @Test fun longPressSelectsWithoutExpandingOrToggling() {
        var selections = 0
        var expansions = 0
        var toggles = 0
        rule.setContent { MaterialTheme {
            LocalModInlineRow(mod, localModRowPresentation(mod, ModManagerState(installedMods = listOf(mod), folderScope = "test"), false, null, false, false, true), emptyList(),
                null, false, false, false, { expansions++ }, {}, { toggles++ }, {}, {},
                {}, {}, {}, onLongSelect = { selections++ })
        } }
        rule.onNodeWithTag("cbfinal10.r1.mod.expand").performTouchInput { longClick() }
        assertEquals(1, selections)
        assertEquals(0, expansions)
        assertEquals(0, toggles)
    }

    @Test fun selectionTapKeepsExpandedDetailsAndDoesNotToggleMembership() {
        var selections = 0
        var writes = 0
        rule.setContent { MaterialTheme {
            val state = ModManagerState(installedMods = listOf(mod), folderScope = "test", selectionMode = true)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LocalModInlineRow(mod, localModRowPresentation(mod, state, false, null, true, false, true),
                    emptyList(), null, false, true, false, { writes++ }, { selections++ }, { writes++ }, {}, {}, {}, {}, {})
            }
        } }
        rule.onNodeWithTag("cbfinal10.r1.mod.expand").performClick()
        rule.onNodeWithTag("cbfinal10.r1.mod.details").assertExists()
        rule.onNodeWithTag("cbfinal08.mod.toggle").assertDoesNotExist()
        assertEquals(1, selections)
        assertEquals(0, writes)
    }

    @Test fun holdingIconShowsLabelWithoutInvokingAction() {
        var calls = 0
        rule.setContent { MaterialTheme {
            InlineAction(androidx.compose.material.icons.Icons.Outlined.Info, "Fixture action", true, { calls++ })
        } }
        rule.onNodeWithContentDescription("Fixture action").performTouchInput { longClick() }
        rule.onNodeWithText("Fixture action").assertExists()
        assertEquals(0, calls)
    }
}
