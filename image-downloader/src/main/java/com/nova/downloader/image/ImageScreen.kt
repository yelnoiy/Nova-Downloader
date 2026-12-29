package com.nova.downloader.image

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.analyzer.AnalysisState
import com.nova.downloader.analyzer.ImageProbe
import com.nova.downloader.core.*
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Requests
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

data class Gallery(val media: MediaAnalysis, val probed: Set<Int> = emptySet(), val duplicates: Set<Int> = emptySet())

@HiltViewModel
class ImageViewModel @Inject constructor(private val session: AnalysisSession, private val probe: ImageProbe, private val manager: DownloadManager, private val settings: SettingsRepository) : ViewModel() {
    val state = session.state(Section.IMAGE)
    val platforms = session.platforms.filter { it.section == Section.IMAGE }
    private val _gallery = MutableStateFlow<Gallery?>(null)
    val gallery: StateFlow<Gallery?> = _gallery

    init {
        viewModelScope.launch {
            state.collectLatest { s ->
                val media = (s as? AnalysisState.Ready)?.media
                _gallery.value = media?.let { Gallery(it) }
                if (media != null) coroutineScope {
                    val gate = Semaphore(4)
                    media.images.forEachIndexed { i, item -> launch { gate.withPermit { val p = probe.probe(item); _gallery.update { g -> g?.with(i, p) } } } }
                }
            }
        }
    }

    fun analyze(url: String) = session.submit(url, Section.IMAGE)
    /** Kayıt klasöründe zaten duran görsellerin sırası. */
    suspend fun twins(m: MediaAnalysis): Set<Int> = manager.twins(Requests.images(m, m.images.indices.toList(), settings.settings.first())).let { t -> t.indices.filter { t[it] != null }.toSet() }
    fun videos() = session.switchTo(Section.VIDEO)
    fun clear() = session.clear(Section.IMAGE)
    fun download(m: MediaAnalysis, picked: List<Int>, zip: Boolean, done: () -> Unit) = viewModelScope.launch {
        val s = settings.settings.first()
        manager.enqueue(if (zip) listOf(Requests.zip(m, picked, s)) else Requests.images(m, picked, s))
        // Karışık gönderide videolar da istenebilir; sonuç o yüzden açık kalır.
        if (m.videos.isEmpty()) clear(); done()
    }
}

/** Boyutu ve çözünürlüğü birebir aynı olan görseller aynı dosya sayılır. */
fun Gallery.with(i: Int, item: ImageItem): Gallery {
    val images = media.images.toMutableList().also { it[i] = item }
    val seen = HashSet<Triple<Long, Int, Int>>()
    val dup = images.indices.filter { k -> images[k].let { p -> p.sizeBytes != null && p.width != null && p.height != null && !seen.add(Triple(p.sizeBytes!!, p.width!!, p.height!!)) } }.toSet()
    return Gallery(media.copy(images = images), probed + i, dup)
}

@Composable
fun ImageRoute(onQueued: () -> Unit, onView: (MediaAnalysis, Int) -> Unit, onLogin: (String) -> Unit, onBack: () -> Unit, vm: ImageViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val gallery by vm.gallery.collectAsStateWithLifecycle()
    ImageScreen(state, gallery, vm.platforms, vm::analyze, { vm.clear(); onBack() }, { m, p, z -> vm.download(m, p, z, onQueued) }, onView, onLogin, vm::videos, vm::twins)
}

@Composable
fun ImageScreen(
    state: AnalysisState, gallery: Gallery?, platforms: List<PlatformAdapter>, onAnalyze: (String) -> Unit, onClear: () -> Unit,
    onDownload: (MediaAnalysis, List<Int>, Boolean) -> Unit, onView: (MediaAnalysis, Int) -> Unit, onLogin: (String) -> Unit, onVideos: () -> Unit = {}, onTwins: suspend (MediaAnalysis) -> Set<Int> = { emptySet() }
) {
    if (gallery != null && state is AnalysisState.Ready) return GalleryView(gallery, onClear, onDownload, onView, onVideos, onTwins)
    var url by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val loading = state is AnalysisState.Loading
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { ScreenHeader("Görsel ara", onBack = onClear) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UrlField(url, { url = it }, { Clipboard.link(context)?.let { url = it } }, { if (url.isNotBlank()) onAnalyze(url) }, hint = "Pixiv eseri, galeri veya sayfa bağlantısı")
                PrimaryButton(if (loading) "Görseller aranıyor" else "Görselleri bul", { onAnalyze(url) }, Modifier.fillMaxWidth(), NovaIcons.Search, url.isNotBlank(), loading)
            }
        }
        if (state is AnalysisState.Failed) item { FailurePanel(state.error, state.loginUrl, onLogin, state.openUrl) }
        item {
            Panel {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    LoginRow("Pixiv", "Kısıtlı eserler için") { onLogin("https://accounts.pixiv.net/login") }
                    LoginRow("DeviantArt", "Yetişkin işaretli eserler ve sanatçının indirmeye açtığı özgün dosyalar için") { onLogin("https://www.deviantart.com/users/login") }
                    Text("Sitenin kullanıcı adı ve şifresiyle dahili tarayıcıda giriş yap; Google ile giriş burada çalışmaz. Şifreni Zembil görmez ve saklamaz.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                }
            }
        }
        item { PlatformList("Görsel siteleri", platforms) }
    }
}

@Composable
private fun LoginRow(site: String, why: String, onLogin: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("$site oturumu", style = MaterialTheme.typography.titleSmall, color = nova.text)
            Text(why, style = MaterialTheme.typography.bodySmall, color = nova.muted)
        }
        GhostButton("Giriş", onLogin, Modifier.semantics { contentDescription = "$site girişi" })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryView(g: Gallery, onClear: () -> Unit, onDownload: (MediaAnalysis, List<Int>, Boolean) -> Unit, onView: (MediaAnalysis, Int) -> Unit, onVideos: () -> Unit, onTwins: suspend (MediaAnalysis) -> Set<Int>) {
    val m = g.media
    var picked by rememberSaveable(m.pageUrl) { mutableStateOf(if (m.platform in setOf("Pixiv", "Instagram") || m.images.size == 1) m.images.indices.toList() else emptyList()) }
    var hideSmall by rememberSaveable(m.pageUrl) { mutableStateOf(true) }
    var here by remember(m.pageUrl) { mutableStateOf(emptySet<Int>()) }
    var looked by rememberSaveable(m.pageUrl) { mutableStateOf(false) }
    // Klasörde olanlar bir kez seçimden çıkarılır; kullanıcı yeniden seçerse karışılmaz. Hepsi varsa seçim bırakılır, yalnızca haber verilir.
    LaunchedEffect(m.pageUrl) { here = onTwins(m); if (!looked && here.isNotEmpty() && here.size < m.images.size) picked = picked - here; looked = true }
    val shown = remember(g, hideSmall) {
        m.images.indices.filter { i -> i !in g.duplicates && !(hideSmall && m.images[i].let { (it.width ?: 999) < 200 || (it.height ?: 999) < 200 }) }
    }
    val chosen = picked.filter { it in shown }.sorted()
    Box(Modifier.fillMaxSize()) {
        LazyVerticalStaggeredGrid(StaggeredGridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 112.dp + LocalBottomSpace.current), verticalItemSpacing = 8.dp, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item(span = StaggeredGridItemSpan.FullLine) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                    ScreenHeader("Görselleri seç", onBack = onClear)
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(m.title, style = MaterialTheme.typography.titleLarge, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val hidden = g.duplicates.size.takeIf { it > 0 }?.let { "$it yinelenen gizlendi" }
                        Text(listOfNotNull(m.platform, m.author, "${shown.size} görsel", hidden).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = nova.muted)
                    }
                    if (here.isNotEmpty()) Notice(if (here.size == m.images.size) (if (here.size == 1) "Bu görsel klasöründe zaten var. İndirirsen ikinci bir kopya olur." else "Bu görsellerin hepsi klasöründe zaten var. İndirirsen ikinci kopyaları olur.") else "${here.size} görsel klasöründe zaten var. Onları seçmeden bıraktım.", color = nova.warn, icon = NovaIcons.Folder)
                    if (m.videos.isNotEmpty()) GhostButton("${m.videos.size} videoyu göster", onVideos, Modifier.fillMaxWidth(), NovaIcons.Video)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val all = shown.isNotEmpty() && chosen.size == shown.size
                        Pill(if (all) "Seçimi kaldır" else "Tümünü seç", all, { picked = if (all) emptyList() else shown }, icon = NovaIcons.Check)
                        Pill("Küçükleri gizle", hideSmall, { hideSmall = !hideSmall })
                    }
                }
            }
            items(shown, key = { it }) { i ->
                val item = m.images[i]
                val on = i in picked
                val scale by animateFloatAsState(if (on) .96f else 1f, label = "seçim")
                val ratio = if (item.width != null && item.height != null) (item.width!!.toFloat() / item.height!!).coerceIn(.45f, 2.2f) else 1f
                Box(Modifier.animateItem().scale(scale).fillMaxWidth().aspectRatio(ratio).clip(ControlShape).background(nova.raised)
                    .then(if (on) Modifier.border(4.dp, nova.accent, ControlShape) else Modifier)
                    .combinedClickable(onLongClickLabel = "Büyük önizleme", onLongClick = { onView(m, i) }, onClick = { picked = if (on) picked - i else picked + i })
                    .semantics { selected = on; contentDescription = "Görsel ${i + 1}" }) {
                    NetImage(item.thumbUrl, null, Modifier.matchParentSize(), item.headers)
                    Row(Modifier.align(Alignment.BottomStart).padding(6.dp), Arrangement.spacedBy(4.dp)) {
                        val info = listOfNotNull(item.width?.let { w -> item.height?.let { "$w×$it" } }, item.sizeBytes?.let(Format::bytes))
                        if (info.isNotEmpty()) Text(info.joinToString(" · "), Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .68f)).padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                    if (i in here) Text("Klasörde var", Modifier.align(Alignment.TopStart).padding(7.dp).clip(CircleShape).background(nova.warn).padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, color = Ink)
                    androidx.compose.animation.AnimatedVisibility(on, Modifier.align(Alignment.TopEnd).padding(7.dp), enter = fadeIn(), exit = fadeOut()) {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(nova.accent), Alignment.Center) { Icon(NovaIcons.Check, null, Modifier.size(18.dp), nova.onAccent) }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().bottomFade().padding(bottom = LocalBottomSpace.current).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (chosen.isEmpty()) Text("Seçmek için dokun, büyütmek için basılı tut.", style = MaterialTheme.typography.bodySmall, color = nova.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val size = chosen.mapNotNull { m.images[it].sizeBytes }.takeIf { it.size == chosen.size && it.isNotEmpty() }?.sum()?.let { " · ${Format.bytes(it)}" }.orEmpty()
                PrimaryButton(if (chosen.isEmpty()) "Görsel seç" else "${chosen.size} görseli indir$size", { onDownload(m, chosen, false) }, Modifier.weight(1f), NovaIcons.Download, chosen.isNotEmpty())
                GhostButton("ZIP", { onDownload(m, chosen, true) }, icon = NovaIcons.Zip, enabled = chosen.isNotEmpty(), modifier = Modifier.heightIn(min = 50.dp))
            }
        }
    }
}
