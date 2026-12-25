package com.meridian.watch.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Near-black surfaces for OLED screens. Depth comes from the container steps, not from shadows. */
private val DarkColors = darkColorScheme(
    primary = Color(0xFF5CC8FF),
    onPrimary = Color(0xFF00293D),
    primaryContainer = Color(0xFF0B3A55),
    onPrimaryContainer = Color(0xFFCBEBFF),
    secondary = Color(0xFF9AA6B8),
    onSecondary = Color(0xFF141A22),
    secondaryContainer = Color(0xFF222C3A),
    onSecondaryContainer = Color(0xFFD5DEEA),
    tertiary = Color(0xFF5EEAD4),
    onTertiary = Color(0xFF003731),
    tertiaryContainer = Color(0xFF115E59),
    onTertiaryContainer = Color(0xFFCCFBF1),
    error = Color(0xFFFF6B7A),
    onError = Color(0xFF3B0009),
    background = Color(0xFF07090D),
    onBackground = Color(0xFFE8EDF4),
    surface = Color(0xFF07090D),
    onSurface = Color(0xFFE8EDF4),
    surfaceVariant = Color(0xFF232B37),
    onSurfaceVariant = Color(0xFF9AA6B8),
    surfaceTint = Color(0xFF5CC8FF),
    surfaceDim = Color(0xFF07090D),
    surfaceBright = Color(0xFF2B3542),
    surfaceContainerLowest = Color(0xFF040508),
    surfaceContainerLow = Color(0xFF0E1218),
    surfaceContainer = Color(0xFF141A22),
    surfaceContainerHigh = Color(0xFF1B222C),
    surfaceContainerHighest = Color(0xFF232B37),
    outline = Color(0xFF657186),
    outlineVariant = Color(0xFF28313D),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF0369A1),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5EEFD),
    onPrimaryContainer = Color(0xFF07344F),
    secondary = Color(0xFF475569),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE5EF),
    onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF0F766E),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCCFBF1),
    onTertiaryContainer = Color(0xFF134E4A),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF8FAFC),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F5F9),
    surfaceContainer = Color(0xFFEBF0F6),
    surfaceContainerHigh = Color(0xFFE4EAF2),
    surfaceContainerHighest = Color(0xFFDDE4ED),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFCBD5E1),
)

/** Colors with a fixed meaning, which must not change with the wallpaper. */
@Immutable
data class MeridianColors(
    val good: Color,
    val warning: Color,
    val heart: Color,
    val spo2: Color,
    val sleepDeep: Color,
    val sleepLight: Color,
    val sleepRem: Color,
    val sleepAwake: Color,
)

private val DarkExtras = MeridianColors(
    good = Color(0xFF4ADE9A),
    warning = Color(0xFFFFB454),
    heart = Color(0xFFFF6B7A),
    spo2 = Color(0xFFB79CFF),
    // This order was checked for color vision deficiencies; charts must keep it.
    sleepDeep = Color(0xFF4C6FE7),
    sleepLight = Color(0xFF1B9E8F),
    sleepRem = Color(0xFFA86BE0),
    sleepAwake = Color(0xFFC98216),
)

private val LightExtras = MeridianColors(
    good = Color(0xFF006C10),
    warning = Color(0xFF9A5B00),
    heart = Color(0xFFC4314B),
    spo2 = Color(0xFF6B4FC4),
    // This order was checked for color vision deficiencies; charts must keep it.
    sleepDeep = Color(0xFF4C6FE7),
    sleepLight = Color(0xFF1B9E8F),
    sleepRem = Color(0xFFA86BE0),
    sleepAwake = Color(0xFFC98216),
)

private val LocalMeridianColors = staticCompositionLocalOf { DarkExtras }

val MaterialTheme.meridianColors: MeridianColors
    @Composable get() = LocalMeridianColors.current

/** Digits of equal width, so that changing numbers do not shift the text around them. */
private fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")

private val MeridianTypography = Typography().run {
    copy(
        displayMedium = displayMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp).tabular(),
        headlineLarge = headlineLarge.copy(fontWeight = FontWeight.SemiBold).tabular(),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold).tabular(),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold).tabular(),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold).tabular(),
        bodyLarge = bodyLarge.tabular(),
        bodyMedium = bodyMedium.tabular(),
        bodySmall = bodySmall.tabular(),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold).tabular(),
        labelMedium = labelMedium.tabular(),
        labelSmall = labelSmall.tabular(),
    )
}

private val MeridianShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun MeridianTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (darkTheme) DarkColors else LightColors
    }
    CompositionLocalProvider(
        LocalMeridianColors provides if (darkTheme) DarkExtras else LightExtras,
        LocalMinimumInteractiveComponentSize provides 48.dp,
    ) {
        MaterialTheme(
            colorScheme = colors,
            shapes = MeridianShapes,
            typography = MeridianTypography,
            content = content,
        )
    }
}
