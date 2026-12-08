package com.nexora.ai.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val NexoraDarkColorScheme = darkColorScheme(
    primary = ElectricBlue,
    onPrimary = Color.White,
    primaryContainer = ElectricBlueContainer,
    onPrimaryContainer = ElectricBlueLight,
    secondary = CyanPulse,
    onSecondary = NexoraAbyss,
    secondaryContainer = CyanContainer,
    onSecondaryContainer = CyanPulse,
    tertiary = StatusEmerald,
    onTertiary = NexoraAbyss,
    tertiaryContainer = StatusEmeraldContainer,
    onTertiaryContainer = StatusEmerald,
    background = NexoraAbyss,
    onBackground = TextPrimary,
    surface = NexoraNavy,
    onSurface = TextPrimary,
    surfaceVariant = NexoraSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = NexoraAbyss,
    surfaceContainerLow = NexoraNavy,
    surfaceContainer = NexoraSurface,
    surfaceContainerHigh = NexoraSurfaceHigh,
    surfaceContainerHighest = NexoraSurfaceHighest,
    outline = NexoraBorder,
    outlineVariant = NexoraBorderSubtle,
    error = StatusCrimson,
    onError = Color.White,
    errorContainer = StatusCrimsonContainer,
    onErrorContainer = StatusCrimson
)

private val NexoraLightColorScheme = lightColorScheme(
    primary = Color(0xFF1D63D8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF1E3A8A),
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF075985),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD1FAE5),
    onTertiaryContainer = Color(0xFF065F46),
    background = LightCanvas,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightTextSecondary,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = LightCanvas,
    surfaceContainer = LightSurface,
    surfaceContainerHigh = LightSurfaceVariant,
    surfaceContainerHighest = Color(0xFFDCE5F2),
    outline = LightBorder,
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B)
)

val NexoraShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun NexoraTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) NexoraDarkColorScheme else NexoraLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = NexoraTypography,
        shapes = NexoraShapes,
        content = content
    )
}
