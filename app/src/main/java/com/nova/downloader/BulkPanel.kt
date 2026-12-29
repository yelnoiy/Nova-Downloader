package com.nova.downloader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.BulkQuality
import com.nova.downloader.core.Playlists
import com.nova.downloader.core.Urls
import com.nova.downloader.ui.*

/** Sepetin altındaki kulp: dokununca toplu bağlantı bölümü aşağı açılır. */
@Composable
fun BulkHandle(open: Boolean, count: Int, onClick: () -> Unit) {
    val turn by animateFloatAsState(if (open) -90f else 90f, label = "ok")
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(ControlShape).background(Cream.copy(alpha = .13f)).semantics { stateDescription = if (open) "Açık" else "Kapalı" }
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(NovaIcons.Link, null, Modifier.size(20.dp), Cream)
        Text("Toplu link", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Cream)
        if (count > 0) Text("$count", Modifier.clip(CircleShape).background(nova.spark).padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.titleSmall, color = Ink)
        Icon(NovaIcons.Chevron, null, Modifier.size(20.dp).rotate(turn), Cream)
    }
}

/** [onAdd] eklenen yeni bağlantı sayısını döndürür. */
@Composable
fun BulkPanel(items: List<BulkItem>, onAdd: suspend (List<String>) -> Int, onRemove: (String) -> Unit, onRetry: (String) -> Unit, onClear: () -> Unit, watching: Boolean = true, onDownload: (BulkQuality) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var quality by rememberSaveable { mutableStateOf(BulkQuality.BEST) }
    var adding by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(adding) {
        if (adding.isEmpty()) return@LaunchedEffect
        val n = onAdd(adding)
        note = if (n == adding.size) null else if (items.size + n >= BulkList.LIMIT) "Listeye en çok ${BulkList.LIMIT} bağlantı sığar." else if (adding.size == 1) "Bu bağlantı zaten listede." else "Zaten listede olanlar yeniden eklenmedi."
        adding = emptyList()
    }
    fun add(raw: String, missing: String) {
        val found = Urls.extractAll(raw).ifEmpty { listOfNotNull(Urls.normalize(raw)) }
        // Listeden seçim kendi ekranında yapılır; burada yalnızca ilk videoları inerdi.
        if (found.any { Playlists.only(it) != null }) note = "Oynatma listesini ana sayfadaki tekli alana yapıştır; videoları orada seçersin."
        else if (found.isEmpty()) note = missing else { adding = found; text = "" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Yapıştırılan bağlantı kendiliğinden listeye geçer; elle yazılan için klavyedeki tuş ya da Ekle kullanılır.
        UrlField(text, { v -> note = null; if (v.length - text.length > 8 && Urls.extract(v) != null) add(v, "") else text = v },
            { add(Clipboard.text(context).orEmpty(), "Panoda bağlantı yok.") }, { add(text, "Bu bir bağlantıya benzemiyor.") }, hint = "Bağlantıları sırayla yapıştır")
        if (text.isNotBlank()) PrimaryButton("Listeye ekle", { add(text, "Bu bir bağlantıya benzemiyor.") }, Modifier.fillMaxWidth(), NovaIcons.Plus, hero = true)
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Cream) }
        if (items.isEmpty()) Text("Fotoğraf ve video bağlantıları karışık olabilir." + if (watching) " Bu bölüm açıkken kopyaladığın bağlantı, Zembil'e dönünce kendiliğinden eklenir." else "", style = MaterialTheme.typography.bodyMedium, color = Cream)
        else {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Video", style = MaterialTheme.typography.titleSmall, color = Cream)
                (BulkQuality.entries - BulkQuality.AUDIO).forEach { q -> HeroPill(q.label, q == quality, Modifier.weight(1f)) { quality = q } }
            }
            val open = items.filter { it.error == null && it.send == null }
            val total = contents(open.mapNotNull { it.media })
            PrimaryButton(if (open.isEmpty() && items.any { it.send != null }) "Bulundukça inecek" else if (total.isEmpty()) "Hepsini indir" else "İndir: $total", { onDownload(quality) }, Modifier.fillMaxWidth(), NovaIcons.Download, open.isNotEmpty(), hero = true)
            Column(Modifier.heightIn(max = 236.dp).verticalScroll(rememberScrollState())) { items.asReversed().forEach { key(it.url) { BulkRow(it, { onRemove(it.url) }, { onRetry(it.url) }) } } }
            val old = items.filter { i -> i.send == null && i.media != null && i.here > 0 && i.here == BulkList.count(i.media) }
            if (old.isNotEmpty()) Text("Klasörde olanları çıkar (${old.size})", Modifier.clip(ControlShape).clickable(role = Role.Button) { old.forEach { onRemove(it.url) } }.padding(horizontal = 12.dp, vertical = 14.dp), style = MaterialTheme.typography.titleSmall, color = nova.spark)
            if (items.size > 1) Text("Listeyi boşalt", Modifier.clip(ControlShape).clickable(role = Role.Button, onClick = onClear).padding(horizontal = 12.dp, vertical = 14.dp), style = MaterialTheme.typography.titleSmall, color = Cream)
        }
    }
}

@Composable
private fun HeroPill(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) = Box(
    modifier.heightIn(min = 44.dp).clip(CircleShape).background(if (selected) nova.spark else Cream.copy(alpha = .12f)).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 4.dp), Alignment.Center
) { Text(text, style = MaterialTheme.typography.titleSmall, color = if (selected) Ink else Cream, maxLines = 1) }

@Composable
private fun BulkRow(i: BulkItem, onRemove: () -> Unit, onRetry: () -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    val m = i.media
    if (m != null) (if (m.images.isNotEmpty()) MediaKind.IMAGE else m.kind).let { Thumb(m.thumbnail ?: m.images.firstOrNull()?.thumbUrl, it, Modifier.size(46.dp), m.images.firstOrNull()?.headers ?: m.videos.firstOrNull()?.headers.orEmpty()) }
    else Box(Modifier.size(46.dp).clip(ControlShape).background(Cream.copy(alpha = .13f)), Alignment.Center) { if (i.error == null) CircularProgressIndicator(Modifier.size(20.dp), Cream, 2.dp) else Icon(NovaIcons.Alert, null, Modifier.size(22.dp), Cream) }
    Column(Modifier.weight(1f)) {
        Text(m?.title ?: i.url.substringAfter("://").removePrefix("www."), style = MaterialTheme.typography.titleSmall, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(i.error ?: if (m != null) contents(listOf(m)) + (if (i.here == 0) "" else if (i.here == BulkList.count(m)) " · klasöründe zaten var" else " · ${i.here} tanesi klasöründe var") else if (i.send != null) "Bulununca inecek" else "Aranıyor", style = MaterialTheme.typography.bodySmall, color = Cream, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
    if (i.error != null) IconBtn(NovaIcons.Refresh, "Yeniden dene", onRetry, tint = Cream)
    IconBtn(NovaIcons.Close, "Listeden çıkar", onRemove, tint = Cream)
}

/** "5 fotoğraf, 2 video" */
internal fun contents(all: List<MediaAnalysis>): String = listOf(all.sumOf { it.images.size } to "fotoğraf", all.sumOf { m -> m.videos.count { it.qualities.isNotEmpty() && m.kind != MediaKind.AUDIO } } to "video",
    all.sumOf { m -> m.videos.count { it.qualities.isEmpty() || m.kind == MediaKind.AUDIO } } to "ses", all.count { it.file != null } to "dosya").filter { it.first > 0 }.joinToString(", ") { "${it.first} ${it.second}" }
