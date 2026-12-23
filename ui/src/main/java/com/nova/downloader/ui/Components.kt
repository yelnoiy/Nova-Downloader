package com.nova.downloader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.nova.downloader.core.MediaKind

val CardShape = RoundedCornerShape(14.dp)
val ControlShape = RoundedCornerShape(10.dp)

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, padding: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.clip(CardShape).background(nova.surface).border(1.dp, nova.line, CardShape)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(padding), content = content)
}

@Composable
fun ScreenHeader(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconBtn(NovaIcons.Back, "Geri", onBack)
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = nova.text)
        trailing()
    }
}

/** Basınca hafifçe küçülen ana düğme. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, loading: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "basış")
    val active = enabled && !loading
    Row(
        modifier.scale(scale).heightIn(min = 50.dp).clip(ControlShape)
            .then(if (active || loading) Modifier.background(nova.brand) else Modifier.background(nova.raised))
            .clickable(source, null, active, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically
    ) {
        val tint = if (active || loading) Color.White else nova.muted
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), Color.White, 2.dp) else icon?.let { Icon(it, null, Modifier.size(20.dp), tint) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, danger: Boolean = false) {
    val color = if (!enabled) nova.muted else if (danger) nova.error else nova.text
    Row(
        modifier.heightIn(min = 48.dp).clip(ControlShape).background(nova.raised).border(1.dp, nova.line, ControlShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically
    ) {
        icon?.let { Icon(it, null, Modifier.size(18.dp), color) }
        Text(text, style = MaterialTheme.typography.titleSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun IconBtn(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = nova.text, badge: Int = 0) {
    Box(modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label }, Alignment.Center) {
        Icon(icon, null, Modifier.size(22.dp), if (enabled) tint else nova.muted.copy(alpha = .5f))
        if (badge > 0) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).heightIn(min = 16.dp).widthIn(min = 16.dp).clip(CircleShape).background(nova.accent).padding(horizontal = 4.dp), Alignment.Center) {
            Text(if (badge > 99) "99+" else "$badge", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }
    }
}

@Composable
fun UrlField(value: String, onChange: (String) -> Unit, onPaste: () -> Unit, onGo: () -> Unit, modifier: Modifier = Modifier, hint: String = "Bağlantıyı buraya yapıştır") {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).clip(ControlShape).background(nova.bg).border(1.dp, nova.line, ControlShape).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(NovaIcons.Link, null, Modifier.size(20.dp), nova.muted)
        BasicTextField(
            value, onChange, Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 14.dp).semantics { contentDescription = "Bağlantı" },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = nova.text), cursorBrush = SolidColor(nova.accentText), maxLines = 3,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { onGo() }),
            decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyLarge, color = nova.muted); inner() } }
        )
        if (value.isEmpty()) IconBtn(NovaIcons.Paste, "Panodan yapıştır", onPaste, tint = nova.accentText) else IconBtn(NovaIcons.Close, "Temizle", { onChange("") }, tint = nova.muted)
    }
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    val bg by animateColorAsState(if (selected) nova.accentSoft else nova.surface, label = "seçim")
    val fg = if (selected) nova.accentText else nova.muted
    Row(modifier.heightIn(min = 40.dp).clip(ControlShape).background(bg).border(1.dp, if (selected) nova.accentText.copy(alpha = .6f) else nova.line, ControlShape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 13.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(16.dp), fg) }
        Text(text, style = MaterialTheme.typography.titleSmall, color = if (selected) nova.accentText else nova.text, maxLines = 1)
    }
}

/** Yan yana iki-üç seçenek için kayan vurgu. */
@Composable
fun Segments(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val at by animateFloatAsState(selected.toFloat(), tween(220), label = "sekme")
    val accent = nova.accentSoft
    Row(modifier.fillMaxWidth().clip(ControlShape).background(nova.surface).border(1.dp, nova.line, ControlShape)) {
        Box(Modifier.fillMaxWidth()) {
            Canvas(Modifier.matchParentSize()) {
                val w = size.width / options.size; val p = 4.dp.toPx()
                drawRoundRect(accent, Offset(w * at + p, p), Size(w - 2 * p, size.height - 2 * p), CornerRadius(8.dp.toPx()))
            }
            Row { options.forEachIndexed { i, o ->
                Box(Modifier.weight(1f).heightIn(min = 46.dp).selectable(i == selected, role = Role.Tab) { onSelect(i) }, Alignment.Center) {
                    Text(o, style = MaterialTheme.typography.titleSmall, color = if (i == selected) nova.accentText else nova.muted, maxLines = 1)
                }
            } }
        }
    }
}

@Composable
fun Tag(text: String, modifier: Modifier = Modifier, color: Color = nova.muted) {
    Text(text, modifier.clip(RoundedCornerShape(5.dp)).background(color.copy(alpha = .14f)).padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
}

/** İlerleme bilinmiyorsa kayan parça gösterir. */
@Composable
fun NovaProgress(fraction: Float?, modifier: Modifier = Modifier, color: Color? = null) {
    val track = nova.raised
    val brush = color?.let { SolidColor(it) } ?: nova.brand
    if (fraction != null) {
        val f by animateFloatAsState(fraction, tween(400, easing = LinearEasing), label = "ilerleme")
        Canvas(modifier.fillMaxWidth().height(6.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = r)
            if (f > 0) drawRoundRect(brush, size = Size((size.width * f).coerceAtLeast(size.height), size.height), cornerRadius = r)
        }
    } else {
        val x by rememberInfiniteTransition(label = "belirsiz").animateFloat(-0.3f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Restart), label = "belirsiz")
        Canvas(modifier.fillMaxWidth().height(6.dp).clip(CircleShape).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
            drawRect(track)
            drawRoundRect(brush, Offset(size.width * x, 0f), Size(size.width * .3f, size.height), CornerRadius(size.height / 2))
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(34.dp), nova.accentText)
        Text(title, style = MaterialTheme.typography.titleMedium, color = nova.text)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = nova.muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        action()
    }
}

@Composable
fun Notice(text: String, modifier: Modifier = Modifier, color: Color = nova.error, icon: ImageVector = NovaIcons.Alert, action: @Composable (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().clip(CardShape).background(color.copy(alpha = .1f)).border(BorderStroke(1.dp, color.copy(alpha = .35f)), CardShape).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(20.dp), color)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = nova.text)
        }
        action?.invoke()
    }
}

fun MediaKind.icon(): ImageVector = when (this) {
    MediaKind.VIDEO -> NovaIcons.Video
    MediaKind.MOVIE -> NovaIcons.Film
    MediaKind.IMAGE -> NovaIcons.Image
    MediaKind.GALLERY -> NovaIcons.Zip
    MediaKind.AUDIO -> NovaIcons.Music
    MediaKind.FILE -> NovaIcons.File
}

fun MediaKind.label(): String = when (this) {
    MediaKind.VIDEO -> "Video"; MediaKind.MOVIE -> "Film"; MediaKind.IMAGE -> "Görsel"; MediaKind.GALLERY -> "Galeri"; MediaKind.AUDIO -> "Ses"; MediaKind.FILE -> "Dosya"
}

/** Kaynak sitenin istediği başlıklarla (örneğin Pixiv için Referer) küçük görsel yükler. */
@Composable
fun NetImage(url: Any?, contentDescription: String?, modifier: Modifier = Modifier, headers: Map<String, String> = emptyMap(), scale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current
    val request = remember(url, headers) { ImageRequest.Builder(context).data(url).crossfade(180).apply { headers.forEach { (k, v) -> setHeader(k, v) } }.build() }
    AsyncImage(request, contentDescription, modifier, contentScale = scale)
}

@Composable
fun Thumb(url: Any?, kind: MediaKind, modifier: Modifier = Modifier, headers: Map<String, String> = emptyMap()) {
    Box(modifier.clip(ControlShape).background(nova.raised), Alignment.Center) {
        Icon(kind.icon(), null, Modifier.size(22.dp), nova.muted)
        if (url != null) NetImage(url, null, Modifier.matchParentSize(), headers)
    }
}

/** NOVA işareti: yıldız patlamasının içine inen ok. */
@Composable
fun NovaMark(modifier: Modifier = Modifier) {
    val brush = nova.brand
    Canvas(modifier.size(34.dp)) {
        val u = size.width / 24
        drawRoundRect(brush, cornerRadius = CornerRadius(7 * u))
        val star = androidx.compose.ui.graphics.Path().apply {
            moveTo(12 * u, 3.5f * u); quadraticTo(12.8f * u, 10.4f * u, 19.5f * u, 11.2f * u); quadraticTo(14 * u, 12.6f * u, 12 * u, 20.5f * u)
            quadraticTo(10 * u, 12.6f * u, 4.5f * u, 11.2f * u); quadraticTo(11.2f * u, 10.4f * u, 12 * u, 3.5f * u); close()
        }
        drawPath(star, Color.White)
    }
}
