package app.redrive.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp

/**
 * Palette: white surfaces, soft blue-tinted greys, deep navy text, and one clear blue. The only other
 * colour is the retro orange of the pixel "re" in the wordmark.
 */
val Accent = Color(0xFF1B6EF3)          // primary blue
val AccentDark = Color(0xFF6BA6FF)      // the same blue, lifted for dark mode
val Navy = Color(0xFF0E1A2E)            // text on white
val RetroOrange = Color(0xFFFF6A1A)     // wordmark only

/** Kept for small badges: a flat blue now, not a gradient. */
val BrandGradient: Brush = SolidColor(Accent)

private val Light = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3EDFF),
    onPrimaryContainer = Color(0xFF0B3C91),
    secondary = Color(0xFF3B6FD0),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEAF1FE),
    onSecondaryContainer = Color(0xFF0B3C91),
    tertiary = Accent,
    background = Color.White,
    onBackground = Navy,
    surface = Color.White,
    onSurface = Navy,
    surfaceVariant = Color(0xFFEEF3FA),
    onSurfaceVariant = Color(0xFF5A6B85),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF6F9FE),
    surfaceContainer = Color(0xFFF0F5FC),
    surfaceContainerHigh = Color(0xFFE9F0FA),
    surfaceContainerHighest = Color(0xFFE0E9F6),
    outline = Color(0xFFC5D2E6),
    outlineVariant = Color(0xFFDCE5F2),
)

private val Dark = darkColorScheme(
    primary = AccentDark,
    onPrimary = Color(0xFF06214F),
    primaryContainer = Color(0xFF143A78),
    onPrimaryContainer = Color(0xFFD9E7FF),
    secondary = Color(0xFF9DBBF0),
    onSecondary = Color(0xFF0A2552),
    secondaryContainer = Color(0xFF16294A),
    onSecondaryContainer = Color(0xFFD9E7FF),
    tertiary = AccentDark,
    background = Color(0xFF0B111B),
    onBackground = Color(0xFFE6ECF6),
    surface = Color(0xFF0B111B),
    onSurface = Color(0xFFE6ECF6),
    surfaceVariant = Color(0xFF172131),
    onSurfaceVariant = Color(0xFF97A6BD),
    surfaceContainerLowest = Color(0xFF070B12),
    surfaceContainerLow = Color(0xFF101826),
    surfaceContainer = Color(0xFF131C2B),
    surfaceContainerHigh = Color(0xFF1A2536),
    surfaceContainerHighest = Color(0xFF223046),
    outline = Color(0xFF30415A),
    outlineVariant = Color(0xFF24334A),
)

/** [mode]: "light" (default), "dark", or "system". */
@Composable
fun ReDriveTheme(mode: String = "light", content: @Composable () -> Unit) {
    val dark = when (mode) { "dark" -> true; "system" -> isSystemInDarkTheme(); else -> false }
    // Status/navigation bar icons must contrast with the theme, which may differ from the phone's own setting.
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(8.dp),
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
            extraLarge = RoundedCornerShape(32.dp),
        ),
        content = content,
    )
}

/** Wordmark type (SIL OFL, Google Fonts, subset to basic Latin): Press Start 2P pixels + Syne ExtraBold. */
val Pixel = androidx.compose.ui.text.font.FontFamily(
    androidx.compose.ui.text.font.Font(app.redrive.R.font.pixel, androidx.compose.ui.text.font.FontWeight.Normal)
)
val DisplayWide = androidx.compose.ui.text.font.FontFamily(
    androidx.compose.ui.text.font.Font(app.redrive.R.font.display_wide, androidx.compose.ui.text.font.FontWeight.ExtraBold)
)
