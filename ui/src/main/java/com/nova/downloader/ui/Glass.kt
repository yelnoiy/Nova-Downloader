package com.nova.downloader.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize

/** Cam görünümü açık mı. Kapalıyken yüzeyler düz renktir. */
val LocalGlass = staticCompositionLocalOf { true }
/** Ekranın altında yüzen çubukların kapladığı yer; içerik bunun altından geçer ama son satır üstünde biter. */
val LocalBottomSpace = compositionLocalOf { 0.dp }

/** Camın arkasında kalan içeriğin görüntüsü. */
@Stable
class Backdrop(internal val layer: GraphicsLayer) { internal var origin by mutableStateOf(Offset.Zero) }

@Composable
fun rememberBackdrop(): Backdrop { val l = rememberGraphicsLayer(); return remember(l) { Backdrop(l) } }

/** Bulanıklık Android 12, kırılma Android 13 ile gelir. Öncesinde çubuklar neredeyse opaktır. */
val glassSupported = Build.VERSION.SDK_INT >= 31

/** İçeriği çizerken [Backdrop] için de saklar. */
fun Modifier.backdropSource(b: Backdrop, on: Boolean): Modifier = onGloballyPositioned { b.origin = it.positionInRoot() }.drawWithContent {
    // Yazılım çizimi (ekranın bitmap kopyası gibi) katman kabul etmez.
    if (!on || !drawContext.canvas.nativeCanvas.isHardwareAccelerated) drawContent() else { b.layer.record { this@drawWithContent.drawContent() }; drawLayer(b.layer) }
}

/** Zemindeki iki yumuşak ışık; camın arkasında kırılacak renk verir. */
@Composable
fun Modifier.ambient(): Modifier {
    val c = nova; if (!LocalGlass.current) return background(c.bg)
    val warm = c.heroLight.copy(alpha = if (c.dark) .42f else .24f); val cool = (if (c.dark) c.spark else Color(0xFFF8CB5F)).copy(alpha = if (c.dark) .16f else .34f)
    return drawBehind {
        drawRect(c.bg)
        fun light(color: Color, x: Float, y: Float, r: Float) = drawRect(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), Offset(size.width * x, size.height * y), size.maxDimension * r))
        light(warm, 1.05f, .42f, .46f); light(cool, -.1f, .68f, .4f); light(warm, .7f, 1.08f, .4f)
    }
}

/** Kayan içerikteki kart: yarı saydam yüzey ve ışığı yakalayan ince kenar. */
@Composable
fun Modifier.glassCard(shape: Shape, color: Color = nova.surface): Modifier {
    if (!LocalGlass.current) return clip(shape).background(color)
    val dark = nova.dark
    return clip(shape).background(color.copy(alpha = color.alpha * if (dark) .66f else .84f)).glassRim(shape, if (dark) .22f else .95f, if (dark) .05f else .3f)
}

/** Üstten gelen ışık: sol üstte parlak, sağ altta hafif yansımalı kenar ve üstte ince parlama. */
fun Modifier.glassRim(shape: Shape, strength: Float, sheen: Float): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val rim = Brush.linearGradient(0f to Color.White.copy(alpha = strength), .38f to Color.White.copy(alpha = strength * .15f), .7f to Color.White.copy(alpha = strength * .08f), 1f to Color.White.copy(alpha = strength * .6f), start = Offset.Zero, end = Offset(size.width, size.height))
    val top = Brush.verticalGradient(listOf(Color.White.copy(alpha = sheen), Color.Transparent), endY = minOf(size.height, 64.dp.toPx()))
    val stroke = Stroke(2.dp.toPx())
    onDrawWithContent { drawOutline(outline, top); drawContent(); drawOutline(outline, rim, style = stroke) }
}

/** Alttaki sabit düğmenin arkasında içeriği yumuşakça söndürür. */
@Composable
fun Modifier.bottomFade(): Modifier = background(Brush.verticalGradient(0f to nova.bg.copy(alpha = 0f), .45f to nova.bg.copy(alpha = .8f), 1f to nova.bg.copy(alpha = .92f)))

/** Yüzen çubuk: arkasından geçen içeriği bulanıklaştırır, kenarlarında mercek gibi büker. */
@Composable
fun Modifier.liquidGlass(b: Backdrop, shape: Shape, radius: Dp, color: Color = nova.surface): Modifier {
    if (!LocalGlass.current) return clip(shape).background(color)
    val c = nova; val live = glassSupported
    val own = rememberGraphicsLayer()
    val at = remember { mutableStateOf(Offset.Zero) }
    val tint = color.copy(alpha = if (!live) .94f else if (c.dark) .56f else .6f)
    return onGloballyPositioned { at.value = it.positionInRoot() }.clip(shape).then(if (!live) Modifier else Modifier.drawWithCache {
        val r = radius.toPx().coerceAtMost(size.minDimension / 2)
        own.renderEffect = if (Build.VERSION.SDK_INT >= 31) glassEffect(size, r, density).asComposeRenderEffect() else null
        onDrawBehind {
            if (!drawContext.canvas.nativeCanvas.isHardwareAccelerated) { drawRect(c.bg); return@onDrawBehind }
            own.record(size = size.toIntSize()) { drawRect(c.bg); translate(b.origin.x - at.value.x, b.origin.y - at.value.y) { drawLayer(b.layer) } }
            drawLayer(own)
        }
    }).background(tint).glassRim(shape, if (c.dark) .42f else 1f, if (c.dark) .1f else .35f)
}

@RequiresApi(31)
private fun glassEffect(size: Size, radius: Float, density: Float): RenderEffect {
    val blur = RenderEffect.createBlurEffect(5 * density, 5 * density, Shader.TileMode.CLAMP)
    if (Build.VERSION.SDK_INT < 33) return blur
    return runCatching { RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(lens(size, radius, density), "content"), blur) }.getOrDefault(blur)
}

@RequiresApi(33)
internal fun lens(size: Size, radius: Float, density: Float) = RuntimeShader(LENS).apply {
    setFloatUniform("box", size.width, size.height); setFloatUniform("radius", radius); setFloatUniform("edge", EDGE * density); setFloatUniform("bend", BEND * density)
}

internal const val EDGE = 22f
internal const val BEND = 36f

/** Kenara yaklaştıkça görüntü içeri doğru bükülür, renkler hafifçe ayrılır ve canlanır. */
internal const val LENS = """
uniform shader content;
uniform float2 box;
uniform float radius;
uniform float edge;
uniform float bend;
float inside(float2 p) {
    float2 q = abs(p) - box * 0.5 + radius;
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0))) - radius;
}
half4 main(float2 c) {
    float2 p = c - box * 0.5;
    float t = clamp(1.0 + inside(p) / edge, 0.0, 1.0);
    float2 g = float2(inside(p + float2(1.0, 0.0)) - inside(p - float2(1.0, 0.0)), inside(p + float2(0.0, 1.0)) - inside(p - float2(0.0, 1.0)));
    float2 o = -g / max(length(g), 0.001) * (1.0 - sqrt(max(1.0 - t * t, 0.0))) * bend;
    half4 m = content.eval(c + o);
    half3 k = half3(content.eval(c + o * 1.06).r, m.g, content.eval(c + o * 0.94).b);
    half l = dot(k, half3(0.299, 0.587, 0.114));
    return half4(clamp(mix(half3(l), k, 1.35), half3(0.0), half3(1.0)), 1.0);
}
"""

/** Seçili sekmenin damlası: iki kenarı ayrı hızda gider, yer değiştirirken uzayıp toplanır. */
fun DrawScope.droplet(left: Float, right: Float, color: Color, glass: Boolean) {
    val r = CornerRadius(size.height / 2); val box = Size((right - left).coerceAtLeast(1f), size.height)
    drawRoundRect(color, Offset(left, 0f), box, r)
    if (glass) drawRoundRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = .38f), Color.White.copy(alpha = .04f))), Offset(left + 1.dp.toPx(), 1.dp.toPx()), Size(box.width - 2.dp.toPx(), box.height - 2.dp.toPx()), r, style = Stroke(1.5.dp.toPx()))
}
