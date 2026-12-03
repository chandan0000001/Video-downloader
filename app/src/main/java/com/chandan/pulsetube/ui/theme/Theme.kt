package com.chandan.pulsetube.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object PulseColors {
    val Surface = Color(0xFF10131A)
    val SurfaceLow = Color(0xFF151A24)
    val SurfaceCard = Color(0xFF191F2C)
    val SurfaceHigh = Color(0xFF222B3A)
    val SurfaceHighest = Color(0xFF303B50)

    val OnSurface = Color(0xFFF1F4FB)
    val OnSurfaceVariant = Color(0xFFACB7CA)
    val Outline = Color(0xFF5D5E64)
    val OutlineVariant = Color(0xFF303A4C)

    val Primary = Color(0xFFA7BDFF)
    val PrimaryContainer = Color(0xFF293B6C)
    val OnPrimaryContainer = Color(0xFFDCE5FF)

    val Secondary = Color(0xFF86DCCD)
    val SecondaryContainer = Color(0xFF183B3A)
    val OnSecondaryContainer = Color(0xFFC8FFF0)

    val Success = Color(0xFF22C55E)
    val SuccessContainer = Color(0xFF0E2A1B)
    val OnSuccessContainer = Color(0xFF86EFAC)

    val Magenta = Color(0xFFEC4899)
    val Amber = Color(0xFFF59E0B)
    val Error = Color(0xFFFF5449)
    val ErrorContainer = Color(0xFF3D1114)
    val OnErrorContainer = Color(0xFFFFDAD6)
}

private val PulseColorScheme = darkColorScheme(
    primary = PulseColors.Primary,
    onPrimary = Color(0xFF101D41),
    primaryContainer = PulseColors.PrimaryContainer,
    onPrimaryContainer = PulseColors.OnPrimaryContainer,
    secondary = PulseColors.Secondary,
    onSecondary = Color(0xFF001F25),
    secondaryContainer = PulseColors.SecondaryContainer,
    onSecondaryContainer = PulseColors.OnSecondaryContainer,
    background = PulseColors.Surface,
    onBackground = PulseColors.OnSurface,
    surface = PulseColors.Surface,
    onSurface = PulseColors.OnSurface,
    surfaceVariant = PulseColors.SurfaceCard,
    onSurfaceVariant = PulseColors.OnSurfaceVariant,
    outline = PulseColors.Outline,
    outlineVariant = PulseColors.OutlineVariant,
    error = PulseColors.Error,
    errorContainer = PulseColors.ErrorContainer,
    onErrorContainer = PulseColors.OnErrorContainer
)

private val PulseTypography = Typography(
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = (-0.3).sp,
        color = PulseColors.OnSurface
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        color = PulseColors.OnSurface
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        color = PulseColors.OnSurface
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        color = PulseColors.OnSurfaceVariant
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        color = PulseColors.OnSurfaceVariant
    )
)

@Composable
fun PulseTubeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PulseColorScheme,
        typography = PulseTypography,
        content = content
    )
}
