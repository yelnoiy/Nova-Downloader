package com.nova.downloader

import android.content.Intent
import com.nova.downloader.analyzer.*
import com.nova.downloader.core.*
import com.nova.downloader.database.DownloadEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Toplu liste gerçek kuyrukla; siteler yerel sunucu ve örnek adaptörle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = NovaApp::class)
class BulkTest {
    private val app get() = RuntimeEnvironment.getApplication() as NovaApp
    private val server = MockWebServer()
    private val gate = CompletableDeferred<Unit>()
    private fun url(p: String) = server.url(p).toString()
    private fun png(w: Int, h: Int) = Buffer().write(byteArrayOf(0x89.toByte())).writeUtf8("PNG\r\n\u001a\n").writeInt(13).writeUtf8("IHDR").writeInt(w).writeInt(h).write(ByteArray(40))
    private val mixed get() = MediaAnalysis(url("/p/karisik"), MediaKind.VIDEO, "Karışık", "Örnek", "ali", videos = List(2) { VideoSource("v$it", url("/v$it.mp4"), "Video ${it + 1}", Transport.HTTP, listOf(Quality(1080, directUrl = url("/v$it.mp4")))) },
        images = List(3) { ImageItem(url("/f$it.jpg"), width = 1080, height = 1080) })
    private val site = object : PlatformAdapter {
        override val id = "ornek"; override val displayName = "Örnek"; override val section = Section.VIDEO
        override fun matches(url: String) = "/p/" in url
        override suspend fun analyze(url: String): MediaAnalysis { if ("bekle" in url) gate.await(); return mixed.copy(pageUrl = url) }
    }
    private val settings = object : SettingsRepository {
        val s = MutableStateFlow(NovaSettings()); override val settings = s
        override suspend fun update(transform: (NovaSettings) -> NovaSettings) { s.value = transform(s.value) }
    }
    private fun list(): BulkList {
        val none = object : PageSniffer { override suspend fun sniff(url: String): SniffedPage? = null }
        return BulkList(AnalysisSession(UniversalAnalyzer(PageFetcher(OkHttpClient()), setOf(site)), none), ImageProbe(OkHttpClient()), app.manager, settings, app)
    }
    private suspend fun BulkList.until(what: (List<BulkItem>) -> Boolean) = withTimeout(15_000) { while (!what(items.value)) delay(20) }

    @Before fun start() {
        java.io.File(app.filesDir, "toplu.json").delete()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (val p = request.path!!) {
                "/galeri" -> MockResponse().setHeader("Content-Type", "text/html").setBody("<title>Galeri</title><img src='/a.png'><img src='/b.png'><img src='/kucuk.png'>")
                "/yok" -> MockResponse().setResponseCode(404)
                else -> MockResponse().setHeader("Content-Type", "image/png").setBody(if ("kucuk" in p) png(32, 32) else png(1200, 900))
            }
        }
        server.start()
    }
    @After fun stop() { app.manager.tray.value?.let(app.manager::dismissTray); server.shutdown() }

    @Test fun `karisik baglantilar okunur hepsi birlikte kuyruga girer`() = runBlocking {
        val b = list()
        assertEquals(3, b.add(listOf(url("/p/karisik"), url("/galeri"), url("/yok"), url("/galeri")))); assertEquals(0, b.add(listOf(url("/yok"))))
        b.wake(); b.until { l -> l.all { it.media != null || it.error != null } }
        val (post, page, bad) = b.items.value
        assertEquals(3 to 2, post.media!!.images.size to post.media!!.videos.size)
        assertEquals(listOf("a.png", "b.png").map { url("/$it") }, page.media!!.images.map { it.url })
        assertEquals(Errors.userMessage(NovaException(ErrorKind.NOT_FOUND)), bad.error)
        b.download(BulkQuality.BEST).join()
        assertEquals(7, app.manager.tray.value!!.total); assertEquals(listOf(url("/yok")), b.items.value.map { it.url })
        val again = list(); again.until { it.isNotEmpty() }; assertEquals(listOf(url("/yok")), again.items.value.map { it.url })
    }

    @Test fun `okunurken istenen kendiliginden kuyruga girer cikarilan girmez`() = runBlocking {
        val b = list(); b.add(listOf(url("/p/bekle1"), url("/p/bekle2"))); b.wake(); b.download(BulkQuality.BEST).join()
        assertNull(app.manager.tray.value); assertTrue(b.items.value.all { it.send != null })
        list().let { again -> again.until { it.isNotEmpty() }; assertEquals(List(2) { BulkQuality.BEST }, again.items.value.map { it.send }) }
        b.remove(url("/p/bekle2")); gate.complete(Unit); b.until { it.isEmpty() }; b.download(BulkQuality.BEST).join()
        assertEquals(5, app.manager.tray.value!!.total)
    }

    @Test fun `turler ve kalite dogru secilir`() {
        fun make(q: BulkQuality, vararg h: Int): List<DownloadEntity> = BulkList.entities(mixed.copy(videos = listOf(mixed.videos[0].copy(qualities = h.map { Quality(it, directUrl = "https://v/$it.mp4") }))), q, NovaSettings())
        assertEquals(listOf(MediaKind.IMAGE, MediaKind.IMAGE, MediaKind.IMAGE, MediaKind.VIDEO), make(BulkQuality.BEST, 1080).map { it.kind })
        for ((q, want) in listOf(BulkQuality.BEST to 2160, BulkQuality.P1080 to 1080, BulkQuality.P720 to 480, BulkQuality.P480 to 480)) assertEquals("https://v/$want.mp4", make(q, 2160, 1080, 480).last().url)
        assertEquals("https://v/1080.mp4", make(BulkQuality.P480, 2160, 1080).last().url)
        assertEquals(MediaKind.AUDIO, make(BulkQuality.BEST).last().kind)
        assertEquals(5, BulkList.entities(mixed, BulkQuality.BEST, NovaSettings()).map { it.fileName }.toSet().size)
    }

    @Test fun `paylas menusunden listeye eklenir`() {
        fun send(t: String) = Robolectric.buildActivity(AddToBulkActivity::class.java, Intent(app, AddToBulkActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, t)).setup().get().also { a ->
            val end = System.currentTimeMillis() + 10_000
            while (!a.isFinishing && System.currentTimeMillis() < end) { Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertTrue(a.isFinishing)
        }
        val a = send("Bak https://www.instagram.com/p/abc/"); assertEquals("Zembil: toplu listede 1 bağlantı var", ShadowToast.getTextOfLatestToast())
        a.bulk.items.value.single().let { assertEquals("https://www.instagram.com/p/abc/", it.url); assertFalse(it.reading) }
        send("https://www.instagram.com/p/abc/"); assertEquals("Zembil: bu bağlantı zaten listede", ShadowToast.getTextOfLatestToast())
        send("merhaba"); assertEquals("Paylaşılan metinde bağlantı yok.", ShadowToast.getTextOfLatestToast())
        assertEquals(MainActivity::class.java.name, Shadows.shadowOf(send("https://www.youtube.com/playlist?list=PLabc")).nextStartedActivity.component!!.className); assertEquals(1, a.bulk.items.value.size)
    }

    @Test fun `hemen indirilenler okunup kuyruga girer hatali olan listede kalir`() = runBlocking {
        val b = list(); b.add(listOf(url("/p/baska")))
        assertTrue(b.quick(listOf(url("/p/karisik"), url("/yok")), BulkQuality.P720))
        // Uygulama ölse de istek kayıtlıdır; yeni süreç kaldığı yerden sürdürür.
        val again = list(); val failed = withTimeout(15_000) { again.finish() }
        assertEquals(listOf(url("/yok")), failed.map { it.url }); assertEquals(5, app.manager.tray.value!!.total)
        assertEquals(setOf(url("/p/baska"), url("/yok")), again.items.value.map { it.url }.toSet()); assertNull(again.items.value.first { "baska" in it.url }.media)
        assertFalse(again.quick(List(BulkList.LIMIT + 1) { url("/p/$it") }, BulkQuality.BEST))
    }

    @Test fun `ses kalitesi secilince mp3 iner`() {
        val v = mixed.videos[0].copy(transport = Transport.YTDLP, hasAudioOnly = true, artist = "Sanatçı", thumbnail = "https://k/1.jpg")
        val e = BulkList.entities(mixed.copy(videos = listOf(v), images = emptyList()), BulkQuality.AUDIO, NovaSettings()).single()
        assertEquals(MediaKind.AUDIO, e.kind); val o = com.nova.downloader.engine.YtOptions.fromJson(e.options)
        assertEquals(AudioFormat.MP3, o.audio); assertEquals(listOf("Karışık", "Sanatçı", "https://k/1.jpg"), listOf(o.track, o.artist, o.cover))
    }

    @Test fun `hemen indir uygulamayi acmadan sirala`() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        fun send(t: String) = Robolectric.buildActivity(QuickDownloadActivity::class.java, Intent(app, QuickDownloadActivity::class.java).setAction(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, t)).setup().get().also { a ->
            val end = System.currentTimeMillis() + 10_000
            while (!a.isFinishing && System.currentTimeMillis() < end) { Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertTrue(a.isFinishing)
        }
        val a = send("Bak https://127.0.0.1:1/p/abc"); assertEquals("Zembil indiriyor: En iyi", ShadowToast.getTextOfLatestToast()); assertNull(Shadows.shadowOf(a).nextStartedActivity)
        assertEquals(1, androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWork("nova-hemen").get().size)
        send("merhaba"); assertEquals("Paylaşılan metinde bağlantı yok.", ShadowToast.getTextOfLatestToast())
        val l = send("https://www.youtube.com/playlist?list=PLabc123"); assertEquals(MainActivity::class.java.name, Shadows.shadowOf(l).nextStartedActivity.component!!.className)
    }

    @Test fun `panodaki baglanti odak gelince iner`() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val board = app.getSystemService(android.content.ClipboardManager::class.java)
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        fun paste(t: String?) {
            board.setPrimaryClip(android.content.ClipData.newPlainText("", t ?: "düz yazı"))
            val c = Robolectric.buildActivity(PasteActivity::class.java).create().start().resume(); assertFalse(c.get().isFinishing); c.visible().windowFocusChanged(true)
            val end = System.currentTimeMillis() + 10_000
            while (!c.get().isFinishing && System.currentTimeMillis() < end) { Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(20) }
            assertTrue(c.get().isFinishing)
        }
        paste(null); assertTrue(ShadowToast.getTextOfLatestToast().startsWith("Panoda bağlantı yok"))
        paste("https://127.0.0.1:1/p/pano"); assertEquals("Zembil indiriyor: En iyi", ShadowToast.getTextOfLatestToast())
    }

    @Test fun `ayardaki altyazi toplu indirmede ve listede de istenir`() {
        val s = NovaSettings(subtitle = SubtitleLang.TR); fun wish(e: com.nova.downloader.database.DownloadEntity) = com.nova.downloader.engine.YtOptions.fromJson(e.options).wish
        val v = mixed.videos[0].copy(transport = Transport.YTDLP)
        assertEquals("tr", wish(BulkList.entities(mixed.copy(videos = listOf(v), images = emptyList()), BulkQuality.BEST, s).single()))
        assertEquals("tr", wish(playlistEntities(listOf(com.nova.downloader.adapters.PlaylistItem(1, "https://www.youtube.com/watch?v=v1", "Ders", "Hoca", 60, null)), BulkQuality.P720, false, s).single()))
    }

    @Test fun `odak gelmezse gorunmez pencere kapanir`() {
        val c = Robolectric.buildActivity(PasteActivity::class.java).create().start().resume()
        val end = System.currentTimeMillis() + 10_000
        while (!c.get().isFinishing && System.currentTimeMillis() < end) { Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200)); Thread.sleep(20) }
        assertTrue(c.get().isFinishing)
    }

    @Test fun `listeden secilenler kendi adresleriyle siralanir`() {
        val p = listOf(3, 11).map { com.nova.downloader.adapters.PlaylistItem(it, "https://www.youtube.com/watch?v=v$it", "Ders $it", "Hoca", 60, null) }
        val e = playlistEntities(p, BulkQuality.P720, true, NovaSettings())
        assertEquals(p.map { it.url }, e.map { it.url }); assertTrue(e[0].fileName, e[0].fileName.startsWith("03 - Ders 3")); assertTrue("height<=720" in com.nova.downloader.engine.YtOptions.fromJson(e[0].options).selector!!)
        assertFalse(playlistEntities(p, BulkQuality.AUDIO, false, NovaSettings())[0].let { it.fileName.startsWith("03") || it.kind != MediaKind.AUDIO })
        for (u in listOf("https://www.youtube.com/playlist?list=PLx_1-2", "https://m.youtube.com/playlist?a=1&list=PLx_1-2")) assertEquals("PLx_1-2", Playlists.only(u))
        assertNull(Playlists.only("https://www.youtube.com/watch?v=a&list=PLx")); assertEquals("PLx", Playlists.id("https://youtu.be/a?list=PLx"))
        for (u in listOf("https://www.youtube.com/watch?v=a&list=RDabc", "https://www.youtube.com/playlist?list=WL", "https://kotu.com/playlist?list=PLx")) assertNull(u, Playlists.id(u))
    }

    /** NOVA_TOPLU: boşlukla ayrılmış canlı bağlantılar. */
    @Test fun `canli baglantilar`() = runBlocking {
        val links = Urls.extractAll(System.getenv("NOVA_TOPLU")); Assume.assumeTrue(links.isNotEmpty())
        val phone = "Mozilla/5.0 (Linux; Android 14; Pixel 7 Build/UQ1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        val http = OkHttpClient.Builder().addNetworkInterceptor { c -> c.request().let { r -> c.proceed(if (r.header("User-Agent")!!.startsWith("okhttp")) r.newBuilder().header("User-Agent", phone).build() else r) } }.build()
        val none = object : PageSniffer { override suspend fun sniff(url: String): SniffedPage? = null }
        val insta = com.nova.downloader.adapters.InstagramAdapter(com.nova.downloader.adapters.InstagramReader(PageFetcher(http), null), Section.VIDEO)
        val b = BulkList(AnalysisSession(UniversalAnalyzer(PageFetcher(http), setOf(insta)), none), ImageProbe(http), app.manager, settings, app)
        b.add(links); b.wake(); withTimeout(60_000) { while (b.items.value.any { it.media == null && it.error == null }) delay(50) }
        val all = b.items.value.flatMap { i -> println("TOPLU ${i.url} ${i.error ?: contents(listOf(i.media!!))}"); i.media?.let { BulkList.entities(it, BulkQuality.BEST, NovaSettings()) }.orEmpty() }
        for (e in all) { val bytes = PageFetcher(http).open(e.url, com.nova.downloader.engine.headersFrom(e.headers)); println("TOPLU ${e.kind} ${e.fileName} ${bytes.mime} ${bytes.size}"); assertTrue(bytes.mime, bytes.mime.startsWith(if (e.kind == MediaKind.IMAGE) "image/" else "video/")) }
        assertEquals(setOf(MediaKind.IMAGE, MediaKind.VIDEO), all.map { it.kind }.toSet())
    }
}
