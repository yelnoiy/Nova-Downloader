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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nova.downloader.core.ThemeMode

@Immutable
data class NovaColors(
    val bg: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val muted: Color,
    val accent: Color, val accentText: Color, val accentSoft: Color, val indigo: Color, val ok: Color, val warn: Color, val error: Color, val dark: Boolean
) {
    val brand: Brush get() = Brush.linearGradient(listOf(accent, indigo))
}

private val Dark = NovaColors(
    bg = Color(0xFF0A0B0F), surface = Color(0xFF13151B), raised = Color(0xFF1C1F28), line = Color(0xFF282C38), text = Color(0xFFEDEFF5), muted = Color(0xFF9CA3B4),
    accent = Color(0xFF6E4BFF), accentText = Color(0xFFAA97FF), accentSoft = Color(0xFF211B42), indigo = Color(0xFF3F5BF6), ok = Color(0xFF45D6A3), warn = Color(0xFFFFBE5C), error = Color(0xFFFF7B83), dark = true
)
private val Light = NovaColors(
    bg = Color(0xFFF4F5F9), surface = Color(0xFFFFFFFF), raised = Color(0xFFECEEF5), line = Color(0xFFDDE0EA), text = Color(0xFF13151B), muted = Color(0xFF596072),
    accent = Color(0xFF5B39F0), accentText = Color(0xFF4F2FDB), accentSoft = Color(0xFFE9E4FF), indigo = Color(0xFF3450E0), ok = Color(0xFF0B7A55), warn = Color(0xFF8F5A00), error = Color(0xFFC0303B), dark = false
)

val LocalNova = staticCompositionLocalOf { Dark }
val nova: NovaColors @Composable get() = LocalNova.current

private val Type = Typography().let { d ->
    fun TextStyle.t(size: Int, line: Int, w: FontWeight, spacing: Double = 0.0) = copy(fontSize = size.sp, lineHeight = line.sp, fontWeight = w, letterSpacing = spacing.sp)
    d.copy(
        headlineMedium = d.headlineMedium.t(26, 32, FontWeight.Bold, -0.5),
        titleLarge = d.titleLarge.t(20, 26, FontWeight.Bold, -0.3),
        titleMedium = d.titleMedium.t(16, 22, FontWeight.SemiBold, -0.1),
        titleSmall = d.titleSmall.t(14, 20, FontWeight.SemiBold),
        bodyLarge = d.bodyLarge.t(16, 23, FontWeight.Normal),
        bodyMedium = d.bodyMedium.t(14, 20, FontWeight.Normal),
        bodySmall = d.bodySmall.t(12, 17, FontWeight.Normal),
        labelLarge = d.labelLarge.t(15, 20, FontWeight.SemiBold),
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
        primary = c.accent, onPrimary = Color.White, primaryContainer = c.accentSoft, onPrimaryContainer = c.accentText, secondary = c.indigo,
        background = c.bg, onBackground = c.text, surface = c.surface, onSurface = c.text, surfaceVariant = c.raised, onSurfaceVariant = c.muted,
        surfaceContainer = c.surface, surfaceContainerHigh = c.raised, surfaceContainerHighest = c.raised, surfaceContainerLow = c.surface, surfaceContainerLowest = c.bg,
        outline = c.line, outlineVariant = c.line, error = c.error
    )
    CompositionLocalProvider(LocalNova provides c) {
        MaterialTheme(scheme, Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)), Type, content)
    }
}
