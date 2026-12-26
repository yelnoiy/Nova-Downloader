package com.nova.downloader

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.nova.downloader.core.Brand
import com.nova.downloader.core.MediaKind
import com.nova.downloader.ui.CardShape
import com.nova.downloader.ui.Ink
import com.nova.downloader.ui.Straw
import com.nova.downloader.ui.StrawShade
import com.nova.downloader.ui.WeaveBand
import com.nova.downloader.ui.color
import com.nova.downloader.ui.icon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
class HomeViewModel @Inject constructor(private val session: AnalysisSession, private val manager: DownloadManager, dao: DownloadDao, private val repo: SettingsRepository, private val updates: UpdateCenter, val bulk: BulkList) : ViewModel() {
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
    val bulk by vm.bulk.items.collectAsStateWithLifecycle()
    var bulkOpen by rememberSaveable { mutableStateOf(false) }
    // Bölüm açılmadan önce panoda duran bağlantı eklenmez; açıkken kopyalananlar eklenir.
    var seen by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(clip) { if (clip != null && clip != seen) { seen = clip; if (bulkOpen) vm.bulk.add(Urls.extractAll(Clipboard.text(context))) } }
    LaunchedEffect(focused, bulk) { if (focused) vm.bulk.wake() }
    LaunchedEffect(focused, settings.clipboardWatch) { clip = if (focused && settings.clipboardWatch) Urls.extract(Clipboard.text(context)) else null }
    HomeScreen(state, active, live, if (settings.keepHistory) recent else emptyList(), remember(recent) { readStorage() }, clip, vm::analyze, vm::clear, { vm.download(it, onQueued) }, onTab, onBrowse, { openDownload(context, it, recent, onPlay, onView) }, bulkOpen, bulk.size, { bulkOpen = !bulkOpen },
        { BulkPanel(bulk, vm.bulk::add, vm.bulk::remove, vm.bulk::retry, vm.bulk::clear, settings.clipboardWatch) { vm.bulk.download(it); onQueued() } }) {
        if (update is UpdateState.Available || update is UpdateState.Downloading || update is UpdateState.Ready) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            UpdatePanel("", true, update, {}, vm::getUpdate, { context.startActivity(vm.installIntent(it)) }, null) {}
            if (update is UpdateState.Available) GhostButton("Bu sürümü atla", { vm.skipUpdate() })
        }
    }
}

@Composable
fun HomeScreen(
    state: AnalysisState, active: List<DownloadEntity>, live: Map<Long, LiveProgress>, recent: List<DownloadEntity>, storage: Storage, clip: String?,
    onAnalyze: (String) -> Unit, onClear: () -> Unit, onDownloadFile: (MediaAnalysis) -> Unit, onTab: (String) -> Unit, onBrowse: (String?) -> Unit, onOpen: (DownloadEntity) -> Unit,
    bulkOpen: Boolean = false, bulkCount: Int = 0, onBulk: () -> Unit = {}, bulk: @Composable () -> Unit = {}, update: @Composable () -> Unit = {}
) {
    var url by rememberSaveable { mutableStateOf("") }
    var ignored by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val loading = state is AnalysisState.Loading
    LaunchedEffect(state) { if (state is AnalysisState.Loading) url = state.url }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item {
            val speed = live.values.sumOf { it.speed }
            Column {
                HangingBasket(loading, {
                    Text(Brand.NAME, style = MaterialTheme.typography.headlineMedium, color = nova.text)
                    Spacer(Modifier.weight(1f))
                    if (speed > 0) Text(Format.speed(speed), style = MaterialTheme.typography.titleMedium, color = nova.accentText)
                }) {
                    // Toplu bölüm açılınca tek bağlantı alanı yerini ona bırakır; böylece kaydırmadan ekrana sığar.
                    AnimatedVisibility(!bulkOpen || loading) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Zembile ne koyalım?", style = MaterialTheme.typography.headlineMedium, color = Ink)
                            UrlField(url, { url = it; if (state !is AnalysisState.Loading && state !is AnalysisState.Idle) onClear() }, { Clipboard.link(context)?.let { url = it } }, { if (url.isNotBlank()) onAnalyze(url) })
                            AnimatedVisibility(clip != null && clip != ignored && clip != url && !loading) {
                                Row(Modifier.fillMaxWidth().clip(ControlShape).background(Ink.copy(alpha = .12f)).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Panoda: ${clip?.let(Urls::host)}", Modifier.weight(1f).clickable(role = Role.Button) { clip?.let { url = it; onAnalyze(it) } }.padding(vertical = 14.dp), style = MaterialTheme.typography.titleSmall, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    IconBtn(NovaIcons.Close, "Öneriyi kapat", { ignored = clip }, tint = Ink)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryButton(if ((state as? AnalysisState.Loading)?.opening == true) "Sayfa açılıyor" else if (loading) "Aranıyor" else "Bul", { onAnalyze(url) }, Modifier.weight(1f), NovaIcons.Search, url.isNotBlank(), loading, ink = true)
                                if (loading) Box(Modifier.heightIn(min = 54.dp).clip(ControlShape).clickable(role = Role.Button, onClick = onClear).padding(horizontal = 16.dp), Alignment.Center) { Text("Durdur", style = MaterialTheme.typography.labelLarge, color = Ink) }
                            }
                        }
                    }
                    BulkHandle(bulkOpen, bulkCount, onBulk)
                    AnimatedVisibility(bulkOpen, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()) { bulk() }
                }
                update()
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
                KindTile(MediaKind.VIDEO, "Video ara", "Siteler ve ses", Modifier.weight(1f).fillMaxHeight()) { onTab("video") }
                KindTile(MediaKind.IMAGE, "Görsel ara", "Siteler ve giriş", Modifier.weight(1f).fillMaxHeight()) { onTab("gorsel") }
            }
        }
        if (active.isNotEmpty()) {
            item { SectionTitle("Yolda olanlar") }
            items(active.take(3), key = { "a${it.id}" }) { d -> MiniRow(d, live[d.id], { onTab("indirmeler") }, Modifier.animateItem()) }
        }
        if (recent.isNotEmpty()) {
            item { SectionTitle("Son inenler") }
            items(recent, key = { "r${it.id}" }) { d -> MiniRow(d, null, { onOpen(d) }, Modifier.animateItem()) }
        }
        if (storage.total > 0) item {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val used = (storage.total - storage.free).toFloat() / storage.total
                NovaProgress(used, color = if (used > .92f) nova.error else nova.muted)
                Text("Telefonda ${Format.bytes(storage.free)} boş yer var", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
            }
        }
    }
}

/** Ekranın üstünden iple sarkan sepet. Bağlantı aranırken hafifçe sallanır. */
@Composable
private fun HangingBasket(swinging: Boolean, header: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val angle = if (!swinging) 0f else rememberInfiniteTransition(label = "salınım").animateFloat(-1f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "salınım").value
    val rope = nova.accentText
    Box {
        Column(Modifier.graphicsLayer { rotationZ = angle; transformOrigin = TransformOrigin(.5f, 0f) }) {
            Canvas(Modifier.fillMaxWidth().height(116.dp)) {
                val w = 3.dp.toPx(); val top = Offset(size.width / 2, 66.dp.toPx())
                drawLine(rope, Offset(size.width / 2, 0f), top, w)
                drawLine(rope, top, Offset(18.dp.toPx(), size.height), w); drawLine(rope, top, Offset(size.width - 18.dp.toPx(), size.height), w)
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp, 5.dp, 36.dp, 36.dp)).background(Straw)) {
                WeaveBand(Modifier.height(14.dp), StrawShade)
                Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
        Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically, content = header)
    }
}

/** Türün renginde kısayol: yalnızca o türü arar, desteklenen siteleri gösterir. */
@Composable
private fun KindTile(kind: MediaKind, title: String, text: String, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.clip(CardShape).background(kind.color()).clickable(role = Role.Button, onClick = onClick).padding(14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically
) {
    Icon(kind.icon(), null, Modifier.size(26.dp), Ink)
    Column { Text(title, style = MaterialTheme.typography.titleMedium, color = Ink); Text(text, style = MaterialTheme.typography.bodySmall, color = Ink) }
}

@Composable
private fun MiniRow(d: DownloadEntity, live: LiveProgress?, onClick: () -> Unit, modifier: Modifier) = Box(modifier.fillMaxWidth().clip(ControlShape).clickable(role = Role.Button, onClick = onClick)) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumb(d.thumbModel(), d.kind, Modifier.size(54.dp), d.imageHeaders())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(d.fileName.ifBlank { d.title }, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (d.status == DownloadStatus.RUNNING || d.status == DownloadStatus.PROCESSING) NovaProgress(live?.fraction)
            else Text(if (d.status == DownloadStatus.DONE) "${d.kind.label()} · ${Format.bytes(d.totalBytes)}" else statusText(d, live), style = MaterialTheme.typography.bodySmall, color = if (d.status == DownloadStatus.FAILED) nova.error else nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
