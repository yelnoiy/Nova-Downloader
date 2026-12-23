package com.nova.downloader.analyzer

import com.nova.downloader.core.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*

class AnalyzerTest {
    private val server = MockWebServer()
    private val pages = HashMap<String, MockResponse>()
    private val analyzer = UniversalAnalyzer(PageFetcher(OkHttpClient()), emptySet())
    private val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,FRAME-RATE=59.94,CODECS=\"mp4a.40.2,avc1.640028\"\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1280x720\nb.m3u8\n"

    @Before fun start() {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = pages[request.path!!.substringBefore('?')] ?: MockResponse().setResponseCode(404) }
        server.start()
    }
    @After fun stop() = server.shutdown()
    private fun html(path: String, body: String) { pages[path] = MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body) }
    private fun url(p: String) = server.url(p).toString()
    private fun fails(kind: ErrorKind, block: suspend () -> Unit) = runBlocking { try { block(); fail("hata yok") } catch (e: NovaException) { assertEquals(kind, e.kind) } }

    @Test fun `film sayfasinda cerceve icindeki hls bulunur`() = runBlocking {
        html("/film", "<meta property='og:title' content='Örnek Film'><meta property='og:type' content='video.movie'><iframe src='/oynat'></iframe>")
        html("/oynat", "<script>var p={file:\"${url("/m.m3u8").replace("/", "\\/")}\"}</script>")
        pages["/m.m3u8"] = MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(master)
        val m = analyzer.analyze(url("/film"))
        assertEquals(MediaKind.MOVIE, m.kind); assertEquals("Örnek Film", m.title); assertEquals("Örnek Film", m.folder)
        val v = m.videos.single()
        assertEquals(listOf("1080p", "720p"), v.qualities.map { it.label }); assertEquals(60, v.qualities[0].fps); assertEquals("H.264", v.qualities[0].codec)
        assertEquals(url("/oynat"), v.headers["Referer"])
    }

    @Test fun `html5 kaliteleri tek kaynakta toplanir`() = runBlocking {
        html("/v", "<title>V</title><video poster='/p.jpg'><source src='/a.mp4' size='720'><source src='/b.mp4' label='360p'><source src='/yok.mp4' label='1080p'></video>")
        for (p in listOf("/a.mp4", "/b.mp4")) pages[p] = MockResponse().setHeader("Content-Type", "video/mp4").setBody("x".repeat(100))
        val v = analyzer.analyze(url("/v")).videos.single()
        assertEquals(listOf("720p", "360p"), v.qualities.map { it.label }); assertEquals(100L, v.qualities[0].sizeBytes)
    }

    @Test fun `galeri ozgun gorselleri secer`() = runBlocking {
        html("/g", """<title>G</title><a href="/buyuk.jpg"><img src="/kucuk.jpg"></a><img src="/s.jpg" srcset="/s1.jpg 320w, /s2.jpg 1280w">
            <img src="data:image/gif;base64,xx" data-src="/tembel.webp"><img src="/logo.png" width="16"><img src="/buyuk.jpg">
            <img src="https://i.pinimg.com/236x/ab/cd.jpg">""")
        val m = analyzer.analyze(url("/g"), Section.IMAGE)
        assertEquals(listOf("/buyuk.jpg", "/s2.jpg", "/tembel.webp", "/originals/ab/cd.jpg"), m.images.map { java.net.URL(it.url).path })
        assertEquals(url("/kucuk.jpg"), m.images[0].thumbUrl)
    }

    @Test fun `dogrudan dosyalar turune gore ayrilir`() = runBlocking {
        pages["/x"] = MockResponse().setHeader("Content-Type", "application/zip").setHeader("Content-Disposition", "attachment; filename=\"arsiv.zip\"").setBody("zz")
        pages["/r.png"] = MockResponse().setHeader("Content-Type", "image/png").setBody("zz")
        pages["/s.mp3"] = MockResponse().setHeader("Content-Type", "audio/mpeg").setBody("zz")
        assertEquals("arsiv.zip", analyzer.analyze(url("/x")).file!!.name)
        assertEquals(MediaKind.IMAGE, analyzer.analyze(url("/r.png")).kind)
        assertEquals(MediaKind.AUDIO, analyzer.analyze(url("/s.mp3")).kind)
    }

    @Test fun `drm bildirilir`() {
        pages["/d.mpd"] = MockResponse().setHeader("Content-Type", "application/dash+xml").setBody("<MPD><Period><AdaptationSet><ContentProtection schemeIdUri='urn:mpeg:dash:mp4protection:2011'/><Representation width='1' height='1'/></AdaptationSet></Period></MPD>")
        pages["/h.m3u8"] = MockResponse().setBody("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://x\",KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:5,\na.ts")
        fails(ErrorKind.DRM) { analyzer.analyze(url("/d.mpd")) }
        fails(ErrorKind.DRM) { analyzer.analyze(url("/h.m3u8")) }
    }

    @Test fun `hatalar`() {
        fails(ErrorKind.INVALID_URL) { analyzer.analyze("merhaba dunya") }
        fails(ErrorKind.NOT_FOUND) { analyzer.analyze(url("/yok")) }
        html("/bos", "<title>x</title>merhaba"); fails(ErrorKind.UNSUPPORTED) { analyzer.analyze(url("/bos")) }
    }

    @Test fun `site gonderiyi vermezse kapak gorseli sonuc sayilmaz`() {
        html("/reel", "<meta property='og:image' content='/kapak.jpg'><title>x</title>")
        val blocked = object : PlatformAdapter {
            override val id = "b"; override val displayName = "b"; override val section = Section.VIDEO; override val priority = 50
            override fun matches(url: String) = true
            override suspend fun analyze(url: String): MediaAnalysis? = throw NovaException(ErrorKind.BLOCKED)
        }
        fails(ErrorKind.BLOCKED) { UniversalAnalyzer(PageFetcher(OkHttpClient()), setOf(blocked)).analyze(url("/reel")) }
    }

    @Test fun `dash kaliteleri`() {
        val m = Manifests.dash("<MPD mediaPresentationDuration='PT1M40S'><Period><AdaptationSet mimeType='video/mp4' frameRate='30000/1001'><Representation bandwidth='8000000' width='2560' height='1440' codecs='av01.0'/><Representation bandwidth='800000' width='640' height='360' codecs='avc1'/></AdaptationSet><AdaptationSet><Representation bandwidth='128000'/></AdaptationSet></Period></MPD>")
        assertEquals(listOf("1440p", "360p"), m.qualities.map { it.label }); assertEquals(100_000_000L, m.qualities[0].sizeBytes); assertEquals(30, m.qualities[0].fps); assertEquals("AV1", m.qualities[0].codec)
    }

    @Test fun `gorsel boyutu bas baytlardan okunur`() {
        fun b(vararg v: Int) = ByteArray(64).also { a -> v.forEachIndexed { i, x -> a[i] = x.toByte() } }
        val png = b(0x89, 0x50, 0x4e, 0x47, 13, 10, 26, 10, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52, 0, 0, 1, 65, 0, 0, 0, 123)
        val gif = b(0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 65, 1, 123, 0)
        val jpg = b(0xff, 0xd8, 0xff, 0xe0, 0, 4, 0, 0, 0xff, 0xc2, 0, 11, 8, 0, 123, 1, 65)
        for (t in listOf(png, gif, jpg)) assertEquals(321 to 123, ImageProbe.dimensions(t))
        assertNull(ImageProbe.dimensions(ByteArray(3)))
    }

    @Test fun `ozgun adres donusumleri`() {
        assertEquals("https://pbs.twimg.com/media/Ab?format=jpg&name=orig", Originals.upgrade("https://pbs.twimg.com/media/Ab?format=jpg&name=small"))
        assertEquals("https://pbs.twimg.com/media/Ab?format=jpg&name=orig", Originals.upgrade("https://pbs.twimg.com/media/Ab.jpg"))
        assertEquals("https://i.redd.it/abc.jpg", Originals.upgrade("https://preview.redd.it/baslik-v0-abc.jpg?width=640&s=1"))
        assertEquals("https://i.imgur.com/abcdefg.jpg", Originals.upgrade("https://i.imgur.com/abcdefgh.jpg"))
    }
}
