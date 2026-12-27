package com.ssingaram.radiotuner.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ssingaram.radiotuner.R

/** Console colours: grey enamel, dark display glass, amber lamps, and channel-strip knob caps by frequency. */
object Deck {
    val chassis = Color(0xFF1F2428)
    val panel = Color(0xFF2A3036)
    val raised = Color(0xFF39414A)
    val glass = Color(0xFF13171A)
    val line = Color(0xFF414A53)
    val text = Color(0xFFE9E6DD)
    val muted = Color(0xFFA3ACB4)
    val lamp = Color(0xFFF0B14A)
    val record = Color(0xFFE5584E)
    val trace = Color(0xFF6FC3B2)

    private val low = Color(0xFFC8935F)
    private val lowMid = Color(0xFF6A9EDC)
    private val highMid = Color(0xFF72BE7E)
    private val high = Color(0xFFE37368)
    fun cap(hz: Float) = when { hz < 180 -> low; hz < 900 -> lowMid; hz < 5000 -> highMid; else -> high }
}

val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal), Font(R.font.barlow_medium, FontWeight.Medium),
    Font(R.font.barlow_semibold, FontWeight.SemiBold), Font(R.font.barlow_bold, FontWeight.Bold),
)

private fun s(size: Int, line: Int, w: FontWeight = FontWeight.Normal) =
    TextStyle(fontFamily = Barlow, fontSize = size.sp, lineHeight = line.sp, fontWeight = w)

@Composable
fun DeckTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Deck.lamp, onPrimary = Deck.glass, primaryContainer = Deck.raised, onPrimaryContainer = Deck.text,
        secondary = Deck.trace, onSecondary = Deck.glass, secondaryContainer = Deck.raised, onSecondaryContainer = Deck.lamp,
        background = Deck.chassis, onBackground = Deck.text, surface = Deck.chassis, onSurface = Deck.text,
        surfaceVariant = Deck.panel, onSurfaceVariant = Deck.muted, surfaceContainerLowest = Deck.glass, surfaceContainerLow = Deck.panel,
        surfaceContainer = Deck.panel, surfaceContainerHigh = Deck.panel, surfaceContainerHighest = Deck.raised,
        outline = Deck.line, outlineVariant = Deck.line, error = Deck.record, onError = Deck.glass,
    ),
    typography = Typography(
        headlineLarge = s(34, 38, FontWeight.SemiBold), headlineMedium = s(28, 32, FontWeight.SemiBold), headlineSmall = s(24, 28, FontWeight.SemiBold),
        titleLarge = s(21, 26, FontWeight.SemiBold), titleMedium = s(18, 23, FontWeight.Medium), titleSmall = s(16, 20, FontWeight.Medium),
        bodyLarge = s(17, 23), bodyMedium = s(15, 20), bodySmall = s(14, 18),
        labelLarge = s(16, 20, FontWeight.SemiBold), labelMedium = s(14, 17, FontWeight.Medium), labelSmall = s(13, 16, FontWeight.Medium),
    ),
    shapes = Shapes(RoundedCornerShape(3.dp), RoundedCornerShape(5.dp), RoundedCornerShape(6.dp), RoundedCornerShape(8.dp), RoundedCornerShape(10.dp)),
    content = content,
)
