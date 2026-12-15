package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DevOSDarkColorScheme = darkColorScheme(
    primary = ElectricBlue,
    onPrimary = TextPrimary,
    primaryContainer = ElectricBlueContainer,
    onPrimaryContainer = CyanAccent,
    secondary = CyanAccent,
    onSecondary = GraphiteBg,
    secondaryContainer = CyanContainer,
    onSecondaryContainer = CyanAccent,
    tertiary = EmeraldPrimary,
    onTertiary = GraphiteBg,
    background = GraphiteBg,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = GraphiteBg,
    surfaceContainerLow = SurfaceDark,
    surfaceContainer = SurfaceElevated,
    surfaceContainerHigh = SurfaceHighest,
    outline = BorderSubtle,
    outlineVariant = BorderFocus,
    error = CoralError,
    onError = GraphiteBg,
    errorContainer = CoralContainer,
    onErrorContainer = CoralError
)

private val DevOSLightColorScheme = lightColorScheme(
    primary = EmeraldDarkAccent,
    onPrimary = LightSurface,
    primaryContainer = EmeraldContainer,
    onPrimaryContainer = EmeraldPrimary,
    secondary = CyanDarkAccent,
    onSecondary = LightSurface,
    secondaryContainer = CyanContainer,
    onSecondaryContainer = CyanAccent,
    background = LightBg,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceAlt,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    error = CoralError,
    onError = LightSurface
)

val DevOSShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

@Composable
fun DevOSTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DevOSDarkColorScheme else DevOSLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = DevOSTypography,
        shapes = DevOSShapes,
        content = content
    )
}
