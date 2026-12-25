package com.nova.downloader.browser

import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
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
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import com.nova.downloader.analyzer.AnalysisSession
import com.nova.downloader.analyzer.HtmlParser
import com.nova.downloader.analyzer.ImageBasket
import com.nova.downloader.analyzer.InstagramEmbed
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.analyzer.SniffedMedia
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.SearchEngine
import com.nova.downloader.core.SessionStore
import com.nova.downloader.core.Urls
import com.nova.downloader.ui.*
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.components.SingletonComponent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/** Oturum çerezleri WebView'in uygulamaya özel deposunda durur; uygulama şifre görmez. */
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
class BrowserViewModel @Inject constructor(private val session: AnalysisSession, val basket: ImageBasket, settings: com.nova.downloader.core.SettingsRepository) : ViewModel() {
    val search = settings.settings.map { it.search }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchEngine.GOOGLE)
    fun pickCollected() = session.collected(basket.state.value.items)
    fun analyze(url: String) = session.submit(url)
    fun present(page: String, title: String, videos: List<SniffedMedia>, images: List<ImageItem>) = session.present(page, title, videos, images)
}

object MediaSniffer {
    /** Yayın parçaları (.ts, .m4s) tek başına anlamsızdır; yalnızca tam dosya ve yayın listeleri alınır. */
    fun isMedia(url: String): Boolean = Urls.isValid(url) && (".m3u8" in url || FileTypes.extOf(url) in setOf("m3u8", "mpd", "mp4", "webm", "mkv", "mov", "m4v", "mp3", "m4a", "flac", "wav", "aac"))
    fun headers(sent: Map<String, String>?): Map<String, String> = sent.orEmpty().filterKeys { it.equals("Referer", true) || it.equals("Origin", true) || it.equals("User-Agent", true) }
    /** Sayfanın o anki hâlinde (betikler çalıştıktan sonra) yazılı olan video adresleri. */
    fun inPage(html: String, page: String): List<String> = HtmlParser.parse(html, page).let { h -> h.videos.map { it.url } + h.manifests } +
        (if (Urls.hostIs(page, "instagram.com")) InstagramEmbed.parse(html, InstagramEmbed.code(page)) else null)?.items.orEmpty().mapNotNull { it.video }
    /** Instagram'da gönderinin tam boy fotoğrafları, diğer sitelerde sayfadaki görseller. */
    fun images(html: String, page: String): List<ImageItem> {
        val post = if (Urls.hostIs(page, "instagram.com")) InstagramEmbed.code(page)?.let { InstagramEmbed.parse(html, it) } else null
        return post?.items.orEmpty().filter { !it.isVideo }.mapNotNull { p -> p.image?.let { ImageItem(it, p.thumb ?: it, width = p.width, height = p.height, headers = mapOf("Referer" to "https://www.instagram.com/")) } }
            .ifEmpty { HtmlParser.parse(html, page).images }
    }
    /**
     * Sayfada yüklenmiş, daha önce bildirilmemiş görselleri küçük bir HTML olarak verir; sayfayı değiştirmez.
     * Liste boşaltılınca (tur değişince) aynı sayfadakiler yeniden bildirilir.
     */
    fun newImages(round: Int) = """(function(tur){
  var s=window.__zembilToplanan; if(!s||s.tur!==tur) s=window.__zembilToplanan={tur:tur,gorulen:{}};
  var out=[], imgs=document.images;
  for(var k=0;k<imgs.length&&out.length<150;k++){ var i=imgs[k], u=i.currentSrc||i.src;
    if(!/^https?:/.test(u)||s.gorulen[u]||!i.complete||!i.naturalWidth) continue;
    s.gorulen[u]=1;
    var a=i.closest('a'), big=a&&/^https?:[^?#]*\.(jpe?g|png|webp|gif|avif)([?#]|$)/i.test(a.href);
    if(!big&&(i.naturalWidth<200||i.naturalHeight<200)) continue;
    var h=i.parentNode&&i.parentNode.tagName==='PICTURE'?i.parentNode.outerHTML:i.outerHTML;
    out.push(big?'<a href="'+a.href.replace(/"/g,'%22')+'">'+h+'</a>':h) }
  return out.join('\n') })($round)"""
    /** [newImages] sonucundaki görseller. Öğedeki genişlik ekrandaki boydur, dosyanınki değil; o yüzden atılır. */
    fun collected(html: String, page: String): List<ImageItem> = if (html.isBlank()) emptyList() else HtmlParser.parse(html, page).images.map { it.copy(width = null, height = null) }
    /** Bazı oynatıcılar dosyayı adreste aralık vererek parça parça ister; aralık atılınca tam dosya kalır. */
    fun whole(url: String): String = if ("bytestart=" !in url) url else url.replace(Regex("[?&](bytestart|byteend)=\\d*"), "").let { if ('?' in it) it else it.replaceFirst('&', '?') }
    /** Google, uygulama içi tarayıcılarda (WebView) hesabıyla girişe izin vermez; bu sayfalar açılırsa giriş hiç tamamlanmaz. */
    fun isGoogleLogin(url: String): Boolean = Urls.host(url) == "accounts.google.com" &&
        runCatching { java.net.URL(url).path }.getOrDefault("").let { p -> "oauth" in p || p.startsWith("/gsi/") || Regex("^(/v\\d+)?/signin/").containsMatchIn(p) }
    fun address(input: String, search: SearchEngine): String? = input.trim().takeIf { it.isNotEmpty() }?.let { Urls.normalize(it) ?: search.url + URLEncoder.encode(it, "UTF-8") }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    // Üstteki pencere. Giriş sayfaları açılır pencere kullanır; pencere kapanınca alttaki sayfa sürer.
    var web by remember { mutableStateOf<WebView?>(null) }
    val windows = remember { mutableStateListOf<WebView>() }
    var googleNotice by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    val search by vm.search.collectAsStateWithLifecycle()
    fun go(text: String) { MediaSniffer.address(text, search)?.let { web?.loadUrl(it); address = it }; focus.clearFocus() }
    fun closeWindow(w: WebView) {
        if (windows.size < 2 || !windows.remove(w)) return
        (w.parent as? ViewGroup)?.removeView(w); w.stopLoading(); w.destroy()
        val below = windows.last(); web = below
        found.clear(); images = emptyList(); page = below.url.orEmpty(); address = page; title = below.title.orEmpty(); progress = 100
        canBack = below.canGoBack(); canForward = below.canGoForward()
    }
    fun back() { val w = web; if (w?.canGoBack() == true) w.goBack() else if (w != null && windows.size > 1) closeWindow(w) else onClose() }
    fun refuseGoogle(w: WebView) { googleNotice = true; w.post { if (windows.size > 1) closeWindow(w) else w.stopLoading() } }
    fun open(host: FrameLayout): WebView = browserView(host.context, object : WindowEvents {
        override fun isTop(w: WebView) = w === web
        override fun progress(p: Int) { progress = p }
        override fun title(t: String) { title = t }
        override fun started(url: String) { found.clear(); images = emptyList(); page = url; address = url }
        override fun visited(w: WebView, url: String?) { if (url != null) { page = url; address = url }; canBack = w.canGoBack(); canForward = w.canGoForward() }
        override fun media(url: String, headers: Map<String, String>, exact: Boolean) { val u = MediaSniffer.whole(url); if (exact) found[u] = headers else found.putIfAbsent(u, headers) }
        override fun download(url: String) { vm.analyze(url); onAnalyzing() }
        override fun googleLogin(w: WebView) = refuseGoogle(w)
        override fun window(): WebView? = if (windows.size >= MAX_WINDOWS) null else open(host)
        override fun close(w: WebView) { w.post { closeWindow(w) } }
    }).also { host.addView(it); windows += it; web = it }
    val collected by vm.basket.state.collectAsStateWithLifecycle()
    val collecting = rememberCollecting(vm.basket)
    var basketSheet by remember { mutableStateOf(false) }
    // Toplama açıkken kaydırdıkça yüklenen görseller de alınsın diye sayfaya aralıklarla bakılır.
    LaunchedEffect(collected.on, collected.round) {
        while (collected.on) {
            delay(1000)
            val w = web ?: continue
            val at = w.url?.takeIf(Urls::isValid) ?: continue
            val name = w.title.orEmpty()
            val raw = CompletableDeferred<String?>()
            w.evaluateJavascript(MediaSniffer.newImages(collected.round)) { raw.complete(it) }
            // Pencere bu arada kapandıysa yanıt hiç gelmez.
            val text = withTimeoutOrNull(5_000) { raw.await() } ?: continue
            withContext(Dispatchers.Default) { vm.basket.add(at, name, MediaSniffer.collected(runCatching { JSONTokener(text).nextValue() as? String }.getOrNull().orEmpty(), at)) }
        }
    }
    BackHandler { back() }
    DisposableEffect(Unit) { onDispose { CookieManager.getInstance().flush(); windows.forEach { it.stopLoading(); it.destroy() }; windows.clear(); web = null } }

    Column(Modifier.fillMaxSize().background(nova.bg)) {
        if (progress < 100) NovaProgress(progress / 100f, Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
            FrameLayout(context).also { host -> open(host).let { w -> startUrl?.takeIf { it.isNotBlank() }?.let { w.loadUrl(it) } } }
        })
        if (page.isEmpty()) Box(Modifier.fillMaxSize().background(nova.bg).padding(32.dp), Alignment.Center) {
            Text(if (startUrl.isNullOrBlank()) "Aşağıya bir adres yaz. Videoyu sayfada başlatınca Zembil onu burada bulur." else "Sayfa açılıyor", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        }
        }
        if (googleNotice) GoogleNotice { googleNotice = false }
        Row(Modifier.fillMaxWidth().background(nova.surface).padding(start = 4.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(NovaIcons.Close, "Tarayıcıyı kapat", onClose)
            Row(Modifier.weight(1f).height(46.dp).clip(ControlShape).background(nova.raised).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (page.startsWith("http://")) NovaIcons.Alert else NovaIcons.Globe, null, Modifier.size(17.dp), if (page.startsWith("http://")) nova.warn else nova.muted)
                BasicTextField(address, { address = it }, Modifier.weight(1f).padding(start = 9.dp).semantics { contentDescription = "Adres" }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = nova.text), cursorBrush = SolidColor(nova.accentText),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onGo = { go(address) }),
                    decorationBox = { inner -> Box { if (address.isEmpty()) Text("Adres yaz veya ara", style = MaterialTheme.typography.bodyMedium, color = nova.muted); inner() } })
            }
            IconBtn(NovaIcons.Refresh, "Yenile", { web?.reload() })
        }
        Row(Modifier.fillMaxWidth().background(nova.surface).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(NovaIcons.Back, "Önceki sayfa", { back() }, enabled = canBack || windows.size > 1)
            IconBtn(NovaIcons.Forward, "Sonraki sayfa", { web?.goForward() }, enabled = canForward)
            IconBtn(NovaIcons.Image, if (collected.on) "Fotoğraf toplanıyor" else "Fotoğraf topla", { basketSheet = true }, tint = if (collected.on) nova.accentText else nova.text, badge = collected.items.size)
            Spacer(Modifier.weight(1f))
            PrimaryButton(if (found.isEmpty()) "Medyayı bul" else "${found.size} video/ses bulundu", {
                val w = web ?: return@PrimaryButton
                w.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                    val html = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
                    if (html != null && Urls.isValid(page)) {
                        MediaSniffer.inPage(html, page).forEach { u -> found.putIfAbsent(MediaSniffer.whole(u), emptyMap()) }; images = MediaSniffer.images(html, page)
                    }
                    sheet = true
                }
            }, icon = NovaIcons.Download, enabled = page.isNotEmpty())
        }
    }
    if (basketSheet) ModalBottomSheet({ basketSheet = false }, containerColor = nova.surface) {
        BasketPanel(collected, { basketSheet = false; vm.pickCollected(); onAnalyzing() }, { vm.basket.collect(it) }, vm.basket::clear, collecting, Modifier.padding(bottom = 16.dp))
    }
    if (sheet) ModalBottomSheet({ sheet = false }, containerColor = nova.surface) {
        FoundSheet(found.keys.sortedBy { FileTypes.extOf(it) !in FileTypes.manifest }, images, { v, i -> sheet = false; vm.present(page, title, v.map { SniffedMedia(it, found[it].orEmpty()) }, i); onAnalyzing() }, { sheet = false; vm.analyze(page); onAnalyzing() })
    }
}

@Composable
fun GoogleNotice(onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(nova.surface).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Google ile giriş burada çalışmaz", style = MaterialTheme.typography.titleSmall, color = nova.text)
        Text("Google, uygulama içi tarayıcılarda hesabıyla girişe izin vermiyor. Sitenin kendi kullanıcı adı veya e-posta ve şifresiyle gir.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        Text("Hesabını Google ile açtıysan şifren yoktur: sitedeki \"Şifremi unuttum\" bağlantısına Gmail adresini yazıp bir şifre belirle.", style = MaterialTheme.typography.bodyMedium, color = nova.muted)
        GhostButton("Anladım", onClose, Modifier.fillMaxWidth())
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
