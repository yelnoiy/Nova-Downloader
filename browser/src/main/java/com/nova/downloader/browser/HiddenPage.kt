package com.nova.downloader.browser

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.analyzer.SniffedMedia
import com.nova.downloader.analyzer.SniffedPage
import com.nova.downloader.core.Urls
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sayfayı ekranda göstermeden açar ve oynatıcının istediği video adreslerini toplar.
 * Yalnızca sayfadaki <video> öğelerini sessizce başlatmayı dener; düğmelere basmaz, engelleri aşmaz.
 */
@Singleton
class HiddenPage @Inject constructor(@ApplicationContext private val context: Context) : PageSniffer {
    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun sniff(url: String): SniffedPage? = withContext(Dispatchers.Main) {
        val found = ConcurrentHashMap<String, Map<String, String>>()
        val loaded = CompletableDeferred<Unit>()
        val web = try { WebView(context) } catch (e: RuntimeException) { return@withContext null /* Telefonda WebView yok ya da güncelleniyor. */ }
        try {
            web.settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true; useWideViewPort = true; loadWithOverviewMode = true
                allowFileAccess = false; allowContentAccess = false; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; safeBrowsingEnabled = true
                // Sesli oynatma engelli kalır; arkada beklenmedik ses çıkmaz.
                mediaPlaybackRequiresUserGesture = true
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
            web.webViewClient = object : WebViewClient() {
                // Reklam betiklerinin sayfayı başka siteye götürmesine izin verilmez.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.scheme !in setOf("http", "https") || request.isForMainFrame && !request.isRedirect && Urls.host(request.url.toString()) != Urls.host(url)
                override fun onPageFinished(view: WebView, u: String) { loaded.complete(Unit) }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url.toString()
                    if (MediaSniffer.isMedia(u)) found[MediaSniffer.whole(u)] = MediaSniffer.headers(request.requestHeaders)
                    return null
                }
            }
            PageHook.attach(web) { u, h -> found.putIfAbsent(MediaSniffer.whole(u), h) }
            web.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
            web.layout(0, 0, 1080, 1920)
            web.onResume()
            web.loadUrl(url)
            withTimeoutOrNull(LOAD_MS) { while (!loaded.isCompleted && found.isEmpty()) delay(200) }
            web.evaluateJavascript(PLAY, null)
            withTimeoutOrNull(PLAYER_MS) { while (found.isEmpty()) delay(200) }
            // Ana liste ile alt listeler peş peşe gelir; hepsi görülsün diye kısa süre beklenir.
            if (found.isNotEmpty()) delay(SETTLE_MS)
            val page = web.url?.takeIf { Urls.isValid(it) } ?: url
            withTimeoutOrNull(3_000) { source(web) }?.let { h -> MediaSniffer.inPage(h, page).forEach { found.putIfAbsent(MediaSniffer.whole(it), emptyMap()) } }
            SniffedPage(page, web.title.orEmpty(), found.map { SniffedMedia(it.key, it.value) }).takeIf { it.videos.isNotEmpty() }
        } finally {
            web.stopLoading(); web.destroy()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun html(url: String, ready: (String) -> Boolean): String? = withContext(Dispatchers.Main) {
        val web = try { WebView(context) } catch (e: RuntimeException) { return@withContext null }
        var finished = false
        try {
            web.settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true; allowFileAccess = false; allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; safeBrowsingEnabled = true
                // Yalnızca adresler okunur; görsellerin kendisi boşuna inmesin.
                blockNetworkImage = true
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.scheme !in setOf("http", "https") || request.isForMainFrame && !request.isRedirect && Urls.host(request.url.toString()) != Urls.host(url)
                override fun onPageFinished(view: WebView, u: String) { finished = true }
            }
            web.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
            web.layout(0, 0, 1080, 1920)
            web.onResume()
            web.loadUrl(url)
            withTimeoutOrNull(LOAD_MS) {
                // Sayfa yüklendikten sonra betiklere içeriği yazması için kısa bir süre daha tanınır.
                var left = AFTER_LOAD
                while (left > 0) {
                    delay(POLL_MS)
                    if (finished) left--
                    val text = source(web) ?: continue
                    if (withContext(Dispatchers.Default) { ready(text) }) return@withTimeoutOrNull text
                }
                null
            }
        } finally {
            web.stopLoading(); web.destroy()
        }
    }

    private suspend fun source(web: WebView): String? {
        val raw = CompletableDeferred<String?>()
        web.evaluateJavascript("document.documentElement.outerHTML") { raw.complete(it) }
        val text = raw.await() ?: return null
        return withContext(Dispatchers.Default) { runCatching { JSONTokener(text).nextValue() as? String }.getOrNull() }
    }

    private companion object {
        const val POLL_MS = 500L
        const val AFTER_LOAD = 8
        const val LOAD_MS = 20_000L
        const val PLAYER_MS = 7_000L
        const val SETTLE_MS = 1_500L
        const val PLAY = "document.querySelectorAll('video').forEach(function(v){v.muted=true;var p=v.play();if(p)p.catch(function(){})})"
    }
}
