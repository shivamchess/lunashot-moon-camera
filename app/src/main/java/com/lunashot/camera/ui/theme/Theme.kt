package com.lunashot.camera.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object LunaColors {
    val Black = Color(0xFF000000)
    val SurfaceDark = Color(0xFF111318)
    val SurfaceElevated = Color(0xFF1B1F27)
    val SurfaceTranslucent = Color(0x9912141A)
    val ChipInactive = Color(0x660E1015)
    val ChipActive = Color(0xE6252830)
    val Hairline = Color(0x28FFFFFF)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xB8FFFFFF)
    val TextMuted = Color(0x78FFFFFF)
    val CameraYellow = Color(0xFFFFD60A) // Authentic Samsung One UI / Pixel active camera accent
    val MoonSilver = Color(0xFFE7ECF5)
    val RecordRed = Color(0xFFFF453A)
    val LockGreen = Color(0xFF32D74B)
}

private val DarkColors = darkColorScheme(
    primary = LunaColors.CameraYellow,
    onPrimary = LunaColors.Black,
    background = LunaColors.Black,
    onBackground = LunaColors.TextPrimary,
    surface = LunaColors.SurfaceDark,
    onSurface = LunaColors.TextPrimary,
    surfaceVariant = LunaColors.SurfaceElevated,
    onSurfaceVariant = LunaColors.TextSecondary,
    error = LunaColors.RecordRed
)

private val CameraTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        letterSpacing = (-0.3).sp,
        color = LunaColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        letterSpacing = 0.sp,
        color = LunaColors.TextPrimary
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        letterSpacing = 0.7.sp,
        color = LunaColors.TextPrimary
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.4.sp,
        color = LunaColors.TextSecondary
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = LunaColors.TextSecondary
    )
)

@Composable
fun LunaShotTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = CameraTypography,
        content = content
    )
}
