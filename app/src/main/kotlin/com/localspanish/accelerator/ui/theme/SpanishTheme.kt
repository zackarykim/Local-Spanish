package com.localspanish.accelerator.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ┌─────────────────────────────────────────────────────────────────────┐
// │  Duolingo-inspired vibrant dark palette                             │
// └─────────────────────────────────────────────────────────────────────┘
val CanvasBackground = Color(0xFF11161D)      // deep slate-navy (warmer than flat black)
val SurfaceContainerLow = Color(0xFF1B232E)   // primary cards
val SurfaceContainerHigh = Color(0xFF242E3B)  // elevated hero cards / active segments
val SurfaceContainerHighest = Color(0xFF2E3A4A)// modal sheets
val OutlineSubtle = Color(0xFF2A3544)          // crisp 1.dp card borders
val OutlineStrong = Color(0xFF3A4756)          // 2.dp tactile borders
val BottomLip = Color(0xFF0D1218)              // darker bottom lip for pressed look
val ScrimDark = Color.Black.copy(alpha = 0.50f)

// Primary Action / Mastery Green (#58CC02 / lip #46A302)
val SuccessEmerald = Color(0xFF58CC02)
val SuccessEmeraldLip = Color(0xFF46A302)
// Audio / Listening Sky Blue (#1CB0F6 / lip #1899D6)
val AccentSecondary = Color(0xFF1CB0F6)
val AccentSecondaryLip = Color(0xFF1899D6)
// Streak / XP Gold-Amber (#FF9600 / lip #CC7800)
val AccentPrimary = Color(0xFFFF9600)
val AccentPrimaryLip = Color(0xFFCC7800)
val AccentPrimaryGlow = AccentPrimary.copy(alpha = 0.14f)   // soft radial glow container
// Gentle Correction / Try-Again Coral (#FF4B4B / lip #EA2B2B)
val DangerRed = Color(0xFFFF4B4B)
val DangerRedLip = Color(0xFFEA2B2B)
// Crisp off-white text
val TextPrimary = Color(0xFFF7F9FC)
val TextSecondary = Color(0xFF94A3B8)

// ── Backwards-compatible aliases for existing screens ──
val OledCanvas = CanvasBackground
val ElevatedCard = SurfaceContainerLow
val AmberAccent = AccentPrimary
val EmeraldAccent = SuccessEmerald
val OffWhiteText = TextPrimary
val MutedText = TextSecondary
val SubtleBorder = OutlineSubtle

val SpanishColorScheme = darkColorScheme(
    background = CanvasBackground,
    surface = CanvasBackground,
    surfaceVariant = SurfaceContainerLow,
    primary = AccentPrimary,
    onPrimary = Color(0xFF111111),
    secondary = AccentSecondary,
    onSecondary = Color(0xFF07130E),
    tertiary = SuccessEmerald,
    onTertiary = Color(0xFF07130E),
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    onSurfaceVariant = TextSecondary,
    outline = OutlineSubtle,
    outlineVariant = OutlineStrong,
    error = DangerRed,
    onError = Color.White,
    scrim = ScrimDark
)

val SpanishTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 25.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
        lineHeight = 34.sp
    ),
    titleMedium = TextStyle(
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 16.sp,
        color = TextPrimary,
        lineHeight = 24.sp
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        color = TextSecondary,
        lineHeight = 20.sp
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary
    )
)

val TabularNumbers = TextStyle(
    fontSize = 14.sp,
    fontWeight = FontWeight.Medium,
    color = TextPrimary,
    fontFeatureSettings = "tnum"
)

@Composable
fun SpanishTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SpanishColorScheme,
        typography = SpanishTypography,
        content = content
    )
}

val ThumbZoneMinHeight = 52.dp
const val PrimaryControlsBottomFraction = 0.45f
val BottomLipThickness = 4.dp
