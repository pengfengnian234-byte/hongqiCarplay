package com.shilapi.xcertplay.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/*
 * 全局 MaterialTheme 颜色角色，与红旗智联现代座舱色板统一：
 * 日间精瓷银白 (#F4F5F7 / #FFFFFF / #ECEEF2) + 夜间曜石深空 (#0C0E12 / #161920 / #1F242E) + 红旗朱红 (#C81E32 / #E5394E)。
 */

internal val LavenderLight: ColorScheme = lightColorScheme(
    primary = Color(0xFFC81E32),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFDECEE),
    onPrimaryContainer = Color(0xFF7A0D1C),
    inversePrimary = Color(0xFFE5394E),
    secondary = Color(0xFF4D5564),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFECEEF2),
    onSecondaryContainer = Color(0xFF14171F),
    tertiary = Color(0xFFA9152B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF9D8DC),
    onTertiaryContainer = Color(0xFF3E0610),
    error = Color(0xFFC81E32),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDECEE),
    onErrorContainer = Color(0xFF5A0A14),
    background = Color(0xFFF4F5F7),
    onBackground = Color(0xFF14171F),
    surface = Color(0xFFF4F5F7),
    onSurface = Color(0xFF14171F),
    surfaceVariant = Color(0xFFECEEF2),
    onSurfaceVariant = Color(0xFF5C6370),
    surfaceTint = Color(0xFFC81E32),
    inverseSurface = Color(0xFF1C2029),
    inverseOnSurface = Color(0xFFF3F5F8),
    outline = Color(0xFFCDD2DC),
    outlineVariant = Color(0xFFE5E7EC),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE5E7EC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFBFD),
    surfaceContainer = Color(0xFFF4F5F7),
    surfaceContainerHigh = Color(0xFFECEEF2),
    surfaceContainerHighest = Color(0xFFE3E6EC),
)

internal val LavenderDark: ColorScheme = darkColorScheme(
    primary = Color(0xFFE5394E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF2E141B),
    onPrimaryContainer = Color(0xFFFFD8DE),
    inversePrimary = Color(0xFFC81E32),
    secondary = Color(0xFFA8B1C2),
    onSecondary = Color(0xFF12151C),
    secondaryContainer = Color(0xFF1F242E),
    onSecondaryContainer = Color(0xFFF3F5F8),
    tertiary = Color(0xFFF28B99),
    onTertiary = Color(0xFF4B121B),
    tertiaryContainer = Color(0xFF3E1822),
    onTertiaryContainer = Color(0xFFFFD8DE),
    error = Color(0xFFFF6B7A),
    onError = Color(0xFF58000E),
    errorContainer = Color(0xFF3D141C),
    onErrorContainer = Color(0xFFFFD8DE),
    background = Color(0xFF0C0E12),
    onBackground = Color(0xFFF3F5F8),
    surface = Color(0xFF0C0E12),
    onSurface = Color(0xFFF3F5F8),
    surfaceVariant = Color(0xFF1F242E),
    onSurfaceVariant = Color(0xFF8F98A8),
    surfaceTint = Color(0xFFE5394E),
    inverseSurface = Color(0xFFF3F5F8),
    inverseOnSurface = Color(0xFF14171F),
    outline = Color(0xFF343B4A),
    outlineVariant = Color(0xFF252A35),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF282E3B),
    surfaceDim = Color(0xFF0C0E12),
    surfaceContainerLowest = Color(0xFF11141A),
    surfaceContainerLow = Color(0xFF161920),
    surfaceContainer = Color(0xFF1B1F28),
    surfaceContainerHigh = Color(0xFF1F242E),
    surfaceContainerHighest = Color(0xFF272D3A),
)

/** Extended semantic roles that Material 3 does not carry: success and warning. */
@Immutable
data class LavenderExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

internal val LavenderExtendedLight = LavenderExtendedColors(
    success = Color(0xFF236A4B),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFA9F2CC),
    onSuccessContainer = Color(0xFF002113),
    warning = Color(0xFF88510F),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFFDCBF),
    onWarningContainer = Color(0xFF2A1800),
)

internal val LavenderExtendedDark = LavenderExtendedColors(
    success = Color(0xFF8ED5B1),
    onSuccess = Color(0xFF003823),
    successContainer = Color(0xFF005235),
    onSuccessContainer = Color(0xFFA9F2CC),
    warning = Color(0xFFFEB874),
    onWarning = Color(0xFF492900),
    warningContainer = Color(0xFF6A3C00),
    onWarningContainer = Color(0xFFFFDCBF),
)

val LocalExtendedColors = staticCompositionLocalOf { LavenderExtendedLight }
