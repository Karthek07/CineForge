package com.cineforge.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Black & white palette
val Bg = Color(0xFF000000)
val PanelBg = Color(0xFF111111)
val ChipBg = Color(0xFF1C1C1C)
val ChipSel = Color(0xFF2C2C2C)
val LineColor = Color(0xFF242424)
val Muted = Color(0xFF9A9A9A)
val Dim = Color(0xFF5A5A5A)
val White = Color(0xFFFFFFFF)

private val CineColors = darkColorScheme(
    primary = White,
    onPrimary = Bg,
    secondary = Color(0xFFBDBDBD),
    onSecondary = Bg,
    background = Bg,
    onBackground = White,
    surface = PanelBg,
    onSurface = White,
    surfaceVariant = ChipBg,
    onSurfaceVariant = Muted,
    outline = Color(0xFF3A3A3A),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainer = PanelBg,
)

@Composable
fun CineTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = CineColors, content = content)
}
