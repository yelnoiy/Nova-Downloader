package com.nova.downloader.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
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

/** Her yüzey sepet biçimlidir: üstü düz ağızlı, altı yuvarlak. */
val CardShape = RoundedCornerShape(5.dp, 5.dp, 22.dp, 22.dp)
val ControlShape = RoundedCornerShape(4.dp, 4.dp, 14.dp, 14.dp)

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.clip(CardShape).background(nova.surface).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(padding), content = content)
}

/** Hasır örgü: bir dik şerit, ardından üst üste iki yatay şerit. */
fun DrawScope.weave(color: Color) {
    val h = size.height; val gap = h * .16f; val tall = h * .5f; val wide = h * 1.05f; val thin = (h - gap) / 2
    var x = 0f
    while (x < size.width) {
        drawRect(color, Offset(x, 0f), Size(tall, h)); x += tall + gap
        drawRect(color, Offset(x, 0f), Size(wide, thin)); drawRect(color, Offset(x, thin + gap), Size(wide, thin)); x += wide + gap
    }
}

@Composable
fun WeaveBand(modifier: Modifier = Modifier, color: Color = nova.line) = Canvas(modifier.fillMaxWidth().height(10.dp).clipToBounds()) { weave(color) }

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

/** Basınca hafifçe inen ana düğme. [ink]: hasır rengi zemin üstünde kullanılan koyu hâli. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, loading: Boolean = false, ink: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val down by animateFloatAsState(if (pressed) 3f else 0f, label = "basış")
    val active = enabled || loading
    val bg = if (ink) (if (active) Ink else Ink.copy(alpha = .16f)) else if (active) nova.accent else nova.raised
    val tint = if (ink) (if (active) Straw else Ink.copy(alpha = .7f)) else if (active) nova.onAccent else nova.muted
    Row(
        modifier.graphicsLayer { translationY = down * density }.heightIn(min = 54.dp).clip(ControlShape).background(bg)
            .clickable(source, null, enabled && !loading, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), tint, 2.dp) else icon?.let { Icon(it, null, Modifier.size(20.dp), tint) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, danger: Boolean = false) {
    val color = if (!enabled) nova.muted else if (danger) nova.error else nova.text
    Row(
        modifier.heightIn(min = 48.dp).clip(ControlShape).background(nova.raised)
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
            Text(if (badge > 99) "99+" else "$badge", style = MaterialTheme.typography.labelSmall, color = nova.onAccent)
        }
    }
}

@Composable
fun UrlField(value: String, onChange: (String) -> Unit, onPaste: () -> Unit, onGo: () -> Unit, modifier: Modifier = Modifier, hint: String = "Bağlantıyı buraya yapıştır") {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).clip(ControlShape).background(nova.surface).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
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
    val bg by animateColorAsState(if (selected) nova.accent else nova.raised, label = "seçim")
    val fg = if (selected) nova.onAccent else nova.muted
    Row(modifier.heightIn(min = 40.dp).clip(ControlShape).background(bg)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 13.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(16.dp), fg) }
        Text(text, style = MaterialTheme.typography.titleSmall, color = if (selected) nova.onAccent else nova.text, maxLines = 1)
    }
}

/** Büyük yazılı sekmeler; seçilenin altına hasır örgü kayar. */
@Composable
fun Segments(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val at by animateFloatAsState(selected.toFloat(), tween(220), label = "sekme")
    val accent = nova.accentText; val line = nova.line
    Column(modifier.fillMaxWidth()) {
        Row { options.forEachIndexed { i, o ->
            Box(Modifier.weight(1f).heightIn(min = 48.dp).selectable(i == selected, role = Role.Tab) { onSelect(i) }, Alignment.Center) {
                Text(o, style = MaterialTheme.typography.titleMedium, color = if (i == selected) nova.text else nova.muted, maxLines = 1)
            }
        } }
        Canvas(Modifier.fillMaxWidth().height(8.dp).clipToBounds()) {
            drawRect(line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx()))
            val w = size.width / options.size
            clipRect(w * at, 0f, w * (at + 1), size.height) { weave(accent) }
        }
    }
}

@Composable
fun Tag(text: String, modifier: Modifier = Modifier, color: Color = nova.muted) {
    Text(text, modifier.clip(RoundedCornerShape(5.dp)).background(color.copy(alpha = .14f)).padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
}

/** Örüldükçe dolan hasır şerit. İlerleme bilinmiyorsa örgünün bir parçası kayar. */
@Composable
fun NovaProgress(fraction: Float?, modifier: Modifier = Modifier, color: Color? = null) {
    val track = nova.line
    val fill = color ?: nova.accentText
    if (fraction != null) {
        val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(400, easing = LinearEasing), label = "ilerleme")
        Canvas(modifier.fillMaxWidth().height(12.dp).clipToBounds().semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
            weave(track); clipRect(right = size.width * f) { weave(fill) }
        }
    } else {
        val x by rememberInfiniteTransition(label = "belirsiz").animateFloat(-0.3f, 1f, infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart), label = "belirsiz")
        Canvas(modifier.fillMaxWidth().height(12.dp).clipToBounds().semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
            weave(track); clipRect(size.width * x, 0f, size.width * (x + .3f), size.height) { weave(fill) }
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(44.dp), nova.accentText)
        Text(title, style = MaterialTheme.typography.titleLarge, color = nova.text)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        action()
    }
}

@Composable
fun Notice(text: String, modifier: Modifier = Modifier, color: Color = nova.error, icon: ImageVector = NovaIcons.Alert, action: @Composable (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().clip(CardShape).background(color.copy(alpha = .16f)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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

/** Türün renginde kutu; küçük görsel varsa üstünü kaplar. */
@Composable
fun Thumb(url: Any?, kind: MediaKind, modifier: Modifier = Modifier, headers: Map<String, String> = emptyMap()) {
    Box(modifier.clip(ControlShape).background(kind.color()), Alignment.Center) {
        Icon(kind.icon(), null, Modifier.size(24.dp), Ink)
        if (url != null) NetImage(url, null, Modifier.matchParentSize(), headers)
    }
}

@Composable
fun MediaKind.color(): Color = when (this) {
    MediaKind.VIDEO, MediaKind.MOVIE -> nova.video
    MediaKind.IMAGE, MediaKind.GALLERY -> nova.image
    MediaKind.AUDIO -> nova.audio
    MediaKind.FILE -> nova.accent
}

/** Logo: ipin ucunda hasır sepet. */
@Composable
fun NovaMark(modifier: Modifier = Modifier, tint: Color = nova.accentText) = Icon(NovaIcons.Mark, null, modifier.size(34.dp), tint)
