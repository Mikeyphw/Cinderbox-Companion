package com.sdvsync.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** WCAG contrast for opaque foreground/background pairs. */
internal fun contrastRatio(foreground: Color, background: Color): Float {
    val a = foreground.luminance()
    val b = background.luminance()
    return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
}

/** Preserve the system tone when readable; choose the strongest neutral otherwise. */
// Compose Color is a Kotlin value class and cannot be used as a vararg.
internal fun readableColor(preferred: Color, background: Color): Color =
    readableColor(preferred, listOf(background))

internal fun readableColor(preferred: Color, backgrounds: List<Color>): Color {
    require(backgrounds.isNotEmpty())
    fun worst(color: Color) = backgrounds.minOf { contrastRatio(color, it) }
    return if (worst(preferred) >= 4.5f) preferred
    else listOf(Color.White, Color.Black).maxByOrNull { worst(it) }!!
}

internal fun contrastSafeScheme(scheme: ColorScheme): ColorScheme = with(scheme) {
    val surfaces = listOf(background, surface, surfaceVariant, surfaceContainerLowest,
        surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)
    copy(
        onBackground = readableColor(onBackground, background),
        onSurface = readableColor(onSurface, surfaces),
        onSurfaceVariant = readableColor(onSurfaceVariant, surfaces),
        onPrimary = readableColor(onPrimary, primary),
        onPrimaryContainer = readableColor(onPrimaryContainer, primaryContainer),
        onSecondary = readableColor(onSecondary, secondary),
        onSecondaryContainer = readableColor(onSecondaryContainer, secondaryContainer),
        onTertiary = readableColor(onTertiary, tertiary),
        onTertiaryContainer = readableColor(onTertiaryContainer, tertiaryContainer),
        onError = readableColor(onError, error),
        onErrorContainer = readableColor(onErrorContainer, errorContainer),
        inverseOnSurface = readableColor(inverseOnSurface, inverseSurface)
    )
}

/** Android 12+ wallpaper colors; retain the established dark mode and offline fallback. */
internal fun cinderboxColorScheme(context: Context, dynamicColor: Boolean = true,
                                 fallback: ColorScheme = CinderboxDarkTokens.colorScheme): ColorScheme {
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        runCatching { dynamicDarkColorScheme(context) }.getOrDefault(fallback)
    else fallback
    return contrastSafeScheme(scheme)
}

/** Compatibility names for custom UI. Every runtime value derives from the active scheme. */
@Immutable
internal class CinderboxPalette(private val scheme: ColorScheme) {
    val Background = scheme.background
    val Paper = scheme.surface
    val Paper2 = scheme.surfaceContainerHigh
    val Paper3 = scheme.surfaceContainerHighest
    private val backgrounds = listOf(Background, Paper, Paper2, Paper3, scheme.surfaceVariant)
    val Ink = readableColor(scheme.onSurface, backgrounds)
    val Muted = readableColor(scheme.onSurfaceVariant, backgrounds)
    val Faint = Muted // Secondary text remains legible; no lowered-opacity text.
    val Line = scheme.outlineVariant
    val Forest = readableColor(scheme.primary, backgrounds)
    val Forest2 = Forest
    val Accent = readableColor(scheme.tertiary, backgrounds)
    val Mint = scheme.primaryContainer
    val OnMint = scheme.onPrimaryContainer
    val Warn = readableColor(CinderboxDarkTokens.Warn, backgrounds)
    val WarnBackground = scheme.tertiaryContainer
    val Danger = readableColor(scheme.error, backgrounds)
    val DangerBackground = scheme.errorContainer
    val Hero = scheme.primaryContainer
}

internal val LocalCinderboxPalette = staticCompositionLocalOf {
    CinderboxPalette(contrastSafeScheme(CinderboxDarkTokens.colorScheme))
}

internal val CinderboxColors: CinderboxPalette
    @Composable get() = LocalCinderboxPalette.current
