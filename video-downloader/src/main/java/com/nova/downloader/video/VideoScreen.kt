package com.nova.downloader.video

import androidx.compose.animation.animateColorAsState
import com.nova.downloader.ui.color
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.analyzer.AnalysisState
import com.nova.downloader.core.*
import com.nova.downloader.engine.Clip
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Requests
import com.nova.downloader.engine.VideoChoice
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class VideoViewModel @Inject constructor(private val session: AnalysisSession, private val manager: DownloadManager, private val settings: SettingsRepository) : ViewModel() {
    val state = session.state(Section.VIDEO)
    val platforms = session.platforms.filter { it.section == Section.VIDEO }
    val language = settings.settings.map { it.subtitle }.stateIn(viewModelScope, SharingStarted.Eagerly, SubtitleLang.NONE)
    fun analyze(url: String) = session.submit(url, Section.VIDEO)
    fun images() = session.switchTo(Section.IMAGE)
    fun clear() = session.clear(Section.VIDEO)
    fun download(m: MediaAnalysis, c: VideoChoice, done: () -> Unit) = viewModelScope.launch { manager.enqueue(listOf(Requests.video(m, c, settings.settings.first()))); done() }
}

@Composable
fun VideoRoute(onQueued: () -> Unit, onPreview: (MediaAnalysis, VideoSource) -> Unit, onLogin: (String) -> Unit, onBack: () -> Unit, onPlaylist: (String) -> Unit, vm: VideoViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val language by vm.language.collectAsStateWithLifecycle()
    VideoScreen(state, vm.platforms, { u -> Playlists.only(u)?.let(onPlaylist) ?: vm.analyze(u) }, { vm.clear(); onBack() }, { m, c -> vm.download(m, c, onQueued) }, onPreview, onLogin, vm::images, onPlaylist, language)
}

@Composable
fun VideoScreen(
    state: AnalysisState, platforms: List<PlatformAdapter>, onAnalyze: (String) -> Unit, onClear: () -> Unit,
    onDownload: (MediaAnalysis, VideoChoice) -> Unit, onPreview: (MediaAnalysis, VideoSource) -> Unit, onLogin: (String) -> Unit, onImages: () -> Unit = {}, onPlaylist: (String) -> Unit = {}, language: SubtitleLang = SubtitleLang.NONE
) {
    val media = (state as? AnalysisState.Ready)?.media
    if (media != null) VideoResult(media, onClear, onDownload, onPreview, onImages, onPlaylist, language) else {
        var url by rememberSaveable { mutableStateOf("") }
        val context = LocalContext.current
        val loading = state is AnalysisState.Loading
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { ScreenHeader("Video ara", onBack = onClear) }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    UrlField(url, { url = it }, { Clipboard.link(context)?.let { url = it } }, { if (url.isNotBlank()) onAnalyze(url) }, hint = "Video veya film sayfası bağlantısı")
                    PrimaryButton(if ((state as? AnalysisState.Loading)?.opening == true) "Sayfa arkada açılıyor" else if (loading) "Kaynaklar aranıyor" else "Videoyu bul", { onAnalyze(url) }, Modifier.fillMaxWidth(), NovaIcons.Search, url.isNotBlank(), loading)
                }
            }
            if (state is AnalysisState.Failed) item { FailurePanel(state.error, state.loginUrl, onLogin, state.openUrl) }
            item { PlatformList("Video siteleri", platforms) }
        }
    }
}



@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoResult(media: MediaAnalysis, onClear: () -> Unit, onDownload: (MediaAnalysis, VideoChoice) -> Unit, onPreview: (MediaAnalysis, VideoSource) -> Unit, onImages: () -> Unit, onPlaylist: (String) -> Unit, language: SubtitleLang) {
    var sourceIndex by rememberSaveable(media.pageUrl) { mutableIntStateOf(0) }
    val source = media.videos[sourceIndex.coerceIn(media.videos.indices)]
    // Kaliteler okunurken yapılan seçim, liste gelince en yakın gerçek kaliteye taşınır.
    var wanted by rememberSaveable(media.pageUrl) { mutableIntStateOf(0) }
    var quality by rememberSaveable(media.pageUrl, sourceIndex, media.pending) { mutableIntStateOf(if (wanted > 0) source.qualities.indexOfFirst { it.height in 1..wanted }.coerceAtLeast(0) else 0) }
    val audioOnlySource = source.qualities.isEmpty() || media.kind == MediaKind.AUDIO
    var audioMode by rememberSaveable(media.pageUrl, sourceIndex) { mutableStateOf(source.qualities.isEmpty()) }
    var container by rememberSaveable { mutableStateOf(Container.MP4) }
    var audio by rememberSaveable { mutableStateOf(AudioFormat.MP3) }
    // Ayardaki dil bu videoda varsa seçili gelir; önce videonun kendi altyazısı.
    val preset = source.subtitles.filter { language.matches(it.lang) }.minByOrNull { (if (it.automatic) 10 else 0) + if (it.lang == language.code) 0 else 1 }?.lang
    var subs by rememberSaveable(media.pageUrl, sourceIndex, media.pending, language) { mutableStateOf(listOfNotNull(preset)) }
    var cut by rememberSaveable(media.pageUrl) { mutableStateOf(false) }
    var from by rememberSaveable(media.pageUrl) { mutableStateOf("") }
    var to by rememberSaveable(media.pageUrl) { mutableStateOf("") }
    val clip = if (cut) Clip(seconds(from) ?: 0, seconds(to)) else null
    val wrong = clip?.let { c -> when { c.start == 0L && c.end == null -> "Başlangıç ya da bitiş süresi yaz."; c.end != null && c.end!! <= c.start -> "Bitiş, başlangıçtan sonra olmalı."; media.durationSec != null && c.start >= media.durationSec!! -> "Video ${Format.duration(media.durationSec!!)} sürüyor."; else -> null } }
    var subFormat by rememberSaveable { mutableStateOf(SubtitleFormat.SRT) }
    var movie by rememberSaveable(media.pageUrl) { mutableStateOf(media.kind == MediaKind.MOVIE) }
    val picked = source.qualities.getOrNull(quality)
    val converted = source.transport == Transport.YTDLP

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { ScreenHeader("Kalite seç", onBack = onClear) }
            item { MediaCard(media, source) { onPreview(media, source) } }
            if (media.pending) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NovaProgress(null)
                    Text("Kesin kaliteler okunuyor. Beklemeden de indirebilirsin.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
                }
            }
            if (media.images.isNotEmpty()) item { GhostButton("${media.images.size} görseli göster", onImages, Modifier.fillMaxWidth(), NovaIcons.Image) }
            Playlists.id(media.pageUrl)?.let { id -> item { GhostButton("Listedeki bütün videoları göster", { onPlaylist(id) }, Modifier.fillMaxWidth(), NovaIcons.Video) } }
            if (source.live) item { Notice("Bu bir canlı yayın. Zembil yalnızca bitmiş yayınların kaydını indirir.", color = nova.warn) }
            if (media.videos.size > 1) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("${media.videos.size} kaynak bulundu")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(media.videos.size) { i -> Pill("${i + 1}. ${media.videos[i].label.take(28)}", i == sourceIndex, { sourceIndex = i }) }
                    }
                }
            }
            if (!audioOnlySource && source.hasAudioOnly) item { Segments(listOf("Video", "Yalnızca ses"), if (audioMode) 1 else 0, { audioMode = it == 1 }) }
            if (!audioMode) {
                item {
                    Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Çözünürlük")
                        source.qualities.forEachIndexed { i, q -> QualityRow(q, i == quality) { quality = i; if (media.pending) wanted = q.height } }
                    }
                }
                if (converted && media.kind != MediaKind.AUDIO) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Dosya biçimi")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Container.entries.filter { it != Container.WEBM || source.hasWebm }.forEach { Pill(it.name, it == container, { container = it }) }
                        }
                    }
                }
                if (converted && source.subtitles.isNotEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionTitle("Altyazı") { if (subs.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { SubtitleFormat.entries.forEach { Pill(it.name, it == subFormat, { subFormat = it }) } } }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            source.subtitles.distinctBy { it.lang }.sortedBy { if (it.lang.startsWith("tr")) 0 else if (it.lang.startsWith("en")) 1 else 2 }.take(24).forEach { t ->
                                Pill(t.name + if (t.automatic) " (otomatik)" else "", t.lang in subs, { subs = if (t.lang in subs) subs - t.lang else subs + t.lang })
                            }
                        }
                    }
                }
                if (media.kind != MediaKind.AUDIO) item { SwitchRow("Film olarak kaydet", "Kitaplıkta filmler arasında görünür. Kendi klasörünü seçmediysen Filmler altına konur.", movie) { movie = it } }
            } else item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("Ses biçimi")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { AudioFormat.entries.forEach { Pill(it.name, it == audio, { audio = it }) } }
                    AnimatedVisibility(audio == AudioFormat.FLAC || audio == AudioFormat.WAV) {
                        Text("Bu biçim dosyayı büyütür ama kaynağın ses kalitesini artırmaz.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                    }
                }
            }
            if (!source.live) item {
                Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SwitchRow("Yalnızca bir bölümünü indir", "Uzun videonun istediğin kısmını alırsın.", cut) { cut = it }
                    if (cut) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { TimeField("Başlangıç", from, "0:00", Modifier.weight(1f)) { from = it }; TimeField("Bitiş", to, media.durationSec?.let(Format::duration) ?: "Sonu", Modifier.weight(1f)) { to = it } }
                        Text(wrong ?: "Yalnızca rakam yaz: 1230, 12:30 olur. Görüntü bozulmasın diye bölüm birkaç saniye erken başlayabilir.", style = MaterialTheme.typography.bodySmall, color = if (wrong != null) nova.warn else nova.muted)
                    }
                }
            }
        }
        val webm = container.takeIf { it != Container.WEBM || source.hasWebm } ?: Container.MP4
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().bottomFade().padding(bottom = LocalBottomSpace.current).padding(horizontal = 16.dp, vertical = 10.dp)) {
            val size = picked?.sizeBytes?.takeIf { !audioMode && clip == null }?.let { " · ${if (picked.sizeIsEstimate) "≈" else ""}${Format.bytes(it)}" }.orEmpty()
            PrimaryButton(if (clip != null) "Bölümü indir" else if (audioMode) "${audio.name} olarak indir" else if (picked?.upTo == true) "İndir · ${picked.label}" else "${picked?.label ?: ""} indir$size".trim(), {
                val auto = source.subtitles.any { it.automatic && it.lang in subs && source.subtitles.none { s -> !s.automatic && s.lang == it.lang } }
                onDownload(media, VideoChoice(source, picked, webm, audio.takeIf { audioMode }, subs, auto, subFormat, movie && !audioMode, wish = preset == null, clip = clip))
            }, Modifier.fillMaxWidth(), NovaIcons.Download, enabled = !source.live && wrong == null)
        }
    }
}

/** "1230" → 750 saniye. */
internal fun seconds(digits: String): Long? = digits.toLongOrNull()?.let { it / 10_000 * 3600 + it / 100 % 100 * 60 + it % 100 }
private fun clock(digits: String) = digits.toLongOrNull()?.toString().orEmpty().let { d -> if (d.isEmpty()) "" else d.padStart(3, '0').let { if (it.length > 4) "${it.dropLast(4)}:${it.takeLast(4).take(2)}:${it.takeLast(2)}" else "${it.dropLast(2)}:${it.takeLast(2)}" } }

/** Rakamlar yazıldıkça süreye dönüşür; rakam klavyesinde iki nokta aranmaz. */
@Composable
private fun TimeField(title: String, digits: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) = Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = nova.text)
    val shown = clock(digits)
    BasicTextField(TextFieldValue(shown, TextRange(shown.length)), { v -> onChange(v.text.filter(Char::isDigit).trimStart('0').take(6)) }, Modifier.fillMaxWidth().clip(ControlShape).background(nova.raised).padding(horizontal = 16.dp, vertical = 15.dp).semantics { contentDescription = title },
        textStyle = MaterialTheme.typography.titleMedium.copy(color = nova.text), cursorBrush = SolidColor(nova.accentText), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        decorationBox = { inner -> Box { if (shown.isEmpty()) Text(hint, style = MaterialTheme.typography.titleMedium, color = nova.muted); inner() } })
}

@Composable
private fun MediaCard(media: MediaAnalysis, source: VideoSource, onPreview: () -> Unit) {
    Column {
        Box(Modifier.clip(CardShape).fillMaxWidth().heightIn(max = 260.dp).aspectRatio(16 / 9f, matchHeightConstraintsFirst = false).then(if (source.previewUrl != null) Modifier.clickable(onClickLabel = "Önizle", onClick = onPreview) else Modifier)) {
            if (media.thumbnail != null) NetImage(media.thumbnail, null, Modifier.matchParentSize(), source.headers) else Box(Modifier.matchParentSize().background(media.kind.color()))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(0.6f to Color.Transparent, 1f to Color.Black.copy(alpha = .55f))))
            if (source.previewUrl != null) Box(Modifier.align(Alignment.Center).size(68.dp).clip(CircleShape).background(nova.accent), Alignment.Center) { Icon(NovaIcons.PlayFill, "Önizle", Modifier.size(30.dp), nova.onAccent) }
            media.durationSec?.let { Text(Format.duration(it), Modifier.align(Alignment.BottomEnd).padding(10.dp), style = MaterialTheme.typography.labelMedium, color = Color.White) }
        }
        Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(media.title, style = MaterialTheme.typography.titleLarge, color = nova.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(media.platform, media.author).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun QualityRow(q: Quality, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) nova.accentSoft else nova.surface, label = "seçim")
    val main = if (selected) nova.accentText else nova.text
    val side = if (selected) nova.text else nova.muted
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).glassCard(RoundedCornerShape(22.dp), bg).then(if (selected) Modifier.border(2.dp, nova.accentText, RoundedCornerShape(22.dp)) else Modifier).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(q.label, Modifier.widthIn(min = 76.dp), style = MaterialTheme.typography.titleLarge, color = main)
        val sharp = if (q.height >= 2160) "4K" else if (q.height >= 1440) "2K" else null
        Text(listOfNotNull(sharp, q.fps?.takeIf { it > 0 }?.let { "$it fps" }, q.codec).joinToString("  "), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = side, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(q.sizeBytes?.let { (if (q.sizeIsEstimate) "≈" else "") + Format.bytes(it) } ?: if (q.upTo) "" else "boyut belirsiz", style = MaterialTheme.typography.titleSmall, color = side)
    }
}
