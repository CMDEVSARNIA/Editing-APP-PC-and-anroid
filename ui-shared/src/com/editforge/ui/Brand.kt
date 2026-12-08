package com.editforge.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Brand tokens from design/brand-sheet.png. Shared by the Android and Windows apps.
val EmberTop = Color(0xFFFFB547)
val EmberBottom = Color(0xFFF2501D)
val Ember = Color(0xFFFF6A2B)
val HotA = Color(0xFFFFF6D6)
val HotB = Color(0xFFFFC24D)
val Coral = Color(0xFFFE624C)
val Spark = Color(0xFFFFD27A)
val Teal = Color(0xFF3DD6C6)
val Night = Color(0xFF101318)
val NightLow = Color(0xFF151920)
val NightCard = Color(0xFF1B2029)
val NightRaised = Color(0xFF242A35)
val NightTop = Color(0xFF2B303B)
val Snow = Color(0xFFF3F3F6)
val Mist = Color(0xFFA6A5B6)
val Line = Color(0xFF2E3440)
val Ink = Color(0xFF1A1410)

val EmberBrush = Brush.verticalGradient(listOf(EmberTop, EmberBottom))
val HotBrush = Brush.linearGradient(listOf(HotA, HotB))

private val scheme = darkColorScheme(
    primary = Ember,
    onPrimary = Ink,
    primaryContainer = Color(0xFF3D2216),
    onPrimaryContainer = Color(0xFFFFDCC8),
    secondary = Spark,
    onSecondary = Ink,
    tertiary = Teal,
    background = Night,
    onBackground = Snow,
    surface = Night,
    onSurface = Snow,
    surfaceVariant = NightRaised,
    onSurfaceVariant = Mist,
    surfaceContainerLowest = Color(0xFF0C0E12),
    surfaceContainerLow = NightLow,
    surfaceContainer = NightCard,
    surfaceContainerHigh = NightRaised,
    surfaceContainerHighest = NightTop,
    outline = Line,
    outlineVariant = Color(0xFF232832),
    error = Color(0xFFFF5C7A),
)

private fun typography(f: FontFamily): Typography {
    fun t(size: Int, w: FontWeight, line: Int) = TextStyle(fontFamily = f, fontWeight = w, fontSize = size.sp, lineHeight = line.sp)
    return Typography(
        headlineLarge = t(32, FontWeight.Bold, 38),
        headlineMedium = t(26, FontWeight.Bold, 32),
        headlineSmall = t(22, FontWeight.Bold, 28),
        titleLarge = t(20, FontWeight.SemiBold, 26),
        titleMedium = t(16, FontWeight.SemiBold, 22),
        titleSmall = t(14, FontWeight.SemiBold, 20),
        bodyLarge = t(16, FontWeight.Normal, 22),
        bodyMedium = t(14, FontWeight.Normal, 20),
        bodySmall = t(12, FontWeight.Normal, 16),
        labelLarge = t(14, FontWeight.SemiBold, 18),
        labelMedium = t(12, FontWeight.SemiBold, 16),
        labelSmall = t(11, FontWeight.SemiBold, 14),
    )
}

/** Dark-only, like ClipForge and CarForge. [font] is Outfit, loaded the platform's way. */
@Composable
fun EditForgeTheme(font: FontFamily, content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, typography = typography(font)) {
        // Text outside a Surface would otherwise default to black.
        CompositionLocalProvider(LocalContentColor provides Snow, LocalTextStyle provides typography(font).bodyMedium, content = content)
    }

fun formatTime(us: Long, withFrames: Boolean = false, fps: Int = 30): String {
    val totalMs = us / 1000
    val m = totalMs / 60_000
    val s = (totalMs / 1000) % 60
    if (!withFrames) return "%d:%02d".format(m, s)
    val f = ((totalMs % 1000) * fps / 1000)
    return "%02d:%02d:%02d".format(m, s, f)
}
