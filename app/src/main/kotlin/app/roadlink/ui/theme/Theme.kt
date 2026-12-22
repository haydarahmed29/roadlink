package app.roadlink.ui.theme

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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.roadlink.R

/**
 * Colours come from the road at night: asphalt, painted lines, amber signal lamps.
 * Amber means "my microphone is live" and the one primary action. Green means a member is there
 * or talking. Nothing else is coloured, so both can be read at a glance.
 */
private object Paint {
    val Asphalt = Color(0xFF15171A)
    val AsphaltRaised = Color(0xFF1E2125)
    val AsphaltHigh = Color(0xFF292D32)
    val Kerb = Color(0xFF3B4047)
    val Line = Color(0xFFF1EFE9)
    val LineWorn = Color(0xFFB4B6B8)
    val Amber = Color(0xFFFFB31A)
    val OnAmber = Color(0xFF241700)

    val Concrete = Color(0xFFF4F3EF)
    val ConcreteRaised = Color(0xFFFFFFFF)
    val ConcreteHigh = Color(0xFFE6E5E0)
    val ConcreteEdge = Color(0xFFC2C1BB)
    val Ink = Color(0xFF17191C)
    val InkWorn = Color(0xFF51555A)
    val AmberDeep = Color(0xFF8A5600)
}

@Immutable
data class SignalColors(val talk: Color, val onTalk: Color, val receive: Color, val onReceive: Color)

private val DarkSignals = SignalColors(Paint.Amber, Paint.OnAmber, Color(0xFF7FD8A2), Color(0xFF06301A))
private val LightSignals = SignalColors(Paint.Amber, Paint.OnAmber, Color(0xFF17683D), Color.White)
private val LocalSignals = staticCompositionLocalOf { DarkSignals }

private val Dark = darkColorScheme(
    primary = Paint.Amber, onPrimary = Paint.OnAmber,
    primaryContainer = Paint.AsphaltHigh, onPrimaryContainer = Paint.Line,
    secondary = Paint.LineWorn, onSecondary = Paint.Asphalt,
    secondaryContainer = Paint.AsphaltHigh, onSecondaryContainer = Paint.Line,
    tertiary = Color(0xFF7FD8A2), onTertiary = Color(0xFF06301A),
    background = Paint.Asphalt, onBackground = Paint.Line,
    surface = Paint.Asphalt, onSurface = Paint.Line,
    surfaceVariant = Paint.AsphaltRaised, onSurfaceVariant = Paint.LineWorn,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Paint.Asphalt, surfaceContainerLow = Paint.AsphaltRaised, surfaceContainer = Paint.AsphaltRaised,
    surfaceContainerHigh = Paint.AsphaltHigh, surfaceContainerHighest = Paint.AsphaltHigh,
    inverseSurface = Paint.Line, inverseOnSurface = Paint.Asphalt, inversePrimary = Paint.AmberDeep,
    outline = Color(0xFF7C828A), outlineVariant = Paint.Kerb,
    error = Color(0xFFFF9C8F), onError = Color(0xFF4A0A02), errorContainer = Color(0xFF3F1D19), onErrorContainer = Color(0xFFFFDAD4),
)

private val Light = lightColorScheme(
    primary = Paint.AmberDeep, onPrimary = Color.White,
    primaryContainer = Paint.ConcreteHigh, onPrimaryContainer = Paint.Ink,
    secondary = Paint.InkWorn, onSecondary = Color.White,
    secondaryContainer = Paint.ConcreteHigh, onSecondaryContainer = Paint.Ink,
    tertiary = Color(0xFF17683D), onTertiary = Color.White,
    background = Paint.Concrete, onBackground = Paint.Ink,
    surface = Paint.Concrete, onSurface = Paint.Ink,
    surfaceVariant = Paint.ConcreteRaised, onSurfaceVariant = Paint.InkWorn,
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Paint.ConcreteRaised, surfaceContainerLow = Paint.ConcreteRaised, surfaceContainer = Paint.ConcreteRaised,
    surfaceContainerHigh = Paint.ConcreteRaised, surfaceContainerHighest = Paint.ConcreteHigh,
    inverseSurface = Paint.Ink, inverseOnSurface = Paint.Concrete, inversePrimary = Paint.Amber,
    outline = Color(0xFF74787D), outlineVariant = Paint.ConcreteEdge,
    error = Color(0xFFA5281B), onError = Color.White, errorContainer = Color(0xFFFFE1DC), onErrorContainer = Color(0xFF410601),
)

/** Overpass is drawn after the lettering on highway signs, which was made to be read while moving. */
private val Overpass = FontFamily(
    Font(R.font.overpass_regular, FontWeight.Normal),
    Font(R.font.overpass_semibold, FontWeight.SemiBold),
    Font(R.font.overpass_bold, FontWeight.Bold),
    Font(R.font.overpass_extrabold, FontWeight.ExtraBold),
)

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
    TextStyle(fontFamily = Overpass, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = tracking.sp)

private val Type = Typography(
    displaySmall = style(36, 42, FontWeight.ExtraBold, -0.4),
    headlineLarge = style(32, 38, FontWeight.ExtraBold, -0.3),
    headlineMedium = style(27, 33, FontWeight.Bold, -0.2),
    headlineSmall = style(23, 29, FontWeight.Bold),
    titleLarge = style(21, 27, FontWeight.Bold),
    titleMedium = style(17, 23, FontWeight.SemiBold),
    titleSmall = style(15, 20, FontWeight.SemiBold),
    bodyLarge = style(17, 24),
    bodyMedium = style(15, 21),
    bodySmall = style(14, 19),
    labelLarge = style(16, 20, FontWeight.SemiBold),
    labelMedium = style(14, 18, FontWeight.SemiBold),
    labelSmall = style(13, 16, FontWeight.SemiBold),
)

/** Containers are gently rounded, controls a little tighter. Only the talk button is a circle. */
private val RoadShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    /** Smallest touch target. Bigger than Material's 48 dp because of gloves. */
    val touch = 56.dp
}

object RoadTheme {
    val signals: SignalColors @Composable get() = LocalSignals.current
}

@Composable
fun RoadLinkTheme(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSignals provides if (dark) DarkSignals else LightSignals) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, typography = Type, shapes = RoadShapes, content = content)
    }
}
