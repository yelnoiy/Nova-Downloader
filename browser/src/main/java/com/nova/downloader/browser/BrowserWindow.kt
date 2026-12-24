package com.nova.downloader.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nova.downloader.core.Urls

/** Tarayıcı ekranının üst üste açılabilen pencerelerinden gelen olaylar. */
internal interface WindowEvents {
    fun isTop(w: WebView): Boolean
    fun progress(p: Int)
    fun title(t: String)
    fun started(url: String)
    fun visited(w: WebView, url: String?)
    fun media(url: String, headers: Map<String, String>, exact: Boolean)
    fun download(url: String)
    fun googleLogin(w: WebView)
    /** Sayfanın istediği açılır pencere; açılmayacaksa null. */
    fun window(): WebView?
    fun close(w: WebView)
}

internal const val MAX_WINDOWS = 4

@SuppressLint("SetJavaScriptEnabled")
internal fun browserView(context: Context, on: WindowEvents): WebView = WebView(context).apply {
    // Verilmezse yüksekliği ekrana göre hesaplayan sayfalar boş görünür.
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.apply {
        javaScriptEnabled = true; domStorageEnabled = true; loadWithOverviewMode = true; useWideViewPort = true; builtInZoomControls = true; displayZoomControls = false
        allowFileAccess = false; allowContentAccess = false; mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; safeBrowsingEnabled = true
        // Desteklenmezse açılır pencereyle giriş yapan siteler yanıt bekleyip donar.
        setSupportMultipleWindows(true)
    }
    CookieManager.getInstance().setAcceptCookie(true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, p: Int) { if (on.isTop(view)) on.progress(p) }
        override fun onReceivedTitle(view: WebView, t: String?) { if (on.isTop(view)) on.title(t.orEmpty()) }
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            // Dokunmadan açılan pencereler reklamdır.
            if (!isUserGesture || !on.isTop(view)) return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            transport.webView = on.window() ?: return false
            resultMsg.sendToTarget()
            return true
        }
        override fun onCloseWindow(window: WebView) = on.close(window)
    }
    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.isForMainFrame && MediaSniffer.isGoogleLogin(request.url.toString())) { on.googleLogin(view); return true }
            return request.url.scheme !in setOf("http", "https", "about")
        }
        override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
            // Form gönderimiyle gelen yönlendirmeler yukarıdaki denetimden geçmez.
            if (MediaSniffer.isGoogleLogin(url)) { on.googleLogin(view); return }
            if (on.isTop(view)) on.started(url)
        }
        override fun doUpdateVisitedHistory(view: WebView, url: String, reload: Boolean) { if (on.isTop(view)) on.visited(view, url) }
        override fun onPageFinished(view: WebView, url: String) { if (on.isTop(view)) on.visited(view, null) }
        // Arka plan iş parçacığında çağrılır; yalnızca adrese bakar, isteği değiştirmez.
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (MediaSniffer.isMedia(url)) { val h = MediaSniffer.headers(request.requestHeaders); view.post { if (on.isTop(view)) on.media(url, h, true) } }
            return null
        }
    }
    setDownloadListener { url, _, _, _, _ -> if (Urls.isValid(url)) on.download(url) }
    PageHook.attach(this) { u, h -> if (on.isTop(this)) on.media(u, h, false) }
}
