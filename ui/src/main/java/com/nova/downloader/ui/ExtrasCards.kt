package com.nova.downloader.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nova.downloader.core.Extras
import com.nova.downloader.core.SponsorPart

/** Örnek video çubuğu: null düz video, diğerleri işaretli bölüm. */
private val sample: List<Pair<SponsorPart?, Float>> = listOf(
    null to .06f, SponsorPart.INTRO to .06f, null to .12f, SponsorPart.SPONSOR to .13f, null to .17f, SponsorPart.INTERACTION to .05f, null to .13f, SponsorPart.SELF to .08f, null to .11f, SponsorPart.OUTRO to .09f
)

/** YouTube videolarındaki sponsor bölümlerini kesme düğmesi ve kesilecek türler. [blocked] doluysa neden kesilemeyeceği yazar. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SponsorCard(x: Extras, modifier: Modifier = Modifier, blocked: String? = null, onChange: (Extras) -> Unit) {
    val on = x.sponsor && blocked == null
    val bg by animateColorAsState(if (on) nova.accentSoft else nova.surface, label = "sponsor zemini")
    Column(modifier.fillMaxWidth().glassCard(CardShape, bg)) {
        Row(Modifier.fillMaxWidth().toggleable(on, blocked == null, Role.Switch) { v -> onChange(x.copy(sponsor = v, parts = x.parts.ifEmpty { SponsorPart.usual })) }.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(CircleShape).background(if (on) nova.accent else nova.raised), Alignment.Center) { Icon(NovaIcons.Skip, null, Modifier.size(22.dp), if (on) nova.onAccent else nova.muted) }
            Column(Modifier.weight(1f)) {
                Text("Sponsorları atla", style = MaterialTheme.typography.titleMedium, color = nova.text)
                Text(blocked ?: if (on) "İşaretli bölümler videodan çıkarılıp iner." else "Reklam bölümleri kesilir, video kısalır.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            }
            Switch(on, null, enabled = blocked == null, colors = SwitchDefaults.colors(uncheckedTrackColor = nova.raised, uncheckedBorderColor = nova.line, uncheckedThumbColor = nova.muted))
        }
        SponsorBar(on, x.parts, Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp))
        AnimatedVisibility(on) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Son tür de kapatılınca kesilecek bir şey kalmaz; düğme de kapanır.
                    SponsorPart.entries.forEach { p -> PartChip(p, p in x.parts) { v -> (if (v) x.parts + p else x.parts - p).let { onChange(x.copy(sponsor = it.isNotEmpty(), parts = it)) } } }
                }
                Text("Bölümleri izleyiciler işaretler (sponsor.ajay.app); işaretlenmemiş video olduğu gibi iner. Kesim yerinde görüntü kısa süre takılabilir.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            }
        }
    }
}

/** Seçilen bölümler çubuktan çekilir ve çubuk o kadar kısalır. */
@Composable
private fun SponsorBar(on: Boolean, parts: Set<SponsorPart>, modifier: Modifier) {
    val cut by animateFloatAsState(if (on) 1f else 0f, tween(650), label = "kesme")
    val plain = nova.muted; val track = nova.line
    Canvas(modifier.fillMaxWidth().height(10.dp).clip(CircleShape)) {
        drawRect(track.copy(alpha = .5f))
        var x = 0f
        for ((part, share) in sample) {
            val w = size.width * share * if (part != null && part in parts) 1 - cut else 1f
            if (w > 0f) drawRect(part?.let { Color(it.color) } ?: plain, Offset(x, 0f), Size(w, size.height))
            x += w
        }
    }
}

@Composable
private fun PartChip(p: SponsorPart, on: Boolean, onChange: (Boolean) -> Unit) {
    val color = Color(p.color)
    Row(Modifier.heightIn(min = 42.dp).clip(CircleShape).background(if (on) color.copy(alpha = .2f) else nova.raised).then(if (on) Modifier.border(1.5.dp, color, CircleShape) else Modifier)
        .toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(horizontal = 14.dp, vertical = 9.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (on) Icon(NovaIcons.Check, null, Modifier.size(14.dp), nova.text) else Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Text(p.label, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 1)
    }
}

/** Dosyanın içine konacakların kutucukları. Seçilen biçimin taşıyamadığı kutucuk soluk görünür. */
@Composable
fun EmbedCard(x: Extras, modifier: Modifier = Modifier, cover: Boolean = true, chapters: Boolean = true, subtitles: Boolean = true, onChange: (Extras) -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle("Dosyanın içine göm")
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
            EmbedTile(NovaIcons.Image, "Kapak fotoğrafı", if (cover) "Oynatıcıda görünür" else "Bu biçim taşımaz", x.cover, cover, Modifier.weight(1f)) { onChange(x.copy(cover = it)) }
            EmbedTile(NovaIcons.Info, "Ad ve kaynak", "Başlık, sanatçı, adres", x.tags, true, Modifier.weight(1f)) { onChange(x.copy(tags = it)) }
        }
        if (chapters || subtitles) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(10.dp)) {
            EmbedTile(NovaIcons.Chapters, "Bölüm başlıkları", if (chapters) "Videoda varsa" else "Bu biçim taşımaz", x.chapters, chapters, Modifier.weight(1f)) { onChange(x.copy(chapters = it)) }
            EmbedTile(NovaIcons.Caption, "Altyazı", if (subtitles) "Ayrı dosya kalmaz" else "Bu biçim taşımaz", x.subtitles, subtitles, Modifier.weight(1f)) { onChange(x.copy(subtitles = it)) }
        }
    }
}

@Composable
private fun EmbedTile(icon: ImageVector, title: String, text: String, checked: Boolean, enabled: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    val on = checked && enabled
    val bg by animateColorAsState(if (on) nova.accentSoft else nova.surface, label = "kutucuk")
    Column(modifier.fillMaxHeight().alpha(if (enabled) 1f else .5f).glassCard(ControlShape, bg).then(if (on) Modifier.border(2.dp, nova.accentText, ControlShape) else Modifier)
        .toggleable(on, enabled, Role.Checkbox, onChange).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(24.dp), if (on) nova.accentText else nova.muted)
            Box(Modifier.size(22.dp).clip(CircleShape).background(if (on) nova.accent else nova.raised), Alignment.Center) { if (on) Icon(NovaIcons.Check, null, Modifier.size(13.dp), nova.onAccent) }
        }
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall, color = nova.text)
            Text(text, style = MaterialTheme.typography.bodySmall, color = nova.muted)
        }
    }
}

/** Kayıt klasöründe aynı dosya bulundu. */
@Composable
fun TwinNotice(name: String, size: String, modifier: Modifier = Modifier) = Notice("Klasöründe zaten var: $name ($size). İndirirsen ikinci bir kopya olur.", modifier, nova.warn, NovaIcons.Folder)
