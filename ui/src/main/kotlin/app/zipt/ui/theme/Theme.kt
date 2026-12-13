package app.zipt.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Cores da marca, tiradas do ícone: ciano, azul, índigo e violeta. */
object Brand {
    val Cyan = Color(0xFF22D3EE)
    val Sky = Color(0xFF38BDF8)
    val Blue = Color(0xFF2563EB)
    val Indigo = Color(0xFF4F46E5)
    val Violet = Color(0xFF7C3AED)
    val Purple = Color(0xFFA855F7)
    val Magenta = Color(0xFFD946EF)
    val Navy = Color(0xFF0B1240)
    val Green = Color(0xFF10B981)
    val Amber = Color(0xFFF59E0B)
    val Red = Color(0xFFEF4444)
    val Slate = Color(0xFF64748B)

    val gradient = Brush.linearGradient(listOf(Cyan, Blue, Violet))
    val heroGradient = Brush.linearGradient(listOf(Color(0xFF0A3FD6), Color(0xFF3B1FC2), Color(0xFF7A1FD8)))
    val progressGradient = Brush.horizontalGradient(listOf(Cyan, Blue, Purple))
}

@Immutable
data class ZiptColors(
    val isDark: Boolean,
    val card: Color,
    val cardBorder: Color,
    val muted: Color,
    val track: Color,
)

val LocalZiptColors = staticCompositionLocalOf { ZiptColors(true, Color.Black, Color.Black, Color.Gray, Color.DarkGray) }

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF5B8CFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF16245E),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Brand.Cyan,
    onSecondary = Color(0xFF00222A),
    secondaryContainer = Color(0xFF0B3446),
    onSecondaryContainer = Color(0xFFCFF7FF),
    tertiary = Brand.Purple,
    background = Color(0xFF060A1C),
    onBackground = Color(0xFFE6E9F5),
    surface = Color(0xFF0A1028),
    onSurface = Color(0xFFE6E9F5),
    surfaceVariant = Color(0xFF151D3D),
    onSurfaceVariant = Color(0xFFA3ACCB),
    surfaceContainer = Color(0xFF0D1430),
    surfaceContainerHigh = Color(0xFF131B3B),
    surfaceContainerHighest = Color(0xFF1B2448),
    outline = Color(0xFF34406A),
    outlineVariant = Color(0xFF1F2850),
    error = Color(0xFFF87171),
    onError = Color(0xFF2B0000),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF2156E8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1E9FF),
    onPrimaryContainer = Color(0xFF0B1E66),
    secondary = Color(0xFF0891B2),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5F6FD),
    onSecondaryContainer = Color(0xFF003543),
    tertiary = Color(0xFF7C3AED),
    background = Color(0xFFF3F6FD),
    onBackground = Color(0xFF111733),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111733),
    surfaceVariant = Color(0xFFE9EDF8),
    onSurfaceVariant = Color(0xFF535C7D),
    surfaceContainer = Color(0xFFEDF1FB),
    surfaceContainerHigh = Color(0xFFE6EBF7),
    surfaceContainerHighest = Color(0xFFDDE3F3),
    outline = Color(0xFFC1C8DD),
    outlineVariant = Color(0xFFDDE2F0),
    error = Color(0xFFDC2626),
    onError = Color.White,
)

private val base = Typography()
private val ZiptTypography = Typography(
    displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    labelMedium = base.labelMedium.copy(fontWeight = FontWeight.Medium),
)

@Composable
fun ZiptTheme(dark: Boolean, content: @Composable () -> Unit) {
    val extra = if (dark) {
        ZiptColors(true, Color(0xFF0C1331), Color(0xFF1C2652), Color(0xFF8C95B8), Color(0xFF1D2650))
    } else {
        ZiptColors(false, Color.White, Color(0xFFE0E5F2), Color(0xFF69708F), Color(0xFFE3E8F4))
    }
    CompositionLocalProvider(LocalZiptColors provides extra) {
        MaterialTheme(colorScheme = if (dark) DarkScheme else LightScheme, typography = ZiptTypography, content = content)
    }
}

val MonoNumbers = TextStyle(fontFeatureSettings = "tnum")
