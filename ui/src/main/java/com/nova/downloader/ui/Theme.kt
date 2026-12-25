package com.nova.downloader.ui

import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nova.downloader.core.ThemeMode

/** Hasır sarısı dolgu, mürekkep yazı. [video], [image], [audio]: her türün kendi rengi. */
@Immutable
data class NovaColors(
    val bg: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val muted: Color,
    val accent: Color, val onAccent: Color, val accentText: Color, val accentSoft: Color, val ok: Color, val warn: Color, val error: Color,
    val video: Color, val image: Color, val audio: Color, val dark: Boolean
)

val Ink = Color(0xFF0B1A1C)
val Straw = Color(0xFFFFC531)
val StrawShade = Color(0xFFE5A91A)

private val Dark = NovaColors(
    bg = Ink, surface = Color(0xFF13282B), raised = Color(0xFF1D383B), line = Color(0xFF2A494C), text = Color(0xFFF2F6F1), muted = Color(0xFF9DB6B4),
    accent = Straw, onAccent = Ink, accentText = Straw, accentSoft = Color(0xFF3A3315), ok = Color(0xFF6FDC9C), warn = Color(0xFFFFB05C), error = Color(0xFFFF8A7A),
    video = Color(0xFFFF8C6B), image = Color(0xFF63D2C6), audio = Color(0xFFB9C7FF), dark = true
)
private val Light = NovaColors(
    bg = Color(0xFFE8F0EF), surface = Color(0xFFFFFFFF), raised = Color(0xFFD9E5E3), line = Color(0xFFC3D3D1), text = Ink, muted = Color(0xFF4A6462),
    accent = Straw, onAccent = Ink, accentText = Color(0xFF0B5A57), accentSoft = Color(0xFFFFEDBE), ok = Color(0xFF10693C), warn = Color(0xFF8A4B00), error = Color(0xFFB3301E),
    video = Color(0xFFFF8C6B), image = Color(0xFF63D2C6), audio = Color(0xFFB9C7FF), dark = false
)

val LocalNova = staticCompositionLocalOf { Dark }
val nova: NovaColors @Composable get() = LocalNova.current

/** Başlıklar: telefonun kendi dar yazı tipi. Bulunmazsa sistem yazı tipine düşer. */
private val Narrow = FontFamily(Font(DeviceFontFamilyName("sans-serif-condensed"), FontWeight.Bold))

private val Type = Typography().let { d ->
    fun TextStyle.t(size: Int, line: Int, w: FontWeight, spacing: Double = 0.0) = copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = w, letterSpacing = spacing.sp)
    d.copy(
        headlineMedium = d.headlineMedium.t(32, 36, FontWeight.Bold).copy(fontFamily = Narrow),
        titleLarge = d.titleLarge.t(24, 28, FontWeight.Bold).copy(fontFamily = Narrow),
        titleMedium = d.titleMedium.t(19, 24, FontWeight.Bold).copy(fontFamily = Narrow),
        titleSmall = d.titleSmall.t(14, 20, FontWeight.SemiBold),
        bodyLarge = d.bodyLarge.t(16, 23, FontWeight.Normal),
        bodyMedium = d.bodyMedium.t(14, 20, FontWeight.Normal),
        bodySmall = d.bodySmall.t(12, 17, FontWeight.Normal),
        labelLarge = d.labelLarge.t(16, 20, FontWeight.Bold),
        labelMedium = d.labelMedium.t(12, 16, FontWeight.Medium),
        labelSmall = d.labelSmall.t(11, 14, FontWeight.Medium)
    )
}

@Composable
fun NovaTheme(mode: ThemeMode = ThemeMode.DARK, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> isSystemInDarkTheme() }
    val c = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = if (dark) c.accent else c.accentText, onPrimary = if (dark) c.onAccent else Color.White, primaryContainer = c.accentSoft, onPrimaryContainer = c.accentText, secondary = c.image,
        background = c.bg, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.raised, onSurfaceVariant = c.muted,
        surfaceContainer = c.surface, surfaceContainerHigh = c.raised, surfaceContainerHighest = c.raised, surfaceContainerLow = c.surface, surfaceContainerLowest = c.bg,
        outline = c.line, outlineVariant = c.line, error = c.error
    )
    CompositionLocalProvider(LocalNova provides c) {
        MaterialTheme(scheme, Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)), Type, content)
    }
}
