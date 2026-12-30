package com.sdvsync.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class CinderboxMaterialColorsTest {
    @Test fun blackTextOnDarkGreenIsRepairedWithoutChangingBackground() {
        val green = Color(0xFF274936)
        val broken = darkColorScheme(primaryContainer = green, onPrimaryContainer = Color.Black)
        val repaired = contrastSafeScheme(broken)
        assertEquals(green, repaired.primaryContainer)
        assertTrue(contrastRatio(repaired.onPrimaryContainer, green) >= 4.5f)
        assertEquals(Color.White, repaired.onPrimaryContainer)
    }

    @Test fun brightAccentUsesDarkTextRatherThanForcingWhite() {
        val green = Color(0xFF8CD9A8)
        val repaired = contrastSafeScheme(darkColorScheme(primary = green, onPrimary = Color.White))
        assertEquals(Color.Black, repaired.onPrimary)
        assertTrue(contrastRatio(repaired.onPrimary, green) >= 4.5f)
    }

    @Test fun listAndSingleBackgroundOverloadsAgree() {
        val preferred = Color.Black
        val background = Color(0xFF274936)
        assertEquals(readableColor(preferred, background), readableColor(preferred, listOf(background)))
        val backgrounds = listOf(background, Color(0xFF101915))
        val readable = readableColor(preferred, backgrounds)
        assertTrue(backgrounds.all { contrastRatio(readable, it) >= 4.5f })
    }

    @Test fun customColorsStayLegibleWithDifferentDarkPalettes() {
        for (tone in listOf(Color(0xFF8CD9A8), Color(0xFFB6CBFF), Color(0xFFFFB4A9))) {
            val scheme = contrastSafeScheme(CinderboxDarkTokens.colorScheme.copy(primary = tone))
            val palette = CinderboxPalette(scheme)
            assertEquals(tone, palette.Forest)
            for (bg in listOf(palette.Background, palette.Paper, palette.Paper2, palette.Paper3)) {
                for (fg in listOf(palette.Ink, palette.Muted, palette.Faint, palette.Forest, palette.Accent, palette.Warn, palette.Danger))
                    assertTrue("Foreground $fg on $bg", contrastRatio(fg, bg) >= 4.5f)
            }
            assertTrue(contrastRatio(palette.OnMint, palette.Mint) >= 4.5f)
        }
    }
}
