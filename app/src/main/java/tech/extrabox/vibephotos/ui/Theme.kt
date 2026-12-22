package tech.extrabox.vibephotos.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The indigo and lavender the Vibe apps share. */
object Vibe {
    val Indigo = Color(0xFF1E1B3A)
    val Lavender = Color(0xFFC2C7FF)
}

private val Dark = darkColorScheme(
    primary = Vibe.Lavender,
    onPrimary = Vibe.Indigo,
    primaryContainer = Color(0xFF3A3570),
    onPrimaryContainer = Color(0xFFE4E5FF),
    secondary = Color(0xFFA9A5D6),
    onSecondary = Vibe.Indigo,
    secondaryContainer = Color(0xFF2C2852),
    onSecondaryContainer = Color(0xFFE4E5FF),
    background = Color(0xFF0F0D1F),
    onBackground = Color(0xFFF1F0FC),
    surface = Color(0xFF0F0D1F),
    onSurface = Color(0xFFF1F0FC),
    surfaceVariant = Color(0xFF262247),
    onSurfaceVariant = Color(0xFFB1AED0),
    surfaceContainerLowest = Color(0xFF0A0917),
    surfaceContainerLow = Color(0xFF17142B),
    surfaceContainer = Vibe.Indigo,
    surfaceContainerHigh = Color(0xFF27234A),
    surfaceContainerHighest = Color(0xFF312C5B),
    outline = Color(0xFF6C6893),
    outlineVariant = Color(0xFF35315A),
    error = Color(0xFFFFB3AE),
    onError = Color(0xFF5B0F12),
)

private val Light = lightColorScheme(
    primary = Color(0xFF4B47A8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1E2FF),
    onPrimaryContainer = Vibe.Indigo,
    secondary = Color(0xFF5F5B86),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E5F8),
    onSecondaryContainer = Vibe.Indigo,
    background = Color(0xFFF7F6FF),
    onBackground = Vibe.Indigo,
    surface = Color(0xFFF7F6FF),
    onSurface = Vibe.Indigo,
    surfaceVariant = Color(0xFFE6E4F5),
    onSurfaceVariant = Color(0xFF5F5B7D),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F0FC),
    surfaceContainer = Color(0xFFEBE9FA),
    surfaceContainerHigh = Color(0xFFE4E2F6),
    surfaceContainerHighest = Color(0xFFDCDAF1),
    outline = Color(0xFF86829F),
    outlineVariant = Color(0xFFD0CDE6),
)

private val Type = Typography().run {
    copy(
        displaySmall = TextStyle(
            fontSize = 34.sp,
            lineHeight = 38.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.02).em,
        ),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    )
}

@Composable
fun VibeTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (dark) Dark else Light
    MaterialTheme(colorScheme = colors, typography = Type) {
        CompositionLocalProvider(LocalContentColor provides colors.onBackground, content = content)
    }
}
