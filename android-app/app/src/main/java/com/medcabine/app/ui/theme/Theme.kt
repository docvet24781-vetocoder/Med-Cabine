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
    tertiary = ColorTokens.ChartTeal,
    onTertiary = AppSurface,
    background = AppBackground,
    onBackground = Ink,
    surface = AppSurface,
    onSurface = Ink,
    surfaceVariant = AppSurfaceVariant,
    onSurfaceVariant = MutedInk,
    outline = AppOutline,
    error = AppError
)

private val DarkColors = darkColorScheme(
    primary = ColorTokens.DarkPrimary,
    onPrimary = Night,
    primaryContainer = NightSurface,
    onPrimaryContainer = Mint,
    secondary = ColorTokens.DarkSecondary,
    onSecondary = Night,
    secondaryContainer = NightSurfaceVariant,
    onSecondaryContainer = NightInk,
    tertiary = ColorTokens.DarkTertiary,
    onTertiary = Night,
    background = Night,
    onBackground = NightInk,
    surface = NightSurface,
    onSurface = NightInk,
    surfaceVariant = NightSurfaceVariant,
    onSurfaceVariant = NightMutedInk,
    outline = NightOutline,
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

private object ColorTokens {
    val ChartTeal = androidx.compose.ui.graphics.Color(0xFF287A72)
    val DarkPrimary = androidx.compose.ui.graphics.Color(0xFF6AD6AE)
    val DarkSecondary = androidx.compose.ui.graphics.Color(0xFFB4CDBF)
    val DarkTertiary = androidx.compose.ui.graphics.Color(0xFF83CFC4)
}
