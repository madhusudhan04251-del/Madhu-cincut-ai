package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val CineCutColorScheme = darkColorScheme(
    primary = AmberCinema,
    onPrimary = OnAmber,
    primaryContainer = ColorTokens.AmberContainer,
    onPrimaryContainer = AmberGlow,
    secondary = CoralPulse,
    onSecondary = AlabasterText,
    secondaryContainer = CoralSoft,
    onSecondaryContainer = AlabasterText,
    tertiary = EmeraldReady,
    onTertiary = ObsidianBg,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = EmeraldReady,
    background = ObsidianBg,
    onBackground = AlabasterText,
    surface = StudioSurface,
    onSurface = AlabasterText,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = SlateMuted,
    surfaceContainerHigh = StudioSurfaceElevated,
    surfaceContainerHighest = StudioSurfaceBright,
    outline = OutlineSubtle,
    error = ErrorCoral,
    onError = ObsidianBg,
)

private object ColorTokens {
    val AmberContainer = androidx.compose.ui.graphics.Color(0xFF332500)
}

private val CineCutShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun CineCutTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = CineCutColorScheme,
        typography = AppTypography,
        shapes = CineCutShapes,
        content = content,
    )
}
