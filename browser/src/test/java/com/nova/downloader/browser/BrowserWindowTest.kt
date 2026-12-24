package com.nova.downloader.browser

import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BrowserWindowTest {
    private val log = mutableListOf<String>()
    private var popup: WebView? = null
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val on = object : WindowEvents {
        override fun isTop(w: WebView) = true
        override fun progress(p: Int) {}
        override fun title(t: String) {}
        override fun started(url: String) { log += "basla $url" }
        override fun visited(w: WebView, url: String?) {}
        override fun media(url: String, headers: Map<String, String>, exact: Boolean) {}
        override fun download(url: String) {}
        override fun googleLogin(w: WebView) { log += "google" }
        override fun window(): WebView? = popup
        override fun close(w: WebView) { log += "kapat" }
    }
    private val web = browserView(app, on)
    private fun request(url: String, main: Boolean = true) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = true
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    @Test fun `google girisi donmak yerine haber verir`() {
        val client = shadowOf(web).webViewClient
        val google = "https://accounts.google.com/o/oauth2/v2/auth?client_id=1"
        assertTrue(client.shouldOverrideUrlLoading(web, request(google)))
        client.onPageStarted(web, google, null)
        assertFalse(client.shouldOverrideUrlLoading(web, request(google, main = false)))
        client.onPageStarted(web, "https://okul.example/", null)
        assertEquals(listOf("google", "google", "basla https://okul.example/"), log)
    }

    @Test fun `acilir pencere yalnizca dokununca acilir ve kapanir`() {
        val chrome = shadowOf(web).webChromeClient!!
        var sent = 0
        val handler = Handler(Looper.getMainLooper()) { sent++; true }
        val transport = web.WebViewTransport()
        fun message() = Message.obtain(handler).apply { obj = transport }
        popup = WebView(app)
        assertFalse(chrome.onCreateWindow(web, false, false, message()))
        assertTrue(chrome.onCreateWindow(web, false, true, message()))
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(popup, transport.webView); assertEquals(1, sent)
        chrome.onCloseWindow(popup!!); assertEquals(listOf("kapat"), log)
        popup = null; assertFalse(chrome.onCreateWindow(web, false, true, message()))
    }
}
