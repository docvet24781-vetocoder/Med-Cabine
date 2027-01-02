package com.medcabine.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColors = lightColorScheme(
    primary = Emerald,
    onPrimary = AppSurface,
    primaryContainer = Mint,
    onPrimaryContainer = EmeraldDark,
    secondary = EmeraldDark,
    onSecondary = AppSurface,
    secondaryContainer = AppSurfaceVariant,
    onSecondaryContainer = Ink,
    tertiary = MedCabinePalette.chartTeal,
    onTertiary = AppSurface,
    background = AppBackground,
    onBackground = Ink,
    surface = AppSurface,
    onSurface = Ink,
    surfaceVariant = AppSurfaceVariant,
    onSurfaceVariant = MutedInk,
    outline = AppOutline,
    outlineVariant = AppOutline,
    error = AppError
)

private val DarkColors = darkColorScheme(
    primary = MedCabinePalette.darkPrimary,
    onPrimary = Night,
    primaryContainer = NightSurface,
    onPrimaryContainer = Mint,
    secondary = MedCabinePalette.darkSecondary,
    onSecondary = Night,
    secondaryContainer = NightSurfaceVariant,
    onSecondaryContainer = NightInk,
    tertiary = MedCabinePalette.darkTertiary,
    onTertiary = Night,
    background = Night,
    onBackground = NightInk,
    surface = NightSurface,
    onSurface = NightInk,
    surfaceVariant = NightSurfaceVariant,
    onSurfaceVariant = NightMutedInk,
    outline = NightOutline,
    outlineVariant = NightOutline,
    error = NightError
)

/**
 * The only Material theme entry point used by the application.
 * Screens should consume MaterialTheme tokens instead of defining palettes locally.
 */
@Composable
fun MedCabineTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = MedCabineTypography,
        shapes = MedCabineShapes,
        content = content
    )
}
