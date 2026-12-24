package com.nova.downloader.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.analyzer.HtmlParser
import com.nova.downloader.analyzer.InstagramEmbed
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.analyzer.SniffedMedia
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.SessionStore
import com.nova.downloader.core.Urls
import com.nova.downloader.ui.*
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch
import org.json.JSONTokener
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/** Oturum çerezleri WebView'in uygulamaya özel deposunda durur; NOVA şifre görmez. */
@Singleton
class WebSessionStore @Inject constructor(settings: com.nova.downloader.core.SettingsRepository) : SessionStore {
    @Volatile private var enabled = true
    init { kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { settings.settings.collect { enabled = it.useSessions } } }

    // Google hesaplari otomatik isteklerde kisitlanabildigi icin YouTube oturumu hicbir zaman kullanilmaz.
    override fun cookieHeader(url: String): String? = if (!enabled || Urls.hostIs(url, "youtube.com", "youtu.be", "google.com", "googlevideo.com")) null else runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    override fun clear() {
        runCatching { CookieManager.getInstance().run { removeAllCookies(null); flush() }; WebStorage.getInstance().deleteAllData() }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BrowserModule {
    @Binds abstract fun sessions(x: WebSessionStore): SessionStore
    @Binds abstract fun sniffer(x: HiddenPage): PageSniffer
}

@HiltViewModel
class BrowserViewModel @Inject constructor(private val session: AnalysisSession) : ViewModel() {
    fun analyze(url: String) = session.submit(url)
    fun present(page: String, title: String, videos: List<SniffedMedia>, images: List<ImageItem>) = session.present(page, title, videos, images)
}

object MediaSniffer {
    /** Yayın parçaları (.ts, .m4s) tek başına anlamsızdır; yalnızca tam dosya ve yayın listeleri alınır. */
    fun isMedia(url: String): Boolean = Urls.isValid(url) && (".m3u8" in url || FileTypes.extOf(url) in setOf("m3u8", "mpd", "mp4", "webm", "mkv", "mov", "m4v", "mp3", "m4a", "flac", "wav", "aac"))
    fun headers(sent: Map<String, String>?): Map<String, String> = sent.orEmpty().filterKeys { it.equals("Referer", true) || it.equals("Origin", true) || it.equals("User-Agent", true) }
    /** Sayfanın o anki hâlinde (betikler çalıştıktan sonra) yazılı olan video adresleri. */
    fun inPage(html: String, page: String): List<String> = HtmlParser.parse(html, page).let { h -> h.videos.map { it.url } + h.manifests } +
        (if (Urls.hostIs(page, "instagram.com")) InstagramEmbed.parse(html) else null)?.items.orEmpty().mapNotNull { it.video }
    /** Bazı oynatıcılar dosyayı adreste aralık vererek parça parça ister; aralık atılınca tam dosya kalır. */
    fun whole(url: String): String = if ("bytestart=" !in url) url else url.replace(Regex("[?&](bytestart|byteend)=\\d*"), "").let { if ('?' in it) it else it.replaceFirst('&', '?') }
    fun address(input: String): String? = input.trim().takeIf { it.isNotEmpty() }?.let { Urls.normalize(it) ?: "https://duckduckgo.com/?q=" + URLEncoder.encode(it, "UTF-8") }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(startUrl: String?, onClose: () -> Unit, onAnalyzing: () -> Unit, vm: BrowserViewModel = hiltViewModel()) {
    var address by rememberSaveable { mutableStateOf(startUrl.orEmpty()) }
    var page by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(100) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    val found: SnapshotStateMap<String, Map<String, String>> = remember { mutableStateMapOf() }
    var images by remember { mutableStateOf<List<ImageItem>>(emptyList()) }
    var sheet by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val focus = LocalFocusManager.current

    fun go(text: String) { MediaSniffer.address(text)?.let { web?.loadUrl(it); address = it }; focus.clearFocus() }
    BackHandler { if (web?.canGoBack() == true) web?.goBack() else onClose() }
    DisposableEffect(Unit) { onDispose { CookieManager.getInstance().flush(); web?.apply { stopLoading(); destroy() }; web = null } }

    Column(Modifier.fillMaxSize().background(nova.bg)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(NovaIcons.Close, "Tarayıcıyı kapat", onClose)
            Row(Modifier.weight(1f).height(46.dp).clip(ControlShape).background(nova.surface).border(1.dp, nova.line, ControlShape).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (page.startsWith("http://")) NovaIcons.Alert else NovaIcons.Globe, null, Modifier.size(17.dp), if (page.startsWith("http://")) nova.warn else nova.muted)
                BasicTextField(address, { address = it }, Modifier.weight(1f).padding(start = 9.dp).semantics { contentDescription = "Adres" }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = nova.text), cursorBrush = SolidColor(nova.accentText),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { go(address) }),
                    decorationBox = { inner -> Box { if (address.isEmpty()) Text("Adres yaz veya ara", style = MaterialTheme.typography.bodyMedium, color = nova.muted); inner() } })
            }
            IconBtn(NovaIcons.Refresh, "Yenile", { web?.reload() })
        }
        if (progress < 100) NovaProgress(progress / 100f, Modifier.height(3.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
            WebView(context).apply {
                // Verilmezse yüksekliği ekrana göre hesaplayan sayfalar boş görünür.
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.apply {
                    javaScriptEnabled = true; domStorageEnabled = true; loadWithOverviewMode = true; useWideViewPort = true; builtInZoomControls = true; displayZoomControls = false
                    allowFileAccess = false; allowContentAccess = false; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; safeBrowsingEnabled = true
                }
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView, p: Int) { progress = p }
                    override fun onReceivedTitle(view: WebView, t: String?) { title = t.orEmpty() }
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.url.scheme !in setOf("http", "https")
                    override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { found.clear(); images = emptyList(); page = url; address = url }
                    override fun doUpdateVisitedHistory(view: WebView, url: String, reload: Boolean) { page = url; address = url; canBack = view.canGoBack(); canForward = view.canGoForward() }
                    override fun onPageFinished(view: WebView, url: String) { canBack = view.canGoBack(); canForward = view.canGoForward() }
                    // Arka plan iş parçacığında çağrılır; yalnızca adrese bakar, isteği değiştirmez.
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val url = request.url.toString()
                        if (MediaSniffer.isMedia(url)) { val h = MediaSniffer.headers(request.requestHeaders); view.post { found[MediaSniffer.whole(url)] = h } }
                        return null
                    }
                }
                setDownloadListener { url, _, _, _, _ -> if (Urls.isValid(url)) { vm.analyze(url); onAnalyzing() } }
                PageHook.attach(this) { u, h -> found.putIfAbsent(MediaSniffer.whole(u), h) }
                web = this
                startUrl?.takeIf { it.isNotBlank() }?.let { loadUrl(it) }
            }
        })
        if (page.isEmpty()) Box(Modifier.fillMaxSize().background(nova.bg).padding(32.dp), Alignment.Center) {
            Text(if (startUrl.isNullOrBlank()) "Yukarıya bir adres yaz. Videoyu sayfada başlatınca NOVA onu burada bulur." else "Sayfa açılıyor", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        }
        }
        Row(Modifier.fillMaxWidth().background(nova.surface).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(NovaIcons.Back, "Önceki sayfa", { web?.goBack() }, enabled = canBack)
            IconBtn(NovaIcons.Forward, "Sonraki sayfa", { web?.goForward() }, enabled = canForward)
            Spacer(Modifier.weight(1f))
            PrimaryButton(if (found.isEmpty()) "Medyayı bul" else "${found.size} video/ses bulundu", {
                val w = web ?: return@PrimaryButton
                w.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                    val html = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                    if (html != null && Urls.isValid(page)) {
                        MediaSniffer.inPage(html, page).forEach { u -> found.putIfAbsent(MediaSniffer.whole(u), emptyMap()) }; images = HtmlParser.parse(html, page).images
                    }
                    sheet = true
                }
            }, icon = NovaIcons.Download, enabled = page.isNotEmpty())
        }
    }
    if (sheet) ModalBottomSheet({ sheet = false }, containerColor = nova.surface) {
        FoundSheet(found.keys.sortedBy { FileTypes.extOf(it) !in FileTypes.manifest }, images, { v, i -> sheet = false; vm.present(page, title, v.map { SniffedMedia(it, found[it].orEmpty()) }, i); onAnalyzing() }, { sheet = false; vm.analyze(page); onAnalyzing() })
    }
}

@Composable
fun FoundSheet(videos: List<String>, images: List<ImageItem>, onPick: (List<String>, List<ImageItem>) -> Unit, onAnalyzePage: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { SectionTitle("Bu sayfada bulunanlar") }
        if (videos.size > 1) item { PrimaryButton("Hepsini kaliteleriyle göster", { onPick(videos, emptyList()) }, Modifier.fillMaxWidth(), NovaIcons.Video) }
        if (videos.isEmpty() && images.isEmpty()) item { Text("Henüz medya görünmüyor. Videoyu sayfada başlatıp yeniden dene ya da sayfayı analiz ettir.", style = MaterialTheme.typography.bodyMedium, color = nova.muted) }
        items(videos) { u ->
            Panel(onClick = { onPick(listOf(u), emptyList()) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(NovaIcons.Video, null, Modifier.size(22.dp), nova.accentText)
                    Column(Modifier.weight(1f)) {
                        Text(com.nova.downloader.core.Names.fromUrl(u), style = MaterialTheme.typography.titleSmall, color = nova.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Urls.host(u), style = MaterialTheme.typography.bodySmall, color = nova.muted, maxLines = 1)
                    }
                    Tag(FileTypes.extOf(u).ifEmpty { "yayın" }.uppercase(), color = nova.accentText)
                }
            }
        }
        if (images.isNotEmpty()) item { GhostButton("${images.size} görseli göster", { onPick(emptyList(), images) }, Modifier.fillMaxWidth(), NovaIcons.Image) }
        item { GhostButton("Sayfayı analiz et", onAnalyzePage, Modifier.fillMaxWidth(), NovaIcons.Search) }
    }
}
