package com.nova.downloader

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.Format
import com.nova.downloader.core.MediaKind
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.engine.Aspect
import com.nova.downloader.engine.Crop
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.EditArgs
import com.nova.downloader.engine.EditOptions
import com.nova.downloader.engine.EditOutput
import com.nova.downloader.engine.Extra
import com.nova.downloader.engine.Piece
import com.nova.downloader.engine.Requests
import com.nova.downloader.engine.Turn
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import javax.inject.Inject

@HiltViewModel
class EditorViewModel @Inject constructor(private val manager: DownloadManager, private val repo: com.nova.downloader.core.SettingsRepository) : ViewModel() {
    /** Kare kaydedilince düzenleyici açık kalır; [told] kısa yazılar açıksa çağrılır. */
    fun frame(d: DownloadEntity, o: EditOptions, told: () -> Unit) = save(d, o) { viewModelScope.launch { if (repo.settings.first().popups) told() } }
    fun save(d: DownloadEntity, o: EditOptions, done: () -> Unit) { viewModelScope.launch { manager.enqueue(listOf(Requests.edit(d, o))); done() } }
}

@Composable
fun EditorRoute(d: DownloadEntity, onBack: () -> Unit, onQueued: () -> Unit, vm: EditorViewModel = hiltViewModel()) {
    val context = LocalContext.current
    EditorScreen(d, onBack, { vm.frame(d, it) { Toast.makeText(context, "Kare kaydediliyor", Toast.LENGTH_SHORT).show() } }) { vm.save(d, it, onQueued) }
}

private enum class Tool(val label: String, val icon: ImageVector) {
    CUT("Kes", NovaIcons.Cut), JOIN("Birleştir", NovaIcons.Join), TURN("Döndür", NovaIcons.Turn), SIZE("Boyut", NovaIcons.Crop), SPEED("Hız", NovaIcons.Speed), SOUND("Ses", NovaIcons.Sound), FORMAT("Biçim", NovaIcons.File)
}

private val EditSaver = Saver<EditOptions, String>({ it.json().toString() }, { EditOptions.from(JSONObject(it)) })
private val speeds = listOf(25, 50, 75, 100, 125, 150, 200, 300, 400)

/** Ekran her açıldığında kaynak dosyanın türüne uygun, dokunulmamış seçimler. */
private fun fresh(d: DownloadEntity) = EditOptions(
    output = when { d.kind != MediaKind.AUDIO -> EditOutput.entries.firstOrNull { it.video && it.ext == FileTypes.extOf(d.fileName) } ?: EditOutput.MP4; FileTypes.extOf(d.fileName) == "mp3" -> EditOutput.M4A; else -> EditOutput.MP3 },
    pieces = listOf(Piece(d.fileUri.orEmpty(), d.fileName))
)

private fun clock(ms: Long) = "${Format.duration(ms / 1000)},${ms % 1000 / 100}"

/** Dosyanın süresi, milisaniye olarak; okunamazsa null. */
private suspend fun lengthOf(c: Context, uri: String): Long? = withContext(Dispatchers.IO) {
    runCatching {
        val r = MediaMetadataRetriever()
        try { r.setDataSource(c, Uri.parse(uri)); r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 } } finally { r.release() }
    }.getOrNull()
}

/** Telefondaki dosyayı kesme, birleştirme, döndürme, boyutlandırma, hızlandırma, ses ve biçim düzenlemeleri. Asıl dosyaya dokunulmaz. */
@Composable
fun EditorScreen(d: DownloadEntity, onBack: () -> Unit, onFrame: (EditOptions) -> Unit, onSave: (EditOptions) -> Unit) {
    val context = LocalContext.current
    val sound = d.kind == MediaKind.AUDIO
    var o by rememberSaveable(d.fileUri, stateSaver = EditSaver) { mutableStateOf(fresh(d)) }
    var picked by rememberSaveable(d.fileUri) { mutableIntStateOf(0) }
    var tool by rememberSaveable(d.fileUri) { mutableStateOf(Tool.CUT) }
    val at = picked.coerceIn(0, o.pieces.lastIndex); val piece = o.pieces[at]
    val lengths = remember(d.fileUri) { mutableStateMapOf<String, Long>() }
    val player = remember(piece.uri) { ClipPlayerState() }
    val uris = o.pieces.map { it.uri }.distinct()
    LaunchedEffect(uris) { uris.filter { it !in lengths }.forEach { u -> lengthOf(context, u)?.let { lengths[u] = it } } }
    // Sistem süreyi okuyamadıysa oynatıcının bulduğu geçerlidir.
    LaunchedEffect(player, player.duration) { if (player.duration > 0 && piece.uri !in lengths) lengths[piece.uri] = player.duration }
    fun replace(p: Piece) { o = o.copy(pieces = o.pieces.mapIndexed { i, x -> if (i == at) p else x }) }

    val raw = o.pieces.map { p -> (p.end ?: lengths[p.uri])?.let { it - p.start } }.let { l -> if (l.any { it == null }) null else l.sumOf { it!! } }
    val total = raw?.let { it * 100 / o.speed }
    val same = o.samePicture && o.sameSound && o.pieces[0].whole && o.subtitle == null && o.output.ext == FileTypes.extOf(d.fileName)
    val wrong = when {
        same -> "Henüz bir değişiklik yapmadın."
        o.reverse && raw != null && raw > EditArgs.REVERSE_MAX * 1000L -> "Tersten oynatma en çok 10 dakikalık kısımda çalışır. Kes bölümünden daha kısa bir kısım seç."
        o.output == EditOutput.GIF && total != null && total > EditArgs.GIF_MAX * 1000L -> "GIF en çok ${EditArgs.GIF_MAX} saniye olabilir. Kes bölümünden daha kısa bir kısım seç."
        o.output.audio && o.volume == 0 && o.music == null -> "Ses kapalıyken ses dosyası yapılamaz."
        else -> null
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { ScreenHeader("Düzenle", onBack = onBack) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClipPlayer(piece.uri, player, Modifier.fillMaxWidth().height(if (sound) 110.dp else 260.dp), startMs = piece.start, endMs = piece.end,
                        look = ClipLook(o.turn.degrees, o.mirror, o.flip, o.speed / 100f, o.volume / 100f)) { if (!sound) CropShade(o) }
                    val length = lengths[piece.uri]
                    if (length == null) Text("Süre okunuyor. Dosya açılamıyorsa kesme kullanılamaz.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                    else ClipRange(length, piece.start, piece.end) { s, e -> replace(piece.copy(start = s, end = e)) }
                    Text(listOfNotNull(clock(player.position), "Kısım ${clock(piece.start)} - ${(piece.end ?: length)?.let(::clock) ?: "son"}", total?.let { "Sonuç ${clock(it)}" }).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = nova.muted)
                    if (!sound) GhostButton("Bu kareyi fotoğraf kaydet", {
                        player.pause()
                        onFrame(o.copy(output = EditOutput.JPG, pieces = listOf(piece.copy(start = player.position, end = null)), speed = 100, reverse = false, volume = 100, music = null, subtitle = null))
                    }, Modifier.fillMaxWidth(), NovaIcons.Camera)
                }
            }
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    Tool.entries.filter { !sound || it != Tool.TURN && it != Tool.SIZE }.forEach { t -> Pill(t.label, t == tool, { tool = t }, icon = t.icon) }
                }
            }
            item {
                Panel(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (tool) {
                            Tool.CUT -> CutTool(o, piece, lengths[piece.uri], player, { o = it }) { replace(it) }
                            Tool.JOIN -> JoinTool(o, at, lengths, sound, { picked = it }) { o = it }
                            Tool.TURN -> TurnTool(o) { o = it }
                            Tool.SIZE -> SizeTool(o) { o = it }
                            Tool.SPEED -> SpeedTool(o) { o = it }
                            Tool.SOUND -> SoundTool(o) { o = it }
                            Tool.FORMAT -> FormatTool(o, sound) { o = it }
                        }
                    }
                }
            }
            item { Text(if (wrong != null && !same) wrong else if (same) "$wrong Asıl dosya yerinde kalır, yanına yenisi eklenir." else "Asıl dosya yerinde kalır, yanına yenisi eklenir. Uzun videolar zaman alır ve telefon ısınabilir.", style = MaterialTheme.typography.bodySmall, color = if (wrong != null && !same) nova.warn else nova.muted) }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().bottomFade().padding(bottom = LocalBottomSpace.current).padding(horizontal = 16.dp, vertical = 10.dp)) {
            PrimaryButton("${o.output.label} olarak kaydet", { player.pause(); onSave(o) }, Modifier.fillMaxWidth(), NovaIcons.Check, enabled = wrong == null)
        }
    }
}

/** Kesilecek kenarları karartır; görüntü döndürülmüş hâliyle altta durur. */
@Composable
private fun BoxScope.CropShade(o: EditOptions) {
    if (o.crop.none && (o.aspect == Aspect.ORIGINAL || o.pad)) return
    val line = nova.accentText
    Canvas(Modifier.matchParentSize()) {
        var l = size.width * o.crop.left / 100; var t = size.height * o.crop.top / 100
        var w = size.width * (100 - o.crop.left - o.crop.right) / 100; var h = size.height * (100 - o.crop.top - o.crop.bottom) / 100
        o.aspect.ratio?.toFloat()?.takeIf { !o.pad }?.let { r ->
            if (w / h > r) { val n = h * r; l += (w - n) / 2; w = n } else { val n = w / r; t += (h - n) / 2; h = n }
        }
        val dark = Color.Black.copy(alpha = .66f)
        drawRect(dark, Offset.Zero, Size(size.width, t)); drawRect(dark, Offset(0f, t + h), Size(size.width, (size.height - t - h).coerceAtLeast(0f)))
        drawRect(dark, Offset(0f, t), Size(l, h)); drawRect(dark, Offset(l + w, t), Size((size.width - l - w).coerceAtLeast(0f), h))
        drawRect(line, Offset(l, t), Size(w, h), style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = nova.muted)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(items: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { items.forEach { x -> Pill(label(x), x == selected, { onPick(x) }) } }

@Composable
private fun CutTool(o: EditOptions, piece: Piece, length: Long?, player: ClipPlayerState, onChange: (EditOptions) -> Unit, onPiece: (Piece) -> Unit) {
    val end = piece.end ?: length
    fun begin(ms: Long) { onPiece(piece.copy(start = ms.coerceIn(0, ((end ?: Long.MAX_VALUE) - 500).coerceAtLeast(0)))) }
    fun finish(ms: Long) { if (length != null) onPiece(piece.copy(end = ms.coerceIn(minOf(piece.start + 500, length), length).takeIf { it < length })) }
    Hint("Çubuğun iki ucunu sürükle ya da oynatırken istediğin yerde aşağıdaki düğmelere bas.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GhostButton("Buradan başla", { begin(player.position) }, Modifier.weight(1f)); GhostButton("Burada bitir", { finish(player.position) }, Modifier.weight(1f), enabled = length != null)
    }
    Nudge("Başlangıç", clock(piece.start), { begin(piece.start - 100) }) { begin(piece.start + 100) }
    if (end != null) Nudge("Bitiş", clock(end), { finish(end - 100) }) { finish(end + 100) }
    if (!piece.whole) GhostButton("Kesmeyi geri al", { onPiece(piece.copy(start = 0, end = null)) }, Modifier.fillMaxWidth(), NovaIcons.Refresh)
    if (o.samePicture && o.output.video) SwitchRow("Hızlı kes", "Yeniden işlemez, saniyeler sürer. Kısım birkaç saniye erken başlayabilir.", o.quick) { onChange(o.copy(quick = it)) }
}

/** Süreyi onda bir saniyelik adımlarla ayarlar. */
@Composable
private fun Nudge(title: String, value: String, onLess: () -> Unit, onMore: () -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = nova.text)
    IconBtn(NovaIcons.Minus, "$title biraz önce", onLess); Text(value, style = MaterialTheme.typography.titleMedium, color = nova.text); IconBtn(NovaIcons.Plus, "$title biraz sonra", onMore)
}

@Composable
private fun JoinTool(o: EditOptions, at: Int, lengths: Map<String, Long>, sound: Boolean, onPick: (Int) -> Unit, onChange: (EditOptions) -> Unit) {
    val context = LocalContext.current
    val now by rememberUpdatedState(o)
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l ->
        if (l.isNotEmpty()) onChange(now.copy(pieces = now.pieces + l.map { u -> pickedFile(context, u).let { Piece(it.fileUri!!, it.fileName) } }))
    }
    Hint("Kısımlar bu sırayla art arda eklenir. Birine dokunup yukarıdaki çubukla o kısmı seçebilirsin.")
    o.pieces.forEachIndexed { i, p ->
        Row(Modifier.fillMaxWidth().clip(ControlShape).background(if (i == at) nova.accentSoft else nova.raised).clickable(role = Role.Button) { onPick(i) }.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text("${i + 1}. ${p.name.ifBlank { "Dosya" }}", style = MaterialTheme.typography.titleSmall, color = if (i == at) nova.accentText else nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${clock(p.start)} - ${(p.end ?: lengths[p.uri])?.let(::clock) ?: "son"}", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            }
            if (i > 0) IconBtn(NovaIcons.Up, "Öne al", { onChange(o.copy(pieces = o.pieces.toMutableList().apply { add(i - 1, removeAt(i)) })); onPick(i - 1) })
            if (o.pieces.size > 1) IconBtn(NovaIcons.Trash, "Kısmı çıkar", { onChange(o.copy(pieces = o.pieces.filterIndexed { n, _ -> n != i })); onPick(if (at >= i && at > 0) at - 1 else at) }, tint = nova.muted)
        }
    }
    GhostButton(if (sound) "Ses dosyası ekle" else "Video ekle", { chooser.launch(arrayOf(if (sound) "audio/*" else "video/*")) }, Modifier.fillMaxWidth(), NovaIcons.Plus)
    GhostButton("Seçili dosyadan bir kısım daha", { onChange(o.copy(pieces = o.pieces.toMutableList().apply { add(at + 1, o.pieces[at].copy(start = 0, end = null)) })); onPick(at + 1) }, Modifier.fillMaxWidth(), NovaIcons.Cut)
    if (!sound && o.pieces.size > 1) Hint("Boyutları farklı videolar ilk kısmın çerçevesine sığdırılır, boş kalan yer siyah olur.")
}

@Composable
private fun TurnTool(o: EditOptions, onChange: (EditOptions) -> Unit) {
    Hint("Yatay videoyu dikey, dikey videoyu yatay yapmak için 90° çevir.")
    Choices(Turn.entries, o.turn, { it.label }) { onChange(o.copy(turn = it)) }
    SwitchRow("Aynala", "Sağ ile solu değiştirir.", o.mirror) { onChange(o.copy(mirror = it)) }
    SwitchRow("Baş aşağı aynala", "Üst ile altı değiştirir.", o.flip) { onChange(o.copy(flip = it)) }
}

@Composable
private fun SizeTool(o: EditOptions, onChange: (EditOptions) -> Unit) {
    SectionTitle("Oran")
    Choices(Aspect.entries, o.aspect, { it.label }) { onChange(o.copy(aspect = it)) }
    if (o.aspect != Aspect.ORIGINAL) {
        Segments(listOf("Kenarları kes", "Boşluk ekle"), if (o.pad) 1 else 0, { onChange(o.copy(pad = it == 1)) })
        if (o.pad) Hint("Görüntünün tamamı kalır, oran siyah boşlukla tamamlanır.")
    }
    SectionTitle("Kenar kırpma") { if (!o.crop.none) GhostButton("Sıfırla", { onChange(o.copy(crop = Crop())) }) }
    val c = o.crop
    LevelSlider("Sol", c.left, 0..45, "%${c.left}") { onChange(o.copy(crop = c.copy(left = it))) }
    LevelSlider("Sağ", c.right, 0..45, "%${c.right}") { onChange(o.copy(crop = c.copy(right = it))) }
    LevelSlider("Üst", c.top, 0..45, "%${c.top}") { onChange(o.copy(crop = c.copy(top = it))) }
    LevelSlider("Alt", c.bottom, 0..45, "%${c.bottom}") { onChange(o.copy(crop = c.copy(bottom = it))) }
    SectionTitle("Çözünürlük")
    Choices(listOf(null, 1080, 720, 480), o.side, { it?.let { p -> "En çok ${p}p" } ?: "Özgün" }) { onChange(o.copy(side = it)) }
}

@Composable
private fun SpeedTool(o: EditOptions, onChange: (EditOptions) -> Unit) {
    Hint("1x özgün hızdır. Küçük değer yavaşlatır, büyük değer hızlandırır; sesin tonu değişmez.")
    Choices(speeds, o.speed, { "${if (it % 100 == 0) "${it / 100}" else "${it / 100},${"%02d".format(it % 100).trimEnd('0')}"}x" }) { onChange(o.copy(speed = it)) }
    SwitchRow("Tersten oynat", "Sondan başa oynatır. En çok 10 dakikalık kısımda çalışır, önizlemede görünmez.", o.reverse) { onChange(o.copy(reverse = it)) }
}

@Composable
private fun SoundTool(o: EditOptions, onChange: (EditOptions) -> Unit) {
    val context = LocalContext.current
    val now by rememberUpdatedState(o)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { x -> pickedFile(context, x).let { onChange(now.copy(music = Extra(it.fileUri!!, it.fileName))) } } }
    SwitchRow("Sesi kapat", "Dosyanın kendi sesi çıkarılır.", o.volume == 0) { onChange(o.copy(volume = if (it) 0 else 100)) }
    if (o.volume > 0) LevelSlider("Ses düzeyi", o.volume, 5..200, "%${o.volume}") { onChange(o.copy(volume = it)) }
    if (o.volume > 100) Hint("%100'ün üstü önizlemede duyulmaz, kaydedilen dosyada olur.")
    SectionTitle("Müzik")
    o.music?.let { m ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(m.name.ifBlank { "Müzik" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconBtn(NovaIcons.Trash, "Müziği çıkar", { onChange(o.copy(music = null)) }, tint = nova.muted)
        }
        LevelSlider("Müziğin düzeyi", o.musicVolume, 5..200, "%${o.musicVolume}") { onChange(o.copy(musicVolume = it)) }
        Hint("Müzik kısaysa başa döner, uzunsa sonunda kısılarak biter. Önizlemede duyulmaz.")
    }
    GhostButton(if (o.music == null) "Müzik ekle" else "Başka müzik seç", { pick.launch(arrayOf("audio/*")) }, Modifier.fillMaxWidth(), NovaIcons.Music)
}

@Composable
private fun FormatTool(o: EditOptions, sound: Boolean, onChange: (EditOptions) -> Unit) {
    val context = LocalContext.current
    val now by rememberUpdatedState(o)
    // Altyazı dosyalarının türü telefondan telefona değiştiği için bütün dosyalar gösterilir.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { x -> pickedFile(context, x).let { onChange(now.copy(subtitle = Extra(it.fileUri!!, it.fileName))) } } }
    if (!sound) {
        SectionTitle("Video")
        Choices(EditOutput.entries.filter { it.video }, o.output, { it.label }) { onChange(o.copy(output = it)) }
        if (o.output == EditOutput.WEBM) Hint("WebM'e çevirmek çoğu videoda uzun sürer.")
    }
    SectionTitle(if (sound) "Ses" else "Yalnızca ses")
    Choices(EditOutput.entries.filter { it.audio }, o.output, { it.label }) { onChange(o.copy(output = it)) }
    if (o.output == EditOutput.WAV || o.output == EditOutput.FLAC) Hint("Bu biçim dosyayı büyütür ama kaynağın ses kalitesini artırmaz.")
    if (sound) return
    SectionTitle("Hareketli görsel")
    Choices(listOf(EditOutput.GIF), o.output, { it.label }) { onChange(o.copy(output = it)) }
    if (o.output == EditOutput.GIF) Hint("En çok ${EditArgs.GIF_MAX} saniye; sessizdir ve en fazla 480 piksel genişliğindedir.")
    if (!o.output.video) return
    SectionTitle("Altyazı")
    if (o.reverse) { Hint("Tersten oynayan videoya altyazı eklenmez."); return }
    o.subtitle?.let { s ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.name.ifBlank { "Altyazı" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconBtn(NovaIcons.Trash, "Altyazıyı çıkar", { onChange(o.copy(subtitle = null)) }, tint = nova.muted)
        }
        SwitchRow("Görüntüye işle", "Her oynatıcıda görünür ama kapatılamaz. Kapalıyken oynatıcıdan açılıp kapanan ayrı altyazı olur.", o.burn) { onChange(o.copy(burn = it)) }
        if (o.pieces.size > 1) Hint("Altyazı birinci kısma eklenir.")
    }
    GhostButton(if (o.subtitle == null) "Altyazı ekle (SRT, VTT)" else "Başka altyazı seç", { pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), NovaIcons.File)
}
