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
import android.content.Context
import android.os.Build
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nova.downloader.core.Accent
import com.nova.downloader.core.ThemeMode

/** Nar ve fıstık. [accent]: dolgu düğmeler, [accentText]: vurgulu yazı ve ilerleme. [video], [image], [audio], [file]: her türün kendi rengi. */
@Immutable
data class NovaColors(
    val bg: Color, val surface: Color, val raised: Color, val line: Color, val text: Color, val muted: Color,
    val accent: Color, val onAccent: Color, val accentText: Color, val accentSoft: Color, val ok: Color, val warn: Color, val error: Color,
    val video: Color, val image: Color, val audio: Color, val file: Color, val dark: Boolean,
    /** Ana sayfadaki panonun üstü ve altı, üstündeki düğmenin rengi. */
    val heroLight: Color = NarLight, val heroDeep: Color = NarDeep, val spark: Color = Pistachio
)

/** Açık renkli kutuların üstündeki koyu yazı ve simge. */
val Ink = Color(0xFF1D0D14)
/** Nar renginin özgün tonları; diğer renkler bunlardan türetilir. */
val NarLight = Color(0xFFCB2850)
internal val NarDeep = Color(0xFF7E1035)
val Cream = Color(0xFFFFF1EA)
internal val Pistachio = Color(0xFFCBEE85)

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

/** Rengi çevirir ama parlaklığını korur; böylece yazıların okunurluğu her renkte aynı kalır. */
internal fun Color.turn(degrees: Float, saturation: Float = 1f): Color {
    if (degrees == 0f && saturation == 1f) return this
    val hsl = FloatArray(3).also { ColorUtils.colorToHSL(toArgb(), it) }
    hsl[0] = (hsl[0] + degrees + 360f) % 360f; hsl[1] = (hsl[1] * saturation).coerceIn(0f, 1f)
    val want = luminance(); var low = 0f; var high = 1f
    repeat(18) { hsl[2] = (low + high) / 2; if (Color(ColorUtils.HSLToColor(hsl)).luminance() < want) low = hsl[2] else high = hsl[2] }
    return Color(ColorUtils.HSLToColor(hsl))
}

/** [hero]: ana renk, [spark]: düğme rengi için dönüş açısı. */
private fun NovaColors.turned(hero: Float, spark: Float, soft: Float = 1f): NovaColors {
    fun Color.h() = turn(hero, soft)
    fun Color.s() = turn(spark, soft)
    // Koyu temada vurgu düğme renginden, açık temada ana renkten gelir.
    fun Color.a() = if (dark) s() else h()
    return copy(bg = bg.h(), surface = if (dark) surface.h() else surface, raised = raised.h(), line = line.h(), text = text.h(), muted = muted.h(), accent = accent.a(), onAccent = if (dark) onAccent.s() else onAccent, accentText = accentText.a(),
        accentSoft = accentSoft.a(), heroLight = heroLight.h(), heroDeep = heroDeep.h(), spark = this.spark.s())
}

private fun hue(c: Color) = FloatArray(3).also { ColorUtils.colorToHSL(c.toArgb(), it) }
val wallpaperColors get() = Build.VERSION.SDK_INT >= 31

fun novaColors(accent: Accent, dark: Boolean, context: Context): NovaColors {
    val base = if (dark) Dark else Light
    return when (accent) {
        Accent.NAR -> base
        Accent.DENIZ -> base.turned(-137f, -34f)
        Accent.ORMAN -> base.turned(172f, -32f)
        Accent.MURDUM -> base.turned(-68f, -118f)
        Accent.KEHRIBAR -> base.turned(36f, 90f)
        Accent.WALLPAPER -> if (!wallpaperColors) base else {
            val wall = hue(Color(context.getColor(android.R.color.system_accent1_500)))
            // Gri bir duvar kâğıdında renkler de sönük kalır.
            base.turned(wall[0] - hue(NarLight)[0], wall[0] - hue(Pistachio)[0], (wall[1] / .45f).coerceIn(.15f, 1f))
        }
    }
}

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
fun NovaTheme(mode: ThemeMode = ThemeMode.DARK, glass: Boolean = true, accent: Accent = Accent.NAR, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.DARK -> true; ThemeMode.LIGHT -> false; ThemeMode.SYSTEM -> isSystemInDarkTheme() }
    val context = LocalContext.current
    val c = remember(accent, dark, LocalConfiguration.current) { novaColors(accent, dark, context) }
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
