package com.nova.downloader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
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
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.DownloadEntity
import com.nova.downloader.database.DownloadStatus
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.engine.Requests
import com.nova.downloader.settings.Storage
import com.nova.downloader.settings.UpdateCenter
import com.nova.downloader.settings.UpdatePanel
import com.nova.downloader.settings.UpdateState
import com.nova.downloader.settings.readStorage
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(private val session: AnalysisSession, private val manager: DownloadManager, dao: DownloadDao, private val repo: SettingsRepository, private val updates: UpdateCenter) : ViewModel() {
    val state = session.home
    val live = manager.live
    val active = dao.observeActive().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val recent = dao.observeRecent(4).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NovaSettings(clipboardWatch = false))
    val update = updates.state
    fun analyze(url: String) = session.submit(url)
    fun clear() = session.clear(null)
    fun download(m: MediaAnalysis, done: () -> Unit) = viewModelScope.launch { manager.enqueue(listOf(Requests.file(m, m.file!!))); session.clear(null); done() }
    fun getUpdate() = updates.download()
    fun installIntent(f: java.io.File) = updates.installIntent(f)
    fun skipUpdate() = viewModelScope.launch { (update.value as? UpdateState.Available)?.let { u -> repo.update { it.copy(skippedVersion = u.info.versionCode) } }; updates.dismiss() }
}

@Composable
fun HomeRoute(onTab: (String) -> Unit, onBrowse: (String?) -> Unit, onQueued: () -> Unit, onPlay: (PlayerRequest) -> Unit, onView: (ViewerRequest) -> Unit, vm: HomeViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    // Android panoyu yalnızca pencere odaktayken okutur.
    val focused = LocalWindowInfo.current.isWindowFocused
    var clip by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(focused, settings.clipboardWatch) { clip = if (focused && settings.clipboardWatch) Urls.extract(Clipboard.text(context)) else null }
    HomeScreen(state, active, live, recent, remember(recent) { readStorage() }, clip, vm::analyze, vm::clear, { vm.download(it, onQueued) }, onTab, onBrowse, { openDownload(context, it, recent, onPlay, onView) }) {
        if (update is UpdateState.Available || update is UpdateState.Downloading || update is UpdateState.Ready) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            UpdatePanel("", true, update, {}, vm::getUpdate, { context.startActivity(vm.installIntent(it)) }, null) {}
            if (update is UpdateState.Available) GhostButton("Bu sürümü atla", { vm.skipUpdate() })
        }
    }
}

@Composable
fun HomeScreen(
    state: AnalysisState, active: List<DownloadEntity>, live: Map<Long, LiveProgress>, recent: List<DownloadEntity>, storage: Storage, clip: String?,
    onAnalyze: (String) -> Unit, onClear: () -> Unit, onDownloadFile: (MediaAnalysis) -> Unit, onTab: (String) -> Unit, onBrowse: (String?) -> Unit, onOpen: (DownloadEntity) -> Unit, update: @Composable () -> Unit = {}
) {
    var url by rememberSaveable { mutableStateOf("") }
    var ignored by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val loading = state is AnalysisState.Loading
    LaunchedEffect(state) { if (state is AnalysisState.Loading) url = state.url }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                NovaMark(); Text("NOVA", Modifier.weight(1f).padding(start = 11.dp), style = MaterialTheme.typography.headlineMedium, color = nova.text)
                IconBtn(NovaIcons.Bell, "Süren ve hatalı indirmeler", { onTab("indirmeler") }, badge = active.size)
                IconBtn(NovaIcons.Settings, "Ayarlar", { onTab("ayarlar") })
            }
            update()
        }
        item {
            Panel(padding = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                    Text("Ne indirmek istiyorsun?", style = MaterialTheme.typography.titleLarge, color = nova.text)
                    UrlField(url, { url = it; if (state !is AnalysisState.Loading && state !is AnalysisState.Idle) onClear() }, { Clipboard.link(context)?.let { url = it } }, { if (url.isNotBlank()) onAnalyze(url) })
                    AnimatedVisibility(clip != null && clip != ignored && clip != url && !loading) {
                        Row(Modifier.fillMaxWidth().clip(ControlShape).background(nova.accentSoft).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Panoda: ${clip?.let(Urls::host)}", Modifier.weight(1f).clickable(role = Role.Button) { clip?.let { url = it; onAnalyze(it) } }.padding(vertical = 14.dp), style = MaterialTheme.typography.titleSmall, color = nova.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            IconBtn(NovaIcons.Close, "Öneriyi kapat", { ignored = clip }, tint = nova.accentText)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(if ((state as? AnalysisState.Loading)?.opening == true) "Sayfa açılıyor" else if (loading) "Analiz ediliyor" else "Analiz et", { onAnalyze(url) }, Modifier.weight(1f), NovaIcons.Search, url.isNotBlank(), loading)
                        if (loading) GhostButton("Durdur", onClear, Modifier.heightIn(min = 50.dp)) else GhostButton("Tarayıcı", { onBrowse(null) }, Modifier.heightIn(min = 50.dp), NovaIcons.Globe)
                    }
                }
            }
        }
        if (state is AnalysisState.Failed) item { FailurePanel(state.error, state.loginUrl, onBrowse, state.openUrl) }
        (state as? AnalysisState.Ready)?.media?.let { m -> m.file?.let { f -> item {
            Panel {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumb(m.thumbnail, MediaKind.FILE, Modifier.size(48.dp), f.headers)
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${f.sizeBytes?.let(Format::bytes) ?: "Boyut bilinmiyor"} · ${m.platform}", style = MaterialTheme.typography.bodySmall, color = nova.muted)
                        }
                        IconBtn(NovaIcons.Close, "Kapat", onClear, tint = nova.muted)
                    }
                    PrimaryButton("Dosyayı indir", { onDownloadFile(m) }, Modifier.fillMaxWidth(), NovaIcons.Download)
                }
            }
        } } }
        item {
            Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
                SectionCard(NovaIcons.Video, "Video", "Film, dizi, sosyal medya ve ses", Modifier.weight(1f).fillMaxHeight()) { onTab("video") }
                SectionCard(NovaIcons.Image, "Görsel", "Pixiv, galeriler ve ZIP", Modifier.weight(1f).fillMaxHeight()) { onTab("gorsel") }
            }
        }
        if (active.isNotEmpty()) {
            item { SectionTitle("Süren indirmeler") { live.values.sumOf { it.speed }.takeIf { it > 0 }?.let { Text(Format.speed(it), style = MaterialTheme.typography.titleSmall, color = nova.ok) } } }
            items(active.take(3), key = { "a${it.id}" }) { d -> MiniRow(d, live[d.id], { onTab("indirmeler") }, Modifier.animateItem()) }
        }
        if (recent.isNotEmpty()) {
            item { SectionTitle("Son indirilenler") }
            items(recent, key = { "r${it.id}" }) { d -> MiniRow(d, null, { onOpen(d) }, Modifier.animateItem()) }
        }
        if (storage.total > 0) item {
            Panel(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row { Text("Telefon depolaması", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = nova.text); Text("${Format.bytes(storage.free)} boş", style = MaterialTheme.typography.bodyMedium, color = nova.muted) }
                    val used = (storage.total - storage.free).toFloat() / storage.total
                    NovaProgress(used, color = if (used > .92f) nova.error else null)
                }
            }
        }
    }
}

@Composable
private fun SectionCard(icon: ImageVector, title: String, text: String, modifier: Modifier, onClick: () -> Unit) = Panel(modifier, onClick, 15.dp) {
    Box(Modifier.size(42.dp).clip(ControlShape).background(nova.accentSoft), Alignment.Center) { Icon(icon, null, Modifier.size(23.dp), nova.accentText) }
    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = nova.text)
    Text(text, style = MaterialTheme.typography.bodySmall, color = nova.muted)
}

@Composable
private fun MiniRow(d: DownloadEntity, live: LiveProgress?, onClick: () -> Unit, modifier: Modifier) = Panel(modifier.fillMaxWidth(), onClick, 10.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(d.thumbModel(), d.kind, Modifier.size(46.dp), d.imageHeaders())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(d.fileName.ifBlank { d.title }, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (d.status == DownloadStatus.RUNNING || d.status == DownloadStatus.PROCESSING) NovaProgress(live?.fraction)
            else Text(if (d.status == DownloadStatus.DONE) "${d.kind.label()} · ${Format.bytes(d.totalBytes)}" else statusText(d, live), style = MaterialTheme.typography.bodySmall, color = if (d.status == DownloadStatus.FAILED) nova.error else nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
