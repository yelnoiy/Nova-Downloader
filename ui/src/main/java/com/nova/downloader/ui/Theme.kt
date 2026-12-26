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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nova.downloader.core.ThemeMode

/** Nar ve fıstık. [accent]: dolgu düğmeler, [accentText]: vurgulu yazı ve ilerleme. [video], [image], [audio], [file]: her türün kendi rengi. */
@Immutable
data class NovaColors(
    val bg: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val muted: Color,
    val accent: Color, val onAccent: Color, val accentText: Color, val accentSoft: Color, val ok: Color, val warn: Color, val error: Color,
    val video: Color, val image: Color, val audio: Color, val file: Color, val dark: Boolean
)

/** Açık renkli kutuların üstündeki koyu yazı ve simge. */
val Ink = Color(0xFF1D0D14)
/** Ana sayfadaki nar panosunun renkleri; iki temada da aynıdır. */
val NarLight = Color(0xFFCB2850)
val NarDeep = Color(0xFF7E1035)
val Cream = Color(0xFFFFF1EA)
val Pistachio = Color(0xFFCBEE85)

private val Dark = NovaColors(
    bg = Color(0xFF140A0F), surface = Color(0xFF22131A), raised = Color(0xFF342029), line = Color(0xFF48303A), text = Color(0xFFFCF1F0), muted = Color(0xFFC4A8AF),
    accent = Pistachio, onAccent = Color(0xFF1C2607), accentText = Pistachio, accentSoft = Color(0xFF333C20), ok = Pistachio, warn = Color(0xFFFFC069), error = Color(0xFFFF9489),
    video = Color(0xFFFF93A8), image = Color(0xFFF8CB5F), audio = Color(0xFFC2B0FF), file = Color(0xFF8FD6E6), dark = true
)
private val Light = NovaColors(
    bg = Color(0xFFF8F1F1), surface = Color(0xFFFFFFFF), raised = Color(0xFFF2E4E6), line = Color(0xFFE4CFD4), text = Color(0xFF2A0F1A), muted = Color(0xFF7A5661),
    accent = Color(0xFFB91E47), onAccent = Color(0xFFFFFFFF), accentText = Color(0xFFA9173D), accentSoft = Color(0xFFFBDDE3), ok = Color(0xFF3C6B12), warn = Color(0xFF8A4B00), error = Color(0xFFB3261E),
    video = Color(0xFFFF9DB0), image = Color(0xFFF8CB5F), audio = Color(0xFFC2B0FF), file = Color(0xFF8FD6E6), dark = false
)

val LocalNova = staticCompositionLocalOf { Dark }
val nova: NovaColors @Composable get() = LocalNova.current

private val Type = Typography().let { d ->
    fun TextStyle.t(size: Int, line: Int, w: FontWeight, spacing: Double = 0.0) = copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = w, letterSpacing = spacing.sp)
    d.copy(
        headlineMedium = d.headlineMedium.t(31, 35, FontWeight.Black, -0.8),
        titleLarge = d.titleLarge.t(22, 27, FontWeight.ExtraBold, -0.4),
        titleMedium = d.titleMedium.t(17, 23, FontWeight.Bold, -0.2),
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
fun NovaTheme(mode: ThemeMode = ThemeMode.DARK, glass: Boolean = true, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> isSystemInDarkTheme() }
    val c = if (dark) Dark else Light
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = if (dark) c.accent else c.accentText, onPrimary = if (dark) c.onAccent else Color.White, primaryContainer = c.accentSoft, onPrimaryContainer = c.accentText, secondary = c.image,
        background = c.bg, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.raised, onSurfaceVariant = c.muted,
        surfaceContainer = c.surface, surfaceContainerHigh = c.raised, surfaceContainerHighest = c.raised, surfaceContainerLow = c.surface, surfaceContainerLowest = c.bg,
        outline = c.line, outlineVariant = c.line, error = c.error
    )
    CompositionLocalProvider(LocalNova provides c, LocalGlass provides glass) {
        MaterialTheme(scheme, Shapes(small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(28.dp)), Type, content)
    }
}
