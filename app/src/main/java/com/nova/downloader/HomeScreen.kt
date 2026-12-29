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
import androidx.compose.ui.graphics.vector.ImageVector
import com.nova.downloader.core.Brand
import com.nova.downloader.core.MediaKind
import com.nova.downloader.ui.CardShape
import com.nova.downloader.ui.Ink
import com.nova.downloader.ui.color
import com.nova.downloader.ui.icon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.nova.downloader.engine.ConvertOptions
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.engine.Requests
import com.nova.downloader.engine.Stored
import com.nova.downloader.settings.Storage
import com.nova.downloader.settings.UpdateCenter
import com.nova.downloader.settings.UpdatePanel
import com.nova.downloader.settings.UpdateState
import com.nova.downloader.settings.readStorage
import com.nova.downloader.ui.*
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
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
    /** Bulunan dosya kayıt klasöründe zaten duruyorsa o dosya. */
    val twin = session.home.map { s -> (s as? AnalysisState.Ready)?.media?.let { m -> m.file?.let { manager.twins(listOf(Requests.file(m, it))).first() } } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun download(m: MediaAnalysis, done: () -> Unit) = viewModelScope.launch { manager.enqueue(listOf(Requests.file(m, m.file!!))); session.clear(null); done() }
    fun convert(d: DownloadEntity, o: ConvertOptions, done: () -> Unit) = viewModelScope.launch { manager.enqueue(listOf(Requests.convert(d, o))); done() }
    fun getUpdate() = updates.download()
    fun installIntent(f: java.io.File) = updates.installIntent(f)
    fun skipUpdate() = viewModelScope.launch { (update.value as? UpdateState.Available)?.let { u -> repo.update { it.copy(skippedVersion = u.info.versionCode) } }; updates.dismiss() }
}

@Composable
fun HomeRoute(onTab: (String) -> Unit, onBrowse: (String?) -> Unit, onQueued: () -> Unit, onPlay: (PlayerRequest) -> Unit, onView: (ViewerRequest) -> Unit, onPlaylist: (String) -> Unit, onEdit: (DownloadEntity) -> Unit = {}, vm: HomeViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val twin by vm.twin.collectAsStateWithLifecycle()
    // Android panoyu yalnızca pencere odaktayken okutur.
    val focused = LocalWindowInfo.current.isWindowFocused
    var clip by remember { mutableStateOf<String?>(null) }
    val bulk by vm.bulk.items.collectAsStateWithLifecycle()
    var bulkOpen by rememberSaveable { mutableStateOf(false) }
    // Bölüm açılmadan önce panoda duran bağlantı eklenmez; açıkken kopyalananlar eklenir.
    var seen by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(clip) { if (clip != null && clip != seen) { seen = clip; if (bulkOpen) vm.bulk.add(Urls.extractAll(Clipboard.text(context)).filter { Playlists.only(it) == null }) } }
    LaunchedEffect(focused, bulk) { if (focused) vm.bulk.wake() }
    LaunchedEffect(focused, settings.clipboardWatch) { clip = if (focused && settings.clipboardWatch) Urls.extract(Clipboard.text(context)) else null }
    val convert = rememberConvertPicker { d, o -> vm.convert(d, o, onQueued) }
    val edit = rememberEditPicker(onEdit)
    HomeScreen(state, active, live, if (settings.keepHistory) recent else emptyList(), remember(recent) { readStorage() }, clip, { u -> Playlists.only(u)?.let(onPlaylist) ?: vm.analyze(u) }, vm::clear, { vm.download(it, onQueued) }, onTab, onBrowse, { openDownload(context, it, recent, onPlay, onView) }, bulkOpen, bulk.size, { bulkOpen = !bulkOpen },
        { BulkPanel(bulk, vm.bulk::add, vm.bulk::remove, vm.bulk::retry, vm.bulk::clear, settings.clipboardWatch) { vm.bulk.download(it); QuickWorker.start(context); onQueued() } }, convert, edit, twin) {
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
    bulkOpen: Boolean = false, bulkCount: Int = 0, onBulk: () -> Unit = {}, bulk: @Composable () -> Unit = {}, onConvert: () -> Unit = {}, onEdit: () -> Unit = {}, twin: Stored? = null, update: @Composable () -> Unit = {}
) {
    var url by rememberSaveable { mutableStateOf("") }
    var ignored by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val loading = state is AnalysisState.Loading
    LaunchedEffect(state) { if (state is AnalysisState.Loading) url = state.url }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 20.dp + LocalBottomSpace.current), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hero(loading, live.values.sumOf { it.speed }, if (bulkOpen && !loading) "Hepsini birden koy" else "Zembile ne koyalım?", bulkCount) {
                    // Toplu bölüm açılınca tek bağlantı alanı yerini ona bırakır; böylece kaydırmadan ekrana sığar.
                    AnimatedVisibility(!bulkOpen || loading) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            UrlField(url, { url = it; if (state !is AnalysisState.Loading && state !is AnalysisState.Idle) onClear() }, { Clipboard.link(context)?.let { url = it } }, { if (url.isNotBlank()) onAnalyze(url) })
                            AnimatedVisibility(clip != null && clip != ignored && clip != url && !loading) {
                                Row(Modifier.fillMaxWidth().clip(ControlShape).background(Cream.copy(alpha = .12f)).padding(start = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Panoda: ${clip?.let(Urls::host)}", Modifier.weight(1f).clickable(role = Role.Button) { clip?.let { url = it; onAnalyze(it) } }.padding(vertical = 14.dp), style = MaterialTheme.typography.titleSmall, color = Cream, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    IconBtn(NovaIcons.Close, "Öneriyi kapat", { ignored = clip }, tint = Cream)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PrimaryButton(if ((state as? AnalysisState.Loading)?.opening == true) "Sayfa açılıyor" else if (loading) "Aranıyor" else "Bul", { onAnalyze(url) }, Modifier.weight(1f), NovaIcons.Search, url.isNotBlank(), loading, hero = true)
                                if (loading) Box(Modifier.heightIn(min = 56.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClear).padding(horizontal = 18.dp), Alignment.Center) { Text("Durdur", style = MaterialTheme.typography.labelLarge, color = Cream) }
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
                    twin?.let { TwinNotice(it.name, Format.bytes(it.size)) }
                    PrimaryButton(if (twin != null) "Yine de indir" else "Dosyayı indir", { onDownloadFile(m) }, Modifier.fillMaxWidth(), NovaIcons.Download)
                }
            }
        } } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
                    HomeTile(MediaKind.VIDEO.icon(), MediaKind.VIDEO.color(), "Video ara", "Siteler ve ses", Modifier.weight(1f).fillMaxHeight()) { onTab("video") }
                    HomeTile(MediaKind.IMAGE.icon(), MediaKind.IMAGE.color(), "Görsel ara", "Siteler ve giriş", Modifier.weight(1f).fillMaxHeight()) { onTab("gorsel") }
                }
                Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
                    HomeTile(NovaIcons.Refresh, nova.audio, "Dönüştür", "MP3 yap ya da küçült", Modifier.weight(1f).fillMaxHeight(), onConvert)
                    HomeTile(NovaIcons.Cut, nova.file, "Düzenle", "Kes, döndür, birleştir", Modifier.weight(1f).fillMaxHeight(), onEdit)
                }
            }
        }
        if (active.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Yolda olanlar", Modifier.padding(horizontal = 6.dp))
                Panel(padding = 8.dp) { active.take(3).forEach { d -> key(d.id) { MiniRow(d, live[d.id]) { onTab("indirmeler") } } } }
            }
        }
        if (recent.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("Son inenler", Modifier.padding(horizontal = 6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) { items(recent, key = { it.id }) { d -> RecentCard(d, { onOpen(d) }, Modifier.animateItem()) } }
            }
        }
        if (storage.total > 0) item {
            Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val used = (storage.total - storage.free).toFloat() / storage.total
                Text("Telefonda ${Format.bytes(storage.free)} boş yer var", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
                NovaProgress(used, color = if (used > .92f) nova.error else nova.muted)
            }
        }
    }
}

/** Nar panosu: başlık, ipte sallanan zembil ve bağlantı alanı. */
@Composable
private fun Hero(busy: Boolean, speed: Long, title: String, fruits: Int, content: @Composable ColumnScope.() -> Unit) = Box(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(34.dp)).background(Brush.verticalGradient(listOf(nova.heroLight, nova.heroDeep))).then(if (LocalGlass.current) Modifier.glassRim(RoundedCornerShape(34.dp), .5f, .16f) else Modifier)
) {
    HeroBasket(busy, fruits, Modifier.align(Alignment.TopEnd).padding(end = 18.dp).size(112.dp, 142.dp))
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.fillMaxWidth().heightIn(min = 112.dp).padding(start = 6.dp, end = 122.dp), Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(Brand.NAME, style = MaterialTheme.typography.titleMedium, color = nova.spark)
                if (speed > 0) Text(Format.speed(speed), Modifier.clip(CircleShape).background(Cream.copy(alpha = .16f)).padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, color = Cream, maxLines = 1)
            }
            Text(title, style = MaterialTheme.typography.headlineMedium, color = Cream)
        }
        content()
    }
}

/** Pencereden sarkıtılan zembil. Toplu listedeki her bağlantı içine renkli bir meyve ekler; arama sürerken sallanır. */
@Composable
private fun HeroBasket(swinging: Boolean, fruits: Int, modifier: Modifier) {
    val angle = if (!swinging) 0f else rememberInfiniteTransition(label = "salınım").animateFloat(-7f, 7f, infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "salınım").value
    val filled by animateFloatAsState(fruits.coerceAtMost(5).toFloat(), tween(450), label = "meyve")
    val colors = listOf(nova.image, nova.video, nova.file, nova.audio, nova.spark)
    Canvas(modifier.graphicsLayer { rotationZ = angle; transformOrigin = TransformOrigin(.5f, 0f) }) {
        val w = size.width; val h = size.height; val rim = h * .56f; val rope = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
        drawLine(Cream, Offset(w / 2, 0f), Offset(w / 2, h * .24f), rope.width)
        drawPath(Path().apply { moveTo(w * .1f, rim); quadraticTo(w * .2f, h * .27f, w / 2, h * .24f); quadraticTo(w * .8f, h * .27f, w * .9f, rim) }, Cream, style = rope)
        // Meyveler ağzın arkasında durur, sırayla yükselir.
        for ((i, x) in listOf(.5f, .28f, .72f, .39f, .61f).withIndex().reversed()) {
            val up = (filled - i).coerceIn(0f, 1f); if (up == 0f) continue
            val r = w * .125f; val y = rim + r - (if (i < 3) r * 1.45f else r * 2.1f) * up
            drawCircle(colors[i], r, Offset(w * x, y)); drawLine(Ink, Offset(w * x, y - r * .75f), Offset(w * x + r * .25f, y - r * 1.25f), 2.dp.toPx(), StrokeCap.Round)
        }
        val body = Path().apply { moveTo(w * .06f, rim); lineTo(w * .94f, rim); lineTo(w * .84f, h * .88f); quadraticTo(w * .81f, h * .98f, w * .7f, h * .98f); lineTo(w * .3f, h * .98f); quadraticTo(w * .19f, h * .98f, w * .16f, h * .88f); close() }
        clipPath(body) {
            drawRect(BasketShade)
            val rows = 4; val cell = w * .17f; val rh = (h - rim) / rows; val g = 1.5.dp.toPx()
            for (r in 0 until rows) for (c in -1..6) drawRoundRect(if ((r + c) % 2 == 0) BasketLight else BasketMid, Offset(c * cell + (if (r % 2 == 0) 0f else cell / 2) + g, rim + r * rh + g), Size(cell - g * 2, rh - g * 2), CornerRadius(4.dp.toPx()))
        }
        drawRoundRect(BasketLight, Offset(0f, rim - 5.dp.toPx()), Size(w, 12.dp.toPx()), CornerRadius(6.dp.toPx()))
    }
}
private val BasketLight = Color(0xFFFFDFA3)
private val BasketMid = Color(0xFFF2BC6B)
private val BasketShade = Color(0xFFC98638)

@Composable
private fun HomeTile(icon: ImageVector, color: Color, title: String, text: String, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.glassCard(CardShape).clickable(role = Role.Button, onClick = onClick).padding(14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically
) {
    Badge(icon, color)
    Column { Text(title, style = MaterialTheme.typography.titleSmall, color = nova.text); Text(text, style = MaterialTheme.typography.bodySmall, color = nova.muted) }
}

@Composable
private fun MiniRow(d: DownloadEntity, live: LiveProgress?, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(ControlShape).clickable(role = Role.Button, onClick = onClick).padding(8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically
) {
    Thumb(d.thumbModel(), d.kind, Modifier.size(52.dp), d.imageHeaders())
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(d.fileName.ifBlank { d.title }, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (d.status == DownloadStatus.RUNNING || d.status == DownloadStatus.PROCESSING) NovaProgress(live?.fraction)
        else Text(statusText(d, live), style = MaterialTheme.typography.bodySmall, color = if (d.status == DownloadStatus.FAILED) nova.error else nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun RecentCard(d: DownloadEntity, onClick: () -> Unit, modifier: Modifier) = Column(modifier.width(150.dp).glassCard(CardShape).clickable(role = Role.Button, onClick = onClick)) {
    Thumb(d.thumbModel(), d.kind, Modifier.fillMaxWidth().height(104.dp), d.imageHeaders())
    Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
        Text(d.fileName.ifBlank { d.title }, style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${d.kind.label()} · ${Format.bytes(d.totalBytes)}", style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
