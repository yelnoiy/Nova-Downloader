package com.nova.downloader

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import com.nova.downloader.database.DownloadDao
import com.nova.downloader.database.DownloadEntity
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.shape.CircleShape
import com.nova.downloader.ui.Ink
import com.nova.downloader.ui.ControlShape
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.browser.BrowserScreen
import com.nova.downloader.core.*
import com.nova.downloader.engine.DownloadManager
import com.nova.downloader.engine.Notices
import com.nova.downloader.engine.Tray
import com.nova.downloader.engine.YtDlp
import com.nova.downloader.image.ImageRoute
import com.nova.downloader.settings.SettingsRoute
import com.nova.downloader.settings.UpdateCenter
import com.nova.downloader.ui.*
import com.nova.downloader.video.VideoRoute
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(repo: SettingsRepository, private val session: AnalysisSession, updates: UpdateCenter, dao: DownloadDao, private val manager: DownloadManager, val vault: Vault) : ViewModel() {
    val waiting = dao.observeActive().map { it.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val route = session.route
    val tray = manager.tray
    val live = manager.live
    fun traySeen(t: Tray) = manager.dismissTray(t)
    val openDownloads = MutableStateFlow(false)
    val openHome = MutableStateFlow(false)
    init { viewModelScope.launch { val s = repo.settings.first(); if (s.autoUpdate) updates.check(true, s.skippedVersion) } }
    fun routed() = session.routed()
    fun shared(text: String) {
        val url = Urls.extract(text) ?: text
        Playlists.only(url)?.let { openPlaylist.value = it; return }
        session.submit(url); openHome.value = true
    }
    val openPlaylist = MutableStateFlow<String?>(null)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    @Inject lateinit var yt: YtDlp

    override fun onStart() { super.onStart(); yt.keepReady(true) }
    // Uygulamadan çıkılınca kilitli klasör yeniden kilitlenir.
    override fun onStop() { yt.keepReady(false); vm.vault.open.value = false; super.onStop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Tarayıcı altyapısı ilk istekte yüklenirse o istek gecikir; önceden hazırlanır.
        lifecycleScope.launch(Dispatchers.IO) { runCatching { android.webkit.WebSettings.getDefaultUserAgent(applicationContext) } }
        if (savedInstanceState == null) handle(intent)
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            settings?.let { s ->
                NovaTheme(s.theme, s.glass, s.accent) {
                    val dark = nova.dark; val bar = android.graphics.Color.TRANSPARENT
                    LaunchedEffect(dark) { val style = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else SystemBarStyle.light(bar, bar); enableEdgeToEdge(style, style) }
                    NovaRoot(vm)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }

    private fun handle(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let(vm::shared)
        if (i?.getBooleanExtra(Notices.EXTRA_DOWNLOADS, false) == true) vm.openDownloads.value = true
    }
}

private data class Tab(val route: String, val title: String, val icon: ImageVector)
private val tabs = listOf(Tab("ana", "Ana Sayfa", NovaIcons.Home), Tab("tarayici", "Tarayıcı", NovaIcons.Globe), Tab("indirmeler", "İndirmeler", NovaIcons.Basket), Tab("ayarlar", "Ayarlar", NovaIcons.Settings))

/** Oynatıcı ve görüntüleyiciye verilecek içerik; adres çubuğuna sığmayan veriler burada taşınır. */
object Showing {
    var player by mutableStateOf<PlayerRequest?>(null)
    var viewer by mutableStateOf<ViewerRequest?>(null)
    var browserUrl by mutableStateOf<String?>(null)
    var playlist by mutableStateOf<String?>(null)
    var editor by mutableStateOf<DownloadEntity?>(null)
}

private val fullScreens = setOf("oynatici", "gorsel-ac", "tarayici")

/** Ana sayfaya "restoreState" ile gidilmez: az önce kapatılan ekranı (örneğin tarayıcıyı) geri açar. */
private fun NavHostController.tab(route: String) {
    popBackStack("ana", inclusive = false, saveState = currentDestination?.route !in fullScreens)
    if (route != "ana") navigate(route) { launchSingleTop = true; restoreState = true }
}

@Composable
private fun NovaRoot(vm: MainViewModel) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route
    val downloads by vm.openDownloads.collectAsStateWithLifecycle()
    val home by vm.openHome.collectAsStateWithLifecycle()
    val route by vm.route.collectAsStateWithLifecycle()
    var asked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Sıra önemli: önce ana ekran, ardından analizin sonucu açılır.
    LaunchedEffect(home, route, current != null) {
        if (current == null) return@LaunchedEffect
        if (home) { nav.tab("ana"); vm.openHome.value = false }
        route?.let { nav.tab(if (it == Section.IMAGE) "gorsel" else if (it == Section.VIDEO) "video" else "ana"); vm.routed() }
    }
    LaunchedEffect(downloads, current != null) { if (downloads && current != null) { nav.tab("indirmeler"); vm.openDownloads.value = false } }

    val playlist = { id: String -> Showing.playlist = id; nav.navigate("liste") { launchSingleTop = true } }
    val list by vm.openPlaylist.collectAsStateWithLifecycle()
    LaunchedEffect(list, current != null) { list?.let { if (current != null) { nav.tab("ana"); playlist(it); vm.openPlaylist.value = null } } }

    val queued = {
        // Bildirim izni ilk indirmede istenir; reddedilse de indirme sürer.
        if (Build.VERSION.SDK_INT >= 33 && !asked) { asked = true; permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        // Ana sayfadan ayrılınmaz; ilerleme ve sonuç alttaki şeritte görünür.
        nav.tab("ana")
    }
    val browse = { url: String? -> Showing.browserUrl = url; nav.navigate("tarayici") { launchSingleTop = true } }
    val play = { r: PlayerRequest -> Showing.player = r; nav.navigate("oynatici") { launchSingleTop = true } }
    val view = { r: ViewerRequest -> Showing.viewer = r; nav.navigate("gorsel-ac") { launchSingleTop = true } }
    val edit = { d: DownloadEntity -> Showing.editor = d; nav.navigate("duzenle") { launchSingleTop = true } }
    val full = current in fullScreens
    val tray by vm.tray.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val prefs by vm.settings.collectAsStateWithLifecycle()
    val bar = prefs?.trayBar != false
    val waiting by vm.waiting.collectAsStateWithLifecycle()
    // Video ve görsel araması ana sayfanın altındadır.
    val section = if (current == "video" || current == "gorsel" || current == "liste" || current == "duzenle") "ana" else if (current == "kilitli") "indirmeler" else current
    val open = { t: Tab -> if (t.route == "tarayici") browse(null) else nav.tab(t.route) }
    val badge = { t: Tab -> if (t.route == "indirmeler") waiting else 0 }

    // Kilitli klasördeki içerik ekran görüntüsünde ve son uygulamalar ekranında görünmez; kilitlenince ekrandan kalkar.
    val unlocked by vm.vault.open.collectAsStateWithLifecycle()
    val secret = current == "kilitli" || current == "oynatici" && Showing.player?.secret == true || current == "gorsel-ac" && Showing.viewer?.secret == true
    val window = (LocalContext.current as? android.app.Activity)?.window
    LaunchedEffect(secret) { if (secret) window?.addFlags(FLAG_SECURE) else window?.clearFlags(FLAG_SECURE) }
    // Klasörden başka ekrana geçilince de kilitlenir; geri dönülünce yeniden sorulur.
    LaunchedEffect(secret) { if (!secret) vm.vault.open.value = false }
    LaunchedEffect(secret, unlocked) { if (secret && !unlocked && current != "kilitli") nav.popBackStack("kilitli", false) }
    val note by vm.vault.message.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(note) { note?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show(); vm.vault.message.value = null } }

    val glass = LocalGlass.current
    val backdrop = rememberBackdrop()
    val density = LocalDensity.current
    var barHeight by remember { mutableStateOf(0.dp) }
    // Klavye açıkken içerik klavyenin üstünde biter ve sekmeler gizlenir; yazılan alan arkada kalmaz.
    val keyboard = with(density) { WindowInsets.ime.getBottom(this).toDp() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        val bare = current == "oynatici" || current == "gorsel-ac"
        // Çubuklar içeriğin üstünde yüzer; içerik ekranın altına kadar uzanıp arkalarından geçer.
        Box(Modifier.fillMaxSize().backdropSource(backdrop, glass && glassSupported && !full).ambient()) {
            Row(Modifier.fillMaxSize().then(if (bare) Modifier else if (full) Modifier.safeDrawingPadding() else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(bottom = keyboard))) {
                if (wide && !full) Column(Modifier.fillMaxHeight().width(96.dp).padding(vertical = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                    NovaMark(Modifier.padding(bottom = 14.dp)); tabs.forEach { TabItem(it, it.route == section, badge(it), Modifier.fillMaxWidth(), true) { open(it) } }
                }
                Column(Modifier.weight(1f)) {
                    CompositionLocalProvider(LocalBottomSpace provides if (full) 0.dp else (barHeight - keyboard).coerceAtLeast(0.dp)) {
                        NavHost(nav, "ana", Modifier.weight(1f).then(if (full) Modifier.fillMaxWidth() else Modifier.widthIn(max = 1100.dp).align(Alignment.CenterHorizontally)),
                            enterTransition = { fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 40 } }, exitTransition = { fadeOut(tween(120)) }, popEnterTransition = { fadeIn(tween(200)) }, popExitTransition = { fadeOut(tween(120)) }) {
                            composable("ana") { HomeRoute({ nav.tab(it) }, browse, queued, play, view, playlist, edit) }
                            composable("video") { VideoRoute(queued, { m, s -> play(PlayerRequest(s.previewUrl!!, m.title, s.headers + s.previewHeaders, audio = s.previewAudio)) }, browse, { nav.popBackStack() }, playlist) }
                            composable("liste") { Showing.playlist?.let { PlaylistRoute(it, { nav.popBackStack() }, queued) } }
                            composable("gorsel") { ImageRoute(queued, { m, i -> view(ViewerRequest(m.images.map { ViewItem(it.url, it.thumbUrl, it.headers) }, i)) }, browse, { nav.popBackStack() }) }
                            composable("indirmeler") { DownloadsRoute({ nav.navigate("kilitli") { launchSingleTop = true } }, play, view, edit) }
                            composable("duzenle") { Showing.editor?.let { EditorRoute(it, { nav.popBackStack() }, queued) } }
                            composable("kilitli") { VaultRoute({ nav.popBackStack() }, play, view) }
                            composable("ayarlar") { SettingsRoute(Shortcuts::tile, Shortcuts::widget) }
                            composable("tarayici") { BrowserScreen(Showing.browserUrl, { nav.popBackStack() }, { nav.tab("ana") }) }
                            composable("oynatici") { Showing.player?.let { PlayerScreen(it) { nav.popBackStack() } } }
                            composable("gorsel-ac") { Showing.viewer?.let { ViewerScreen(it) { nav.popBackStack() } } }
                        }
                    }
                    if (full && !bare) TrayBar(tray, live, vm::traySeen, { nav.tab("indirmeler") }, shown = bar)
                }
            }
        }
        if (!full) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { barHeight = with(density) { it.height.toDp() } }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(start = if (wide) 96.dp else 0.dp)) {
            TrayBar(tray, live, vm::traySeen, { nav.tab("indirmeler") }, backdrop, bar)
            if (!wide && keyboard == 0.dp) NavBar(section, badge, backdrop, open)
        }
    }
}

private const val FLAG_SECURE = android.view.WindowManager.LayoutParams.FLAG_SECURE

@Composable
private fun NavBar(section: String?, badge: (Tab) -> Int, backdrop: Backdrop, onOpen: (Tab) -> Unit) {
    val at = tabs.indexOfFirst { it.route == section }.coerceAtLeast(0).toFloat()
    // Gidilen yöndeki kenar önden koşar, arkadaki yetişir.
    val before = remember { floatArrayOf(at) }
    val right = remember(at) { (at >= before[0]).also { before[0] = at } }
    val quick = spring<Float>(.72f, 520f); val slow = spring<Float>(.8f, 190f)
    val start by animateFloatAsState(at, if (right) slow else quick, label = "damla başı")
    val end by animateFloatAsState(at + 1, if (right) quick else slow, label = "damla sonu")
    val glass = LocalGlass.current; val drop = if (glass) nova.accentSoft.copy(alpha = .82f) else nova.accentSoft
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp).liquidGlass(backdrop, CircleShape, 35.dp).padding(6.dp)
        .drawBehind { val w = size.width / tabs.size; droplet(minOf(start, end - .6f) * w, end * w, drop, glass) }) { tabs.forEach { TabItem(it, it.route == section, badge(it), Modifier.weight(1f), false) { onOpen(it) } } }
}

@Composable
private fun TabItem(tab: Tab, selected: Boolean, badge: Int, modifier: Modifier, filled: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected && filled) nova.accentSoft else nova.accentSoft.copy(alpha = 0f), label = "sekme zemini")
    Column(modifier.heightIn(min = 58.dp).clip(CircleShape).background(bg).selectable(selected, role = Role.Tab, onClick = onClick), Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Box {
            Box(Modifier.padding(horizontal = 12.dp)) { Icon(tab.icon, null, Modifier.size(22.dp), if (selected) nova.accentText else if (LocalGlass.current) nova.text else nova.muted) }
            if (badge > 0) Text(if (badge > 99) "99+" else "$badge", Modifier.align(Alignment.TopEnd).clip(CircleShape).background(nova.video).padding(horizontal = 5.dp), style = MaterialTheme.typography.labelSmall, color = Ink)
        }
        Text(tab.title, style = MaterialTheme.typography.labelMedium, color = if (selected) nova.accentText else if (LocalGlass.current) nova.text else nova.muted, maxLines = 1)
    }
}
