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

/** The blue dot: where the phone really is. */
val You = Color(0xFF1A7BFF)

/** Everything about the mock position, so it is never mistaken for the real one. */
val Simulated = Color(0xFFF2700C)

private val Dark = darkColorScheme(
    primary = Color(0xFF2F6FED),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1B2B4D),
    onPrimaryContainer = Color(0xFFC3D6FF),
    secondary = Color(0xFF8AB1FF),
    onSecondary = Color(0xFF0E1013),
    background = Color(0xFF111316),
    onBackground = Color(0xFFECEDF0),
    surface = Color(0xFF111316),
    onSurface = Color(0xFFECEDF0),
    onSurfaceVariant = Color(0xFF9DA2AD),
    surfaceContainerLowest = Color(0xFF111316),
    surfaceContainerLow = Color(0xFF17191D),
    surfaceContainer = Color(0xFF1C1E23),
    surfaceContainerHigh = Color(0xFF272A30),
    surfaceContainerHighest = Color(0xFF3A3E46),
    outline = Color(0xFF4A4F59),
    outlineVariant = Color(0xFF2C2F36),
    error = Color(0xFFFF7A70),
    onError = Color(0xFF2A0705),
    inverseSurface = Color(0xFF30343B),
    inverseOnSurface = Color(0xFFECEDF0),
    inversePrimary = Color(0xFF8AB1FF),
)

private val Light = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1EAFF),
    onPrimaryContainer = Color(0xFF0B3A94),
    secondary = Color(0xFF1452C4),
    onSecondary = Color.White,
    background = Color(0xFFF5F5F7),
    onBackground = Color(0xFF17181B),
    surface = Color(0xFFF5F5F7),
    onSurface = Color(0xFF17181B),
    onSurfaceVariant = Color(0xFF63676F),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFF0F0F3),
    surfaceContainerHighest = Color(0xFFE2E3E7),
    outline = Color(0xFFBDC0C7),
    outlineVariant = Color(0xFFE8E9EC),
    error = Color(0xFFC0342B),
    onError = Color.White,
    inverseSurface = Color(0xFF23252A),
    inverseOnSurface = Color(0xFFF3F4F6),
    inversePrimary = Color(0xFF9DBEFF),
)

@Immutable
data class ExtraColors(val dark: Boolean, val live: Color, val simulated: Color, val paused: Color, val star: Color)

private val LocalExtra = staticCompositionLocalOf { ExtraColors(true, Color.Green, Color.Red, Color.Yellow, Color.Yellow) }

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
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun PinpointTheme(dark: Boolean, content: @Composable () -> Unit) {
    val extra = if (dark) {
        ExtraColors(true, Color(0xFF3DD68C), Color(0xFFFF8A3D), Color(0xFFF2B84B), Color(0xFFF2B84B))
    } else {
        ExtraColors(false, Color(0xFF16834C), Simulated, Color(0xFF9A6200), Color(0xFFB87400))
    }
    CompositionLocalProvider(LocalExtra provides extra) {
        MaterialTheme(if (dark) Dark else Light, Corners, Type, content)
    }
}
