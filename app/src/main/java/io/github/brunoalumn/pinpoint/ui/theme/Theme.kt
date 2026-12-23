package io.github.brunoalumn.pinpoint.ui.theme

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Accent = Color(0xFF155FE6)

private val Dark = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF12264D),
    onPrimaryContainer = Color(0xFFB9D0FF),
    secondary = Color(0xFF7FAAFF),
    onSecondary = Color(0xFF0B0D12),
    background = Color(0xFF0B0D12),
    onBackground = Color(0xFFE9ECF2),
    surface = Color(0xFF0B0D12),
    onSurface = Color(0xFFE9ECF2),
    onSurfaceVariant = Color(0xFF98A1B3),
    surfaceContainerLowest = Color(0xFF0B0D12),
    surfaceContainerLow = Color(0xFF10131A),
    surfaceContainer = Color(0xFF12151D),
    surfaceContainerHigh = Color(0xFF191D27),
    surfaceContainerHighest = Color(0xFF222631),
    outline = Color(0xFF3A4050),
    outlineVariant = Color(0xFF222631),
    error = Color(0xFFFF7A70),
    onError = Color(0xFF2A0705),
    inverseSurface = Color(0xFF222631),
    inverseOnSurface = Color(0xFFE9ECF2),
    inversePrimary = Color(0xFF7FAAFF),
)

private val Light = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE8FF),
    onPrimaryContainer = Color(0xFF0B3A94),
    secondary = Color(0xFF1452C4),
    onSecondary = Color.White,
    background = Color(0xFFF5F6F8),
    onBackground = Color(0xFF12151D),
    surface = Color(0xFFF5F6F8),
    onSurface = Color(0xFF12151D),
    onSurfaceVariant = Color(0xFF586072),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEFF1F5),
    surfaceContainerHighest = Color(0xFFE3E6EC),
    outline = Color(0xFFB4BBC8),
    outlineVariant = Color(0xFFDFE3EA),
    error = Color(0xFFC0342B),
    onError = Color.White,
    inverseSurface = Color(0xFF1C202A),
    inverseOnSurface = Color(0xFFF2F4F8),
    inversePrimary = Color(0xFF9DBEFF),
)

@Immutable
data class ExtraColors(val dark: Boolean, val live: Color, val paused: Color, val star: Color)

private val LocalExtra = staticCompositionLocalOf { ExtraColors(true, Color.Green, Color.Yellow, Color.Yellow) }

val MaterialTheme.extra: ExtraColors
    @Composable get() = LocalExtra.current

/** Digits that keep their width, for values that change in place. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

private val Type = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(fontSize = 15.sp, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(letterSpacing = 0.sp),
    )
}

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun PinpointTheme(dark: Boolean, content: @Composable () -> Unit) {
    val extra = if (dark) {
        ExtraColors(true, Color(0xFF3DD68C), Color(0xFFF2B84B), Color(0xFFF2B84B))
    } else {
        ExtraColors(false, Color(0xFF16834C), Color(0xFF9A6200), Color(0xFFB87400))
    }
    CompositionLocalProvider(LocalExtra provides extra) {
        MaterialTheme(if (dark) Dark else Light, Corners, Type, content)
    }
}
