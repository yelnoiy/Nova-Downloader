package com.nova.downloader.analyzer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.nova.downloader.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImageBasketTest {
    private val server = MockWebServer()
    private val analyzer = UniversalAnalyzer(PageFetcher(OkHttpClient()), emptySet())
    private var hidden: String? = null
    private var opened = 0
    private val sniffer = object : PageSniffer {
        override suspend fun sniff(url: String): SniffedPage? = null
        override suspend fun html(url: String, ready: (String) -> Boolean): String? { opened++; return hidden?.takeIf(ready) }
    }
    private fun basket() = ImageBasket(analyzer, sniffer, ImageProbe(OkHttpClient()), ApplicationProvider.getApplicationContext())
    private fun url(p: String) = server.url(p).toString()
    private fun png(w: Int, h: Int) = Buffer().write(byteArrayOf(0x89.toByte())).writeUtf8("PNG\r\n\u001a\n").writeInt(13).writeUtf8("IHDR").writeInt(w).writeInt(h).write(ByteArray(40))

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (val p = request.path!!) {
                "/galeri" -> page("<title>Galeri</title><img src='/a.png'><img src='/b.png'><img src='/c.png'><img src='/kucuk.png'>")
                "/betik" -> page("<title>Betik</title><div id=x></div>")
                "/yok" -> MockResponse().setResponseCode(404)
                else -> MockResponse().setHeader("Content-Type", "image/png").setBody(if ("kucuk" in p) png(32, 32) else png(1200, 900))
            }
        }
        server.start()
    }
    private fun page(b: String) = MockResponse().setHeader("Content-Type", "text/html").setBody(b)
    @After fun stop() = server.shutdown()

    @Test fun `baglantidan toplar kucukleri atar ve hatirlar`() = runBlocking {
        val b = basket()
        b.collect(url("/galeri")).join()
        val s = b.state.value
        assertEquals(listOf("a.png", "b.png", "c.png").map { url("/$it") }, s.items.map { it.url })
        assertEquals(1200, s.items[0].width); assertEquals("Galeri", s.items[0].title); assertEquals(url("/galeri"), s.items[0].pageUrl)
        assertEquals(Collected(url("/galeri"), 3), s.last); assertEquals(0, s.busy); assertEquals(0, opened); assertEquals(url("/galeri"), b.lastLink)
        b.collect(url("/galeri")).join(); assertEquals(3, b.state.value.items.size); assertEquals(0, b.state.value.last!!.added)
        val again = basket()
        withTimeout(5_000) { while (again.state.value.items.isEmpty()) delay(20) }
        assertEquals(s.items, again.state.value.items)
        again.remove(setOf(url("/a.png"))); assertEquals(2, again.state.value.items.size)
        again.clear(); withTimeout(5_000) { while (again.state.value.round == 0) delay(20) }
        assertTrue(again.state.value.items.isEmpty()); assertNull(again.lastLink)
    }

    @Test fun `betikle yuklenen sayfa arkada acilir hata soylenir`() = runBlocking {
        val b = basket()
        hidden = "<title>Betik</title>" + (1..4).joinToString("") { "<img src='/r$it.png'>" }
        b.collect(url("/betik")).join(); assertEquals(1, opened); assertEquals(4, b.state.value.items.size)
        hidden = null
        b.collect(url("/betik")).join(); assertNotNull(b.state.value.last!!.error)
        b.collect(url("/yok")).join(); assertEquals(Errors.userMessage(NovaException(ErrorKind.NOT_FOUND)), b.state.value.last!!.error); assertEquals(4, b.state.value.items.size)
    }

    @Test fun `toplananlar secim ekranini acar`() = runBlocking {
        val session = AnalysisSession(analyzer, sniffer)
        session.collected(emptyList()); assertNull(session.route.value)
        session.collected(listOf(ImageItem("https://a/1.jpg", pageUrl = "https://a/", title = "A")))
        assertEquals(Section.IMAGE, session.route.value)
        val m = (session.state(Section.IMAGE).value as AnalysisState.Ready).media
        assertTrue(m.collected); assertNull(m.folder); assertEquals(1, m.images.size)
    }
}
