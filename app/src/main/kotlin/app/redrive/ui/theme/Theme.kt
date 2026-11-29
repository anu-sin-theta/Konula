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
import androidx.compose.ui.unit.dp

/** Brand: indigo -> sky, the same gradient as the launcher icon. */
val Indigo = Color(0xFF4F46E5)
val Sky = Color(0xFF0EA5E9)
val BrandGradient = Brush.linearGradient(listOf(Indigo, Sky))

private val Light = lightColorScheme(
    primary = Indigo,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF0284C7),
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF082F49),
    tertiary = Color(0xFF0D9488),
    background = Color(0xFFF8FAFF),
    surface = Color(0xFFF8FAFF),
    surfaceVariant = Color(0xFFEEF1FB),
    surfaceContainerLow = Color(0xFFF1F4FD),
    surfaceContainer = Color(0xFFECEFFA),
    surfaceContainerHigh = Color(0xFFE6EAF7),
    onSurfaceVariant = Color(0xFF5B6275),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA5B4FC),
    onPrimary = Color(0xFF1E1B4B),
    primaryContainer = Color(0xFF3730A3),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF7DD3FC),
    secondaryContainer = Color(0xFF075985),
    onSecondaryContainer = Color(0xFFE0F2FE),
    tertiary = Color(0xFF5EEAD4),
    background = Color(0xFF0B0F1A),
    surface = Color(0xFF0B0F1A),
    surfaceVariant = Color(0xFF1A2030),
    surfaceContainerLow = Color(0xFF121726),
    surfaceContainer = Color(0xFF161C2C),
    surfaceContainerHigh = Color(0xFF1C2335),
    onSurfaceVariant = Color(0xFFA3AAC0),
)

@Composable
fun ReDriveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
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
