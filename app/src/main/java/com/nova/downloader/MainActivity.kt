package com.nova.downloader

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
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.browser.BrowserScreen
import com.nova.downloader.core.*
import com.nova.downloader.engine.Notices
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
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(repo: SettingsRepository, private val session: AnalysisSession, updates: UpdateCenter) : ViewModel() {
    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val route = session.route
    val openDownloads = MutableStateFlow(false)
    val openHome = MutableStateFlow(false)
    init { viewModelScope.launch { val s = repo.settings.first(); if (s.autoUpdate) updates.check(true, s.skippedVersion) } }
    fun routed() = session.routed()
    fun shared(text: String) { session.submit(Urls.extract(text) ?: text); openHome.value = true }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            settings?.let { s ->
                NovaTheme(s.theme) {
                    val dark = nova.dark; val bar = nova.bg.toArgb()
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
private val tabs = listOf(Tab("ana", "Ana Sayfa", NovaIcons.Home), Tab("video", "Video", NovaIcons.Video), Tab("gorsel", "Görsel", NovaIcons.Image), Tab("indirmeler", "İndirmeler", NovaIcons.Download), Tab("ayarlar", "Ayarlar", NovaIcons.Settings))

/** Oynatıcı ve görüntüleyiciye verilecek içerik; adres çubuğuna sığmayan veriler burada taşınır. */
object Showing {
    var player by mutableStateOf<PlayerRequest?>(null)
    var viewer by mutableStateOf<ViewerRequest?>(null)
    var browserUrl by mutableStateOf<String?>(null)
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

    val queued = {
        // Bildirim izni ilk indirmede istenir; reddedilse de indirme sürer.
        if (Build.VERSION.SDK_INT >= 33 && !asked) { asked = true; permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        nav.tab("indirmeler")
    }
    val browse = { url: String? -> Showing.browserUrl = url; nav.navigate("tarayici") { launchSingleTop = true } }
    val play = { r: PlayerRequest -> Showing.player = r; nav.navigate("oynatici") { launchSingleTop = true } }
    val view = { r: ViewerRequest -> Showing.viewer = r; nav.navigate("gorsel-ac") { launchSingleTop = true } }
    val full = current in fullScreens

    BoxWithConstraints(Modifier.fillMaxSize().background(nova.bg)) {
        val wide = maxWidth >= 600.dp
        val insets = if (current == "oynatici" || current == "gorsel-ac") Modifier else Modifier.safeDrawingPadding()
        Row(Modifier.fillMaxSize().then(insets)) {
            if (wide && !full) Column(Modifier.fillMaxHeight().width(96.dp).padding(vertical = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                NovaMark(Modifier.padding(bottom = 14.dp)); tabs.forEach { TabItem(it, it.route == current, Modifier.fillMaxWidth()) { nav.tab(it.route) } }
            }
            Column(Modifier.weight(1f)) {
                NavHost(nav, "ana", Modifier.weight(1f).then(if (full) Modifier.fillMaxWidth() else Modifier.widthIn(max = 1100.dp).align(Alignment.CenterHorizontally)),
                    enterTransition = { fadeIn(tween(200)) + slideInVertically(tween(220)) { it / 40 } }, exitTransition = { fadeOut(tween(120)) }, popEnterTransition = { fadeIn(tween(200)) }, popExitTransition = { fadeOut(tween(120)) }) {
                    composable("ana") { HomeRoute({ nav.tab(it) }, browse, queued, play, view) }
                    composable("video") { VideoRoute(queued, { m, s -> play(PlayerRequest(s.previewUrl!!, m.title, s.headers)) }, browse) }
                    composable("gorsel") { ImageRoute(queued, { m, i -> view(ViewerRequest(m.images.map { ViewItem(it.url, it.thumbUrl, it.headers) }, i)) }, browse) }
                    composable("indirmeler") { DownloadsRoute(play, view) }
                    composable("ayarlar") { SettingsRoute() }
                    composable("tarayici") { BrowserScreen(Showing.browserUrl, { nav.popBackStack() }, { nav.tab("ana") }) }
                    composable("oynatici") { Showing.player?.let { PlayerScreen(it) { nav.popBackStack() } } }
                    composable("gorsel-ac") { Showing.viewer?.let { ViewerScreen(it) { nav.popBackStack() } } }
                }
                AnimatedVisibility(!wide && !full) {
                    Row(Modifier.fillMaxWidth().background(nova.surface).padding(horizontal = 4.dp, vertical = 5.dp)) { tabs.forEach { TabItem(it, it.route == current, Modifier.weight(1f)) { nav.tab(it.route) } } }
                }
            }
        }
    }
}

@Composable
private fun TabItem(tab: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color by animateColorAsState(if (selected) nova.accentText else nova.muted, label = "sekme")
    val bg by animateColorAsState(if (selected) nova.accentSoft else nova.accentSoft.copy(alpha = 0f), label = "sekme zemini")
    Column(modifier.heightIn(min = 54.dp).selectable(selected, role = Role.Tab, onClick = onClick).padding(vertical = 3.dp), Arrangement.spacedBy(2.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Box(Modifier.clip(ControlShape).background(bg).padding(horizontal = 15.dp, vertical = 4.dp)) { Icon(tab.icon, null, Modifier.size(22.dp), color) }
        Text(tab.title, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}
