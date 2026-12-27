package com.continuum.android.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class ContinuumColors(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val elevatedSurface: Color,
    val chromeBar: Color,
    val hairline: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val accentBlue: Color,
    val systemGreen: Color,
    val systemOrange: Color,
    val systemRed: Color,
    val systemPurple: Color,
    val incomingBubble: Color,
    val outgoingBubble: Color,
    val subtleFill: Color
)

private val LightContinuumColors = ContinuumColors(
    isDark = false,
    background = Color(0xFFF5F5F7),
    surface = Color(0xFFFFFFFF),
    elevatedSurface = Color(0xE6FFFFFF),
    chromeBar = Color(0xE8F5F5F7),
    hairline = Color(0x1F000000),
    primaryText = Color(0xFF1D1D1F),
    secondaryText = Color(0xFF6E6E73),
    accentBlue = Color(0xFF007AFF),
    systemGreen = Color(0xFF34C759),
    systemOrange = Color(0xFFFF9500),
    systemRed = Color(0xFFFF3B30),
    systemPurple = Color(0xFFAF52DE),
    incomingBubble = Color(0xFFE9E9EB),
    outgoingBubble = Color(0xFF007AFF),
    subtleFill = Color(0x0F000000)
)

private val DarkContinuumColors = ContinuumColors(
    isDark = true,
    background = Color(0xFF000000),
    surface = Color(0xFF1C1C1E),
    elevatedSurface = Color(0xE02C2C2E),
    chromeBar = Color(0xE01C1C1E),
    hairline = Color(0x2EFFFFFF),
    primaryText = Color(0xFFF5F5F7),
    secondaryText = Color(0xFF98989D),
    accentBlue = Color(0xFF0A84FF),
    systemGreen = Color(0xFF30D158),
    systemOrange = Color(0xFFFF9F0A),
    systemRed = Color(0xFFFF453A),
    systemPurple = Color(0xFFBF5AF2),
    incomingBubble = Color(0xFF2C2C2E),
    outgoingBubble = Color(0xFF0A84FF),
    subtleFill = Color(0x1AFFFFFF)
)

val LocalContinuumColors = staticCompositionLocalOf { LightContinuumColors }

object ContinuumTheme {
    val colors: ContinuumColors
        @Composable get() = LocalContinuumColors.current

    @Composable
    fun hairlineBorder(width: Dp = 0.75.dp): BorderStroke =
        BorderStroke(width, colors.hairline)
}

private val ContinuumTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.7).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.25).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

private val ContinuumShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun ContinuumAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val c = if (darkTheme) DarkContinuumColors else LightContinuumColors
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = c.accentBlue,
            onPrimary = Color.White,
            secondary = c.systemGreen,
            onSecondary = Color.Black,
            background = c.background,
            onBackground = c.primaryText,
            surface = c.surface,
            onSurface = c.primaryText,
            surfaceVariant = c.elevatedSurface,
            onSurfaceVariant = c.secondaryText,
            outline = c.hairline,
            error = c.systemRed,
            onError = Color.White
        )
    } else {
        lightColorScheme(
            primary = c.accentBlue,
            onPrimary = Color.White,
            secondary = c.systemGreen,
            onSecondary = Color.White,
            background = c.background,
            onBackground = c.primaryText,
            surface = c.surface,
            onSurface = c.primaryText,
            surfaceVariant = c.elevatedSurface,
            onSurfaceVariant = c.secondaryText,
            outline = c.hairline,
            error = c.systemRed,
            onError = Color.White
        )
    }

    CompositionLocalProvider(LocalContinuumColors provides c) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ContinuumTypography,
            shapes = ContinuumShapes,
            content = content
        )
    }
}
