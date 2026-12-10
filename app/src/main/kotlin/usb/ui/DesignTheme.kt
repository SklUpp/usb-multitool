package usb.ui

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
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

/**
 * User-selectable appearance. [System] follows the device setting, [Amoled] is the true-black
 * dark palette, and [Light]/[Dark] pin the scheme regardless of the system setting.
 */
enum class AppThemeMode {
    System,
    Light,
    Dark,
    Amoled,
}

/**
 * Semantic colors that Material's scheme does not model: success and warning tones plus their
 * containers. Screens read these through [LocalStatusColors] so a warning is never a hardcoded
 * literal and always pairs with an accessible `on*` content color.
 */
@Immutable
data class StatusColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

private val LightStatusColors = StatusColors(
    success = Color(0xFF176B3A),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFB9F0CE),
    onSuccessContainer = Color(0xFF00210F),
    warning = Color(0xFF8A5300),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFFE0A8),
    onWarningContainer = Color(0xFF2B1700),
)

private val DarkStatusColors = StatusColors(
    success = Color(0xFF7DD3A8),
    onSuccess = Color(0xFF00391D),
    successContainer = Color(0xFF0E4A2B),
    onSuccessContainer = Color(0xFFC9F5DC),
    warning = Color(0xFFFFC46B),
    onWarning = Color(0xFF3A2400),
    warningContainer = Color(0xFF4A2E00),
    onWarningContainer = Color(0xFFFFE0A8),
)

/** Current semantic status palette, switching with the active theme mode. */
val LocalStatusColors = staticCompositionLocalOf { DarkStatusColors }

/** True-black fallback used by [AppThemeMode.Amoled] on top of any dark scheme. */
private fun ColorScheme.toAmoled(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0D),
    surfaceContainer = Color(0xFF121216),
    surfaceContainerHigh = Color(0xFF1D1D22),
    surfaceContainerHighest = Color(0xFF292930),
    surfaceBright = Color(0xFF2A2A31),
)

/** AMOLED fallback palette: true black background and dark tonal containers. */
private fun fallbackDarkColors() = darkColorScheme(
    primary = Color(0xFFB4C5FF), onPrimary = Color(0xFF0E1E4A),
    primaryContainer = Color(0xFF25252B), onPrimaryContainer = Color(0xFFE6E6EA),
    secondaryContainer = Color(0xFF25252B), onSecondaryContainer = Color(0xFFE6E6EA),
    tertiary = Color(0xFFE8C48A), onTertiary = Color(0xFF402D05),
    tertiaryContainer = Color(0xFF25252B), onTertiaryContainer = Color(0xFFE6E6EA),
    background = Color.Black, onBackground = Color(0xFFE6E6EA),
    surface = Color.Black, onSurface = Color(0xFFE6E6EA),
    surfaceVariant = Color(0xFF202027), onSurfaceVariant = Color(0xFFA3A3AD),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0D),
    surfaceContainer = Color(0xFF121216),
    surfaceContainerHigh = Color(0xFF1D1D22),
    surfaceContainerHighest = Color(0xFF292930),
    // Focus/field outline; menus and dialogs use tonal containers, not strokes.
    outline = Color(0xFF686870), outlineVariant = Color(0xFF303038),
    scrim = Color.Black,
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE6E6EA), inverseOnSurface = Color.Black,
)

/** Light fallback palette with neutral (non-lavender) containers. */
private fun fallbackLightColors() = lightColorScheme(
    primary = Color(0xFF2D55C8), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9E9EF), onPrimaryContainer = Color(0xFF1A1A1E),
    secondaryContainer = Color(0xFFE9E9EF), onSecondaryContainer = Color(0xFF1A1A1E),
    tertiary = Color(0xFF8A5B12), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFE0A8), onTertiaryContainer = Color(0xFF2B1700),
    background = Color(0xFFF7F7FA), onBackground = Color(0xFF1A1A1E),
    surface = Color(0xFFF7F7FA), onSurface = Color(0xFF1A1A1E),
    surfaceVariant = Color(0xFFE9E9EF), onSurfaceVariant = Color(0xFF5B5B66),
    // Explicit Low/Lowest kill the lavender M3 baseline; dialogs stay High/Container.
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F2F6),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFE9E9EF),
    surfaceContainerHighest = Color(0xFFDCDCE4),
    // Focus/field outline; outlineVariant stays soft for inner dividers.
    outline = Color(0xFF767680), outlineVariant = Color(0xFFC6C6D0),
    scrim = Color.Black,
    error = Color(0xFFB3261E), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B),
    inverseSurface = Color(0xFF1A1A1E), inverseOnSurface = Color(0xFFF7F7FA),
)

/**
 * Root theme: Material You dynamic palettes on API 31+ (when [dynamicColor] is allowed) and the
 * designed fallbacks otherwise. [AppThemeMode.Amoled] forces true-black surfaces on either path.
 */
@Composable
fun UsbMultitoolTheme(
    themeMode: AppThemeMode = AppThemeMode.System,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        AppThemeMode.System -> isSystemInDarkTheme()
        AppThemeMode.Light -> false
        AppThemeMode.Dark, AppThemeMode.Amoled -> true
    }
    val context = LocalContext.current
    val dynamicAvailable = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val base = when {
        dynamicAvailable && dark -> dynamicDarkColorScheme(context)
        dynamicAvailable -> dynamicLightColorScheme(context)
        dark -> fallbackDarkColors()
        else -> fallbackLightColors()
    }
    val colorScheme = if (themeMode == AppThemeMode.Amoled) base.toAmoled() else base
    CompositionLocalProvider(
        LocalStatusColors provides if (dark) DarkStatusColors else LightStatusColors,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Md3Typography,
            shapes = Md3Shapes,
            content = content,
        )
    }
}

/**
 * Full Material 3 type scale with the app's rounded, slightly tighter voice. Sizes and line
 * heights follow the M3 spec; weights are pinned so large titles do not read as light.
 */
val Md3Typography = Typography(
    displayLarge = TextStyle(
        fontSize = 57.sp, lineHeight = 64.sp, letterSpacing = (-0.25).sp,
        fontWeight = FontWeight.Normal,
    ),
    displayMedium = TextStyle(
        fontSize = 45.sp, lineHeight = 52.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.Normal,
    ),
    displaySmall = TextStyle(
        fontSize = 36.sp, lineHeight = 44.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.Normal,
    ),
    headlineLarge = TextStyle(
        fontSize = 32.sp, lineHeight = 40.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.Normal,
    ),
    headlineMedium = TextStyle(
        fontSize = 28.sp, lineHeight = 36.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.Normal,
    ),
    headlineSmall = TextStyle(
        fontSize = 24.sp, lineHeight = 32.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.Medium,
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = 0.sp,
        fontWeight = FontWeight.Medium,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.15.sp,
        fontWeight = FontWeight.Medium,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp,
        fontWeight = FontWeight.Medium,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.5.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.25.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.4.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.5.sp,
        fontWeight = FontWeight.Medium,
    ),
)

/** App shape scale; [Shapes.extraLarge] rounds sheet and dialog corners to 28 dp. */
val Md3Shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Motion tokens shared by transitions that animate outside a Material component. */
@Immutable
data class MotionSpecs(
    val fast: TweenSpec<Float>,
    val standard: TweenSpec<Float>,
    val emphasized: TweenSpec<Float>,
    val emphasizedEasing: Easing,
)

/** Standard (non-expressive) motion used where M3's own component motion is overridden. */
val AppMotion = MotionSpecs(
    fast = tween(durationMillis = 150, easing = FastOutSlowInEasing),
    standard = tween(durationMillis = 250, easing = FastOutSlowInEasing),
    emphasized = tween(durationMillis = 350, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)),
    emphasizedEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f),
)
