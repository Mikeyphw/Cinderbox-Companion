package com.sdvsync.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.runtime.remember
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = BrownLight,
    onPrimary = Color.White,
    primaryContainer = BrownContainerLight,
    onPrimaryContainer = OnBrownContainerLight,
    secondary = ForestGreenLight,
    onSecondary = Color.White,
    secondaryContainer = GreenContainerLight,
    onSecondaryContainer = OnGreenContainerLight,
    tertiary = GoldAmber,
    onTertiary = Color.White,
    tertiaryContainer = GoldContainerLight,
    onTertiaryContainer = OnGoldContainerLight,
    background = WarmWhite,
    onBackground = OnWarmWhite,
    surface = ParchmentLight,
    onSurface = OnWarmWhite,
    surfaceVariant = SurfaceContainerLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    surfaceContainerLowest = Color(0xFFFFFBF5),
    surfaceContainerLow = Color(0xFFFFF6EA),
    surfaceContainer = SurfaceContainerLight,
    surfaceContainerHigh = SurfaceContainerHighLight,
    surfaceContainerHighest = Color(0xFFFFE6C4),
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight,
    error = ErrorLight,
    onError = Color.White,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight,
    inverseSurface = Color(0xFF352D24),
    inverseOnSurface = Color(0xFFFFF0E0),
    inversePrimary = BrownDark,
    scrim = Color.Black
)

private val DarkColorScheme = darkColorScheme(
    primary = BrownDark,
    onPrimary = Color(0xFF3D1E00),
    primaryContainer = BrownContainerDark,
    onPrimaryContainer = OnBrownContainerDark,
    secondary = ForestGreenDark,
    onSecondary = Color(0xFF1A3800),
    secondaryContainer = GreenContainerDark,
    onSecondaryContainer = OnGreenContainerDark,
    tertiary = GoldAmber,
    onTertiary = Color(0xFF3D2800),
    tertiaryContainer = GoldContainerDark,
    onTertiaryContainer = OnGoldContainerDark,
    background = WarmBlack,
    onBackground = OnWarmBlack,
    surface = ParchmentDark,
    onSurface = OnWarmBlack,
    surfaceVariant = SurfaceContainerDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    surfaceContainerLowest = Color(0xFF120E0A),
    surfaceContainerLow = Color(0xFF201A14),
    surfaceContainer = SurfaceContainerDark,
    surfaceContainerHigh = SurfaceContainerHighDark,
    surfaceContainerHighest = Color(0xFF48392C),
    outline = OutlineDark,
    outlineVariant = OutlineVariantDark,
    error = ErrorDark,
    onError = Color(0xFF690005),
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark,
    inverseSurface = Color(0xFFEDE0D0),
    inverseOnSurface = Color(0xFF352D24),
    inversePrimary = BrownLight,
    scrim = Color.Black
)

@Immutable
data class StardewColors(
    val pullBlue: Color,
    val pushGreen: Color,
    val synced: Color,
    val conflict: Color,
    val syncError: Color,
    val seasonSpring: Color,
    val seasonSummer: Color,
    val seasonFall: Color,
    val seasonWinter: Color,
    val pixelBorderDark: Color,
    val pixelBorderPlank: Color,
    val pixelBorderHighlight: Color,
    val pixelBorderShadow: Color
)

val LocalAppearanceStyle = staticCompositionLocalOf { AppearanceStyle.CLASSIC }

val LocalStardewColors = staticCompositionLocalOf {
    StardewColors(
        pullBlue = SyncPullBlue,
        pushGreen = SyncPushGreen,
        synced = SyncSynced,
        conflict = SyncConflict,
        syncError = SyncError,
        seasonSpring = SeasonSpring,
        seasonSummer = SeasonSummer,
        seasonFall = SeasonFall,
        seasonWinter = SeasonWinter,
        pixelBorderDark = PixelBorderDark,
        pixelBorderPlank = PixelBorderPlank,
        pixelBorderHighlight = PixelBorderHighlight,
        pixelBorderShadow = PixelBorderShadow
    )
}

private val LightStardewColors = StardewColors(
    pullBlue = SyncPullBlue,
    pushGreen = SyncPushGreen,
    synced = SyncSynced,
    conflict = SyncConflict,
    syncError = SyncError,
    seasonSpring = SeasonSpring,
    seasonSummer = SeasonSummer,
    seasonFall = SeasonFall,
    seasonWinter = SeasonWinter,
    pixelBorderDark = PixelBorderDark,
    pixelBorderPlank = PixelBorderPlank,
    pixelBorderHighlight = PixelBorderHighlight,
    pixelBorderShadow = PixelBorderShadow
)

private val DarkStardewColors = StardewColors(
    pullBlue = SyncPullBlue,
    pushGreen = SyncPushGreen,
    synced = SyncSynced,
    conflict = SyncConflict,
    syncError = SyncError,
    seasonSpring = SeasonSpring,
    seasonSummer = SeasonSummer,
    seasonFall = SeasonFall,
    seasonWinter = SeasonWinter,
    pixelBorderDark = PixelBorderDarkDk,
    pixelBorderPlank = PixelBorderPlankDk,
    pixelBorderHighlight = PixelBorderHighlightDk,
    pixelBorderShadow = PixelBorderShadowDk
)

val StardewShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp)
)

object SdvSyncThemeExtras {
    val colors: StardewColors
        @Composable
        get() = LocalStardewColors.current

    val isEarthy: Boolean
        @Composable
        get() = LocalAppearanceStyle.current == AppearanceStyle.EARTHY
}

/** Dark Material You; the classic dark palette is the Android 11 and older fallback. */
@Suppress("UNUSED_PARAMETER")
@Composable
fun SdvSyncTheme(
    darkTheme: Boolean = true,
    style: AppearanceStyle = AppearanceStyle.CLASSIC,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val useDynamic = dynamicColor && !LocalInspectionMode.current
    val scheme = remember(context, configuration, useDynamic) {
        cinderboxColorScheme(context, useDynamic, CinderboxDarkTokens.colorScheme)
    }
    val palette = remember(scheme) { CinderboxPalette(scheme) }
    CompositionLocalProvider(
        // Historic theme key is now an internal compatibility signal for rounded controls.
        LocalAppearanceStyle provides AppearanceStyle.EARTHY,
        LocalCinderboxPalette provides palette,
        LocalStardewColors provides DarkStardewColors.copy(
            pullBlue = readableColor(scheme.primary, scheme.surface),
            pushGreen = readableColor(scheme.secondary, scheme.surface),
            synced = readableColor(scheme.secondary, scheme.surface),
            conflict = readableColor(CinderboxDarkTokens.Warn, scheme.surface),
            syncError = readableColor(scheme.error, scheme.surface)
        )
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = R44ProductTypography,
            shapes = R44ProductShapes,
            // Modifier.background does not supply a content color. Never inherit the
            // platform's default black text on a custom dark background.
            content = { CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content) }
        )
    }
}
