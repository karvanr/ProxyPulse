package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Immutable
data class PulseSemanticColors(
    val healthy: Color,
    val healthyContainer: Color,
    val onHealthyContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color
)

private val DarkPulseColors = PulseSemanticColors(
    healthy = StatusHealthyEmerald,
    healthyContainer = Color(0xFF0A3327),
    onHealthyContainer = Color(0xFF6EE7B7),
    warning = StatusWarningAmber,
    warningContainer = Color(0xFF3A280A),
    onWarningContainer = Color(0xFFFCD34D),
    danger = StatusDangerCoral,
    dangerContainer = Color(0xFF3F1317),
    onDangerContainer = Color(0xFFFCA5A5)
)

private val LightPulseColors = PulseSemanticColors(
    healthy = StatusHealthyEmeraldDark,
    healthyContainer = Color(0xFFD1FAE5),
    onHealthyContainer = Color(0xFF064E3B),
    warning = StatusWarningAmberDark,
    warningContainer = Color(0xFFFEF3C7),
    onWarningContainer = Color(0xFF78350F),
    danger = StatusDangerCoralDark,
    dangerContainer = Color(0xFFFEE2E2),
    onDangerContainer = Color(0xFF7F1D1D)
)

val LocalPulseColors = staticCompositionLocalOf { LightPulseColors }

val ProxyPulseShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val DarkColorScheme = darkColorScheme(
    primary = PulseCyan,
    onPrimary = DeepMidnight,
    primaryContainer = MidnightSurfaceVariant,
    onPrimaryContainer = PulseCyan,
    secondary = PulseTeal,
    onSecondary = DeepMidnight,
    secondaryContainer = Color(0xFF14353E),
    onSecondaryContainer = Color(0xFF8FF3EA),
    background = DeepMidnight,
    onBackground = DarkOnSurface,
    surface = MidnightSurface,
    onSurface = DarkOnSurface,
    surfaceContainerLow = MidnightSurface,
    surfaceContainer = MidnightSurfaceVariant,
    surfaceContainerHigh = Color(0xFF21345B),
    surfaceVariant = MidnightSurfaceVariant,
    onSurfaceVariant = Color(0xFF9FB2CC),
    outline = MidnightOutline,
    outlineVariant = Color(0xFF213152),
    error = StatusDangerCoral,
    errorContainer = Color(0xFF3F1317),
    onErrorContainer = Color(0xFFFCA5A5)
)

private val LightColorScheme = lightColorScheme(
    primary = PulseCyanDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD2F3F7),
    onPrimaryContainer = DeepMidnight,
    secondary = PulseTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5F7F3),
    onSecondaryContainer = Color(0xFF063B36),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceContainerLow = LightSurface,
    surfaceContainer = Color(0xFFEDF3F9),
    surfaceContainerHigh = LightSurfaceVariant,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = Color(0xFF475569),
    outline = LightOutline,
    outlineVariant = Color(0xFFE2E8F0),
    error = StatusDangerCoralDark,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D)
)

@Composable
fun ProxyPulseTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    amoled: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme && amoled -> AmoledColorScheme
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val pulseColors = if (darkTheme) DarkPulseColors else LightPulseColors

    CompositionLocalProvider(LocalPulseColors provides pulseColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = ProxyPulseShapes,
            content = content
        )
    }
}

/**
 * Pure-black AMOLED variant: identical accents to [DarkColorScheme] but with true
 * black (`#000000`) surfaces so OLED pixels stay fully off, saving battery.
 */
private val AmoledColorScheme = DarkColorScheme.copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF0D0D0D),
    surfaceContainerHigh = Color(0xFF141414),
    surfaceVariant = Color(0xFF161616),
    outlineVariant = Color(0xFF242424)
)
