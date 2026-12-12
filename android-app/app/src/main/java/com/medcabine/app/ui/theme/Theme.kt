package com.medcabine.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColors = lightColorScheme(
    primary = Emerald,
    onPrimary = androidx.compose.ui.graphics.Color.White,
    primaryContainer = Mint,
    onPrimaryContainer = EmeraldDark,
    secondary = EmeraldDark,
    background = androidx.compose.ui.graphics.Color(0xFFF6F8F6),
    surface = androidx.compose.ui.graphics.Color.White,
    onSurface = Ink,
    onSurfaceVariant = MutedInk
)

private val DarkColors = darkColorScheme(
    primary = androidx.compose.ui.graphics.Color(0xFF6AD6AE),
    primaryContainer = NightSurface,
    onPrimaryContainer = androidx.compose.ui.graphics.Color(0xFFDDF4EA),
    background = Night,
    surface = NightSurface
)

@Composable
fun MedCabineTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
