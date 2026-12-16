package app.tapedeck.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * TapeDeck's look: a cassette J-card, not a startup template.
 * Warm cream paper, charcoal ink, burnt-orange record accent, muted teal.
 * No gradients, no glass, no purple. Orange means "do it / recording".
 */
object TapeColors {
    val Paper = Color(0xFFF6EFE3)
    val PaperCard = Color(0xFFFFFBF2)
    val Ink = Color(0xFF23201C)
    val InkSoft = Color(0xFF5C554B)
    val Record = Color(0xFFD9531E)
    val Teal = Color(0xFF2F7A72)
    val Line = Color(0xFFE3D8C4)
    val TapeDark = Color(0xFF1D1A16)
    val Amber = Color(0xFFB7791F)
}

private val TapeScheme = lightColorScheme(
    primary = TapeColors.Record,
    onPrimary = Color.White,
    secondary = TapeColors.Teal,
    onSecondary = Color.White,
    background = TapeColors.Paper,
    onBackground = TapeColors.Ink,
    surface = TapeColors.PaperCard,
    onSurface = TapeColors.Ink,
    surfaceVariant = Color(0xFFF0E6D2),
    onSurfaceVariant = TapeColors.InkSoft,
    outline = TapeColors.Line,
    error = Color(0xFFB3261E),
)

private val TapeTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 34.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
    ),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        letterSpacing = 0.8.sp,
    ),
)

@Composable
fun TapeDeckTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TapeScheme,
        typography = TapeTypography,
        content = content,
    )
}
