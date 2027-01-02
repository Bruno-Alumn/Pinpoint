package io.github.brunoalumn.pinpoint.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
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
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Primary Precision Teal brand accent for planning, routes, pins and controls. */
val Accent = Color(0xFF0D6E6E)

/** The blue dot: exclusively where the phone physically is. */
val You = Color(0xFF1A7BFF)

/** Everything about the active mock position, so it is never mistaken for the real one. */
val Simulated = Color(0xFFE85D04)

private val Dark = darkColorScheme(
    primary = Color(0xFF34C6BC),
    onPrimary = Color(0xFF07201E),
    primaryContainer = Color(0xFF123635),
    onPrimaryContainer = Color(0xFFB4EFEA),
    secondary = Color(0xFF6AD8D0),
    onSecondary = Color(0xFF07201E),
    secondaryContainer = Color(0xFF1A3333),
    onSecondaryContainer = Color(0xFFB4EFEA),
    background = Color(0xFF121417),
    onBackground = Color(0xFFF0F1F4),
    surface = Color(0xFF121417),
    onSurface = Color(0xFFF0F1F4),
    surfaceVariant = Color(0xFF242830),
    onSurfaceVariant = Color(0xFF9A9FA9),
    surfaceContainerLowest = Color(0xFF0E1013),
    surfaceContainerLow = Color(0xFF181A1F),
    surfaceContainer = Color(0xFF1E2127),
    surfaceContainerHigh = Color(0xFF282C34),
    surfaceContainerHighest = Color(0xFF363B45),
    outline = Color(0xFF4C525E),
    outlineVariant = Color(0xFF2D313A),
    error = Color(0xFFFF6B63),
    onError = Color(0xFF2B0806),
    errorContainer = Color(0xFF3B1513),
    onErrorContainer = Color(0xFFFFC5C1),
    inverseSurface = Color(0xFF2C3038),
    inverseOnSurface = Color(0xFFF0F1F4),
    inversePrimary = Color(0xFF6AD8D0),
)

private val Light = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F0EE),
    onPrimaryContainer = Color(0xFF084747),
    secondary = Color(0xFF0B5C5C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2EFEE),
    onSecondaryContainer = Color(0xFF0A4747),
    background = Color(0xFFF4F3EF),
    onBackground = Color(0xFF16181C),
    surface = Color(0xFFF4F3EF),
    onSurface = Color(0xFF16181C),
    surfaceVariant = Color(0xFFEAE8E1),
    onSurfaceVariant = Color(0xFF5E626B),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAF9F6),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFECEAE4),
    surfaceContainerHighest = Color(0xFFE0DDD5),
    outline = Color(0xFFB6B9C0),
    outlineVariant = Color(0xFFE4E2DC),
    error = Color(0xFFC9372C),
    onError = Color.White,
    errorContainer = Color(0xFFFCE8E6),
    onErrorContainer = Color(0xFF7A1912),
    inverseSurface = Color(0xFF202328),
    inverseOnSurface = Color(0xFFF4F3EF),
    inversePrimary = Color(0xFF5CD6CC),
)

@Immutable
data class ExtraColors(
    val dark: Boolean,
    val live: Color,
    val onLiveContainer: Color,
    val simulated: Color,
    val simulatedContainer: Color,
    val onSimulatedContainer: Color,
    val real: Color,
    val onRealContainer: Color,
    val paused: Color,
    val pausedContainer: Color,
    val onPausedContainer: Color,
    val star: Color,
) {
    /** High-contrast text/icon ink for [accent] on light/dark cards and tinted chip containers. */
    fun inkFor(accent: Color, scheme: ColorScheme): Color = when (accent) {
        simulated -> onSimulatedContainer
        paused -> onPausedContainer
        real -> onRealContainer
        live -> onLiveContainer
        scheme.primary -> scheme.onPrimaryContainer
        else -> accent
    }
}

private val DarkExtra = ExtraColors(
    dark = true,
    live = Color(0xFF34D399),
    onLiveContainer = Color(0xFF86EFAC),
    simulated = Color(0xFFFF7E33),
    simulatedContainer = Color(0xFF331D10),
    onSimulatedContainer = Color(0xFFFFC29B),
    real = Color(0xFF4D9BFF),
    onRealContainer = Color(0xFFA6D0FF),
    paused = Color(0xFFF2B84B),
    pausedContainer = Color(0xFF302512),
    onPausedContainer = Color(0xFFFAD893),
    star = Color(0xFFF5B942),
)

private val LightExtra = ExtraColors(
    dark = false,
    live = Color(0xFF15803D),
    onLiveContainer = Color(0xFF0D5E2C),
    simulated = Simulated,
    simulatedContainer = Color(0xFFFDECE1),
    onSimulatedContainer = Color(0xFF7A2D00),
    real = You,
    onRealContainer = Color(0xFF0E56C4),
    paused = Color(0xFFA86400),
    pausedContainer = Color(0xFFFAF0DC),
    onPausedContainer = Color(0xFF663B00),
    star = Color(0xFFB87400),
)

private val LocalExtra = staticCompositionLocalOf { DarkExtra }

val MaterialTheme.extra: ExtraColors
    @Composable get() = LocalExtra.current

/** Direct token lookup for canvas surfaces (e.g. MapView dark/satellite layers independent of UI theme). */
fun pinpointColorScheme(dark: Boolean): ColorScheme = if (dark) Dark else Light

/** Direct semantic color lookup for canvas/service surfaces. */
fun pinpointExtraColors(dark: Boolean): ExtraColors = if (dark) DarkExtra else LightExtra

/** Digits that keep their width, for coordinates, speeds, distances and times. */
val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/** Left-to-right tabular digits so signed coordinates and altitudes never invert under RTL BiDi. */
val TextStyle.tabularLtr: TextStyle get() = tabular.copy(textDirection = TextDirection.Ltr)

private val Type = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.sp),
        labelLarge = labelLarge.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        labelMedium = labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
        labelSmall = labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
    )
}

private val Corners = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(26.dp),
)

@Composable
fun PinpointTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalExtra provides pinpointExtraColors(dark)) {
        MaterialTheme(pinpointColorScheme(dark), Corners, Type, content)
    }
}
