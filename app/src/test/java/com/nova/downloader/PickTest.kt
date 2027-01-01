package com.nova.downloader

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import com.nova.downloader.analyzer.*
import com.nova.downloader.core.*
import com.nova.downloader.database.DownloadEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.time.Duration

/** Bildirim paneli düğmesinin seçim penceresi: gerçek etkinlik ve kuyrukla, örnek siteyle. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = NovaApp::class, qualifiers = "w400dp-h860dp-xhdpi")
class PickTest {
    private val app get() = RuntimeEnvironment.getApplication() as NovaApp
    private val server = MockWebServer()
    private val opened = mutableListOf<ActivityController<PasteActivity>>()
    private var gate: CompletableDeferred<Unit>? = null
    private var broken = false
    private fun url(p: String) = server.url(p).toString()
    private val site = object : PlatformAdapter {
        override val id = "ornek"; override val displayName = "Örnek"; override val section = Section.IMAGE
        override fun matches(url: String) = "/p/" in url
        override suspend fun analyze(url: String): MediaAnalysis {
            gate?.await(); if (broken) throw NovaException(ErrorKind.LOGIN_REQUIRED)
            val (photos, clips) = url.substringAfter("/p/").split("-").map { it.toInt() }
            return MediaAnalysis(url, MediaKind.GALLERY, "Kapadokya gezisi", displayName, "ali", images = List(photos) { ImageItem(url("/f$it.jpg"), width = 1080, height = 1080, sizeBytes = 1000L + it) },
                videos = List(clips) { VideoSource("v$it", url("/v$it.mp4"), "Video ${it + 1}", Transport.HTTP, listOf(Quality(1080, directUrl = url("/v$it.mp4")))) })
        }
    }

    private fun picture(n: Int): ByteArray {
        val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888); b.eraseColor(Color.HSVToColor(floatArrayOf(n * 40f % 360, .6f, .8f)))
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private val card = "Bağlantıya bakılıyor"
    private val shade get() = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
    private fun asked() = shade.allNotifications.firstOrNull { it.channelId == "secim" }
    /** Arkaya bırakılan okumayı, telefonun yapacağı gibi çalıştırır. */
    private fun work() { val w = androidx.work.WorkManager.getInstance(app); until({ "arkadaki okuma bitmeli" }) { runCatching { w.getWorkInfosByTag(PickWorker::class.java.name).get().let { l -> l.isNotEmpty() && l.all { it.state.isFinished } } }.getOrDefault(false) } }

    @Before fun start() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        // WorkManager süreç boyunca tektir; önceki denemenin kapanmış veritabanını kullanmasın.
        Class.forName("androidx.work.impl.WorkManagerImpl").let { c -> for (f in listOf("sDelegatedInstance", "sDefaultInstance")) c.getDeclaredField(f).apply { isAccessible = true }.set(null, null) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = Regex("/f(\\d+)\\.jpg").find(request.path!!)?.groupValues?.get(1)?.toInt() ?: return MockResponse().setResponseCode(404)
                return MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(picture(n)))
            }
        }
        server.start()
    }
    /** Açık kalan pencerenin dönen halkası sonraki denemenin karelerini tutmasın. */
    @After fun close() { closeAll(); idle(); ShadowChoreographer.setPaused(false) }
    private fun closeAll() { opened.forEach { runCatching { it.pause().stop().destroy() } }; opened.clear() }
    @After fun stop() { app.manager.tray.value?.let(app.manager::dismissTray); server.shutdown() }

    /** Panoya [links] konmuşken düğmeye basılmış gibi açar. */
    private fun press(vararg links: String, on: Boolean = true, popups: Boolean = true): ActivityController<PasteActivity> {
        closeAll(); app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", links.joinToString("\n")))
        val c = Robolectric.buildActivity(PasteActivity::class.java).create().also { opened += it }
        val none = object : PageSniffer { override suspend fun sniff(url: String): SniffedPage? = null }
        BulkList::class.java.getDeclaredField("session").apply { isAccessible = true }.set(c.get().bulk, AnalysisSession(UniversalAnalyzer(PageFetcher(OkHttpClient()), setOf(site)), none))
        runBlocking { c.get().settings.update { it.copy(pickPhotos = on, popups = popups, theme = ThemeMode.DARK) } }
        ShadowToast.reset()
        ShadowChoreographer.setPaused(false); c.start().resume().visible(); idle()
        // Dönen halka hiç durmadığı için kareler bundan sonra ancak saat ilerletilince çizilir.
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)); c.windowFocusChanged(true)
        return c
    }

    private fun ActivityController<PasteActivity>.nodes() = get().nodes()
    private fun ActivityController<PasteActivity>.find(t: String) = get().find(t)
    private fun ActivityController<PasteActivity>.waitFor(t: String) = get().waitFor(t)
    private fun ActivityController<PasteActivity>.tap(t: String) = get().tap(t)
    private fun ActivityController<PasteActivity>.touch(x: Float, y: Float) = get().touch(x, y)
    private fun ActivityController<PasteActivity>.closed(says: String?) { until({ "pencere kapanmalı" }) { get().isFinishing }; assertEquals(says, ShadowToast.getTextOfLatestToast()) }
    private fun ActivityController<PasteActivity>.queued(): List<DownloadEntity> = runBlocking { app.manager.let { m -> m.javaClass.getDeclaredField("dao").apply { isAccessible = true }.get(m) as com.nova.downloader.database.DownloadDao }.observeActive().first() }

    @Test fun `ayar kapaliyken sorulmadan iner`() {
        val c = press(url("/p/3-0"), on = false); c.closed("Zembil indiriyor: En iyi")
        assertNull(c.find("Hangileri insin?"))
    }

    @Test fun `secilen fotograflar onaylaninca iner`() {
        gate = CompletableDeferred()
        val c = press(url("/p/7-0")); repeat(8) { idle() }; assertTrue("Hızlı okunanda kutu görünmez", c.nodes().isEmpty())
        c.waitFor(card); c.get().shot("sec-okunuyor")
        gate!!.complete(Unit); c.waitFor("Hangileri insin?"); repeat(20) { idle() }
        assertNotNull(c.find("7 fotoğraf · Kapadokya gezisi")); c.get().shot("sec-bos")
        // Seçim yokken onay düğmesi iş yapmaz.
        c.tap("Fotoğraf seç"); assertFalse(c.get().isFinishing)
        c.tap("Fotoğraf 1"); c.tap("Fotoğraf 3"); c.tap("Fotoğraf 4"); c.tap("Fotoğraf 4"); c.waitFor("İndir: 2 fotoğraf"); c.get().shot("sec-iki")
        assertTrue(c.queued().isEmpty())
        c.tap("İndir: 2 fotoğraf"); c.closed("Zembil indiriyor: 2 fotoğraf")
        assertEquals(listOf("/f0.jpg", "/f2.jpg").map(::url), c.queued().map { it.url }.sorted())
        assertTrue(c.get().bulk.items.value.isEmpty())
    }

    @Test fun `karisik gonderide hepsi secilir`() {
        val c = press(url("/p/3-2")); c.tap("Tümünü seç"); assertNotNull(c.find("İndir: 3 fotoğraf, 2 video")); c.get().shot("sec-karisik")
        c.tap("Video 2"); c.tap("İndir: 3 fotoğraf, 1 video"); c.closed("Zembil indiriyor: 3 fotoğraf, 1 video")
        assertEquals(listOf("/f0.jpg", "/f1.jpg", "/f2.jpg", "/v0.mp4").map(::url), c.queued().map { it.url }.sorted())
    }

    @Test fun `tek fotografta secim acilmaz`() {
        for ((post, total) in listOf("1-0" to 1, "0-1" to 2, "1-1" to 4)) {
            gate = CompletableDeferred(); val c = press(url("/p/$post")); c.waitFor(card)
            gate!!.complete(Unit); until({ "pencere kapanmalı" }) { assertNull(c.find("Hangileri insin?")); c.get().isFinishing }
            c.closed("Zembil indiriyor: En iyi"); assertEquals(total, c.queued().size)
        }
    }

    @Test fun `iki fotografta secim acilir`() {
        val c = press(url("/p/2-0")); c.waitFor("2 fotoğraf · Kapadokya gezisi"); assertTrue(c.queued().isEmpty())
        c.tap("Fotoğraf 2"); c.tap("İndir: 1 fotoğraf"); c.closed("Zembil indiriyor: 1 fotoğraf"); assertEquals(listOf(url("/f1.jpg")), c.queued().map { it.url })
    }

    /** Ekran donmaz: ilk dokunuşta pencere kalkar, okuma arkada biter ve seçim bildirimle sorulur. */
    @Test fun `okunurken dokununca telefon birakilir secim bildirimle sorulur`() {
        gate = CompletableDeferred()
        val c = press(url("/p/2-0")); c.waitFor(card); c.touch(200f, 300f); assertTrue(c.get().isFinishing); assertNull(asked())
        gate!!.complete(Unit); work(); until({ "bildirim gelmeli" }) { asked() != null }; assertTrue(c.queued().isEmpty())
        assertEquals("2 fotoğraf bulundu", asked()!!.extras.getString("android.title"))
        gate = null; broken = true // Yeniden okunursa hata çıkar; okunmuş sonuç kullanılmalı.
        closeAll()
        val again = Robolectric.buildActivity(PasteActivity::class.java, shadowOf(asked()!!.contentIntent).savedIntent).also { opened += it }
        ShadowChoreographer.setPaused(false); again.create().start().resume().visible(); idle(); ShadowChoreographer.setPaused(true); again.windowFocusChanged(true)
        again.waitFor("Hangileri insin?"); repeat(20) { idle() }; again.get().shot("sec-bildirim")
        again.tap("Fotoğraf 1"); again.tap("İndir: 1 fotoğraf"); again.closed("Zembil indiriyor: 1 fotoğraf"); assertEquals(listOf(url("/f0.jpg")), c.queued().map { it.url })
    }

    @Test fun `okunurken geri basinca tek dosya arkada iner`() {
        gate = CompletableDeferred()
        val d = press(url("/p/1-0")); d.get().onBackPressedDispatcher.onBackPressed(); until({ "pencere kapanmalı" }) { d.get().isFinishing }
        gate!!.complete(Unit); work(); assertEquals(1, d.queued().size); assertNull(asked())
    }

    @Test fun `bildirim kapaliyken birakilan baglanti sormadan iner`() {
        shade.setNotificationsEnabled(false); gate = CompletableDeferred()
        val d = press(url("/p/3-0")); d.waitFor(card); d.touch(200f, 300f); d.closed("Zembil indiriyor: En iyi")
    }

    @Test fun `okunurken vazgecilir ya da sormadan indirilir`() {
        gate = CompletableDeferred()
        press(url("/p/3-0")).let { it.tap("Vazgeç"); it.closed(null); assertTrue(it.get().bulk.items.value.isEmpty()) }
        press(url("/p/3-0")).let { it.tap("Sormadan indir"); it.closed("Zembil indiriyor: En iyi") }
    }

    @Test fun `kisa yazilar kapaliyken sessizce iner`() {
        val c = press(url("/p/1-0"), popups = false); until({ "pencere kapanmalı" }) { c.get().isFinishing }
        assertEquals(1, c.queued().size); assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test fun `sayfadaki tek asil fotograf tek sayilir`() {
        fun page(vararg i: ImageItem) = MediaAnalysis("https://s.com/a", MediaKind.GALLERY, "Sayfa", "s.com", images = i.toList(), loose = true)
        val big = ImageItem("https://s.com/foto.jpg", width = 1600, height = 1200)
        assertEquals(listOf(big), BulkList.lead(page(ImageItem("https://s.com/foto-1200x630.jpg", width = 1200, height = 630), big, ImageItem("https://s.com/ilgili.jpg", width = 400, height = 300))).images)
        page(big, ImageItem("https://s.com/baska.jpg", width = 1600, height = 1200)).let { assertEquals(it, BulkList.lead(it)) }
        page(big, ImageItem("https://s.com/kucuk.jpg", width = 300, height = 300)).copy(loose = false).let { assertEquals(it, BulkList.lead(it)) }
    }

    @Test fun `okunurken ayrilinca arkada surer`() {
        gate = CompletableDeferred()
        val c = press(url("/p/1-0")); c.userLeaving(); assertTrue(run { until({ "kapanmalı" }) { c.get().isFinishing }; true })
        gate!!.complete(Unit); work(); assertEquals(1, c.queued().size)
    }

    @Test fun `yalniz video veren sitede pencere acilmaz`() {
        gate = CompletableDeferred()
        val c = press("https://youtu.be/abc"); c.closed("Zembil indiriyor: En iyi"); assertTrue(c.nodes().isEmpty())
        for (u in listOf("https://www.instagram.com/p/a/", "https://site.com/a")) assertTrue(mayHavePhotos(listOf("https://youtu.be/a", u)))
        assertFalse(mayHavePhotos(emptyList())); assertTrue(mayHavePhotos(listOf("https://www.youtube.com/post/UgkxeIP_G_VzwOLlITj4J7f")))
    }

    @Test fun `vazgecince ve disina dokununca hicbir sey inmez`() {
        press(url("/p/3-0")).let { it.tap("Fotoğraf 1"); it.tap("Vazgeç"); it.closed(null); assertTrue(it.queued().isEmpty()) }
        press(url("/p/3-0")).let { c ->
            c.waitFor("Hangileri insin?").boundsInRoot.let { c.touch(it.left + 4, it.top + 4) }; assertFalse("Pencerenin içine dokunmak kapatmaz", c.get().isFinishing)
            c.touch(300f, 100f); c.closed(null); assertTrue(c.queued().isEmpty())
        }
    }

    @Test fun `okunamayan baglanti pencere acmadan listede kalir`() {
        broken = true
        val c = press(url("/p/3-0")); c.closed("İndirilemedi: ${ErrorKind.LOGIN_REQUIRED.message}"); assertNull(c.find("Hangileri insin?"))
        assertEquals(listOf(url("/p/3-0")), c.get().bulk.items.value.map { it.url })
    }

    @Test fun `birden cok baglanti birlikte secilir`() {
        val c = press(url("/p/2-0"), url("/p/2-1")); c.waitFor("4 fotoğraf, 1 video · 2 bağlantı")
        c.tap("Tümünü seç"); c.tap("İndir: 4 fotoğraf, 1 video"); c.closed("Zembil indiriyor: 4 fotoğraf, 1 video"); assertEquals(5, c.queued().size)
    }

    @Test fun `ekran donunce secim kalir`() {
        val c = press(url("/p/6-0")); c.tap("Fotoğraf 2"); c.waitFor("İndir: 1 fotoğraf")
        ShadowChoreographer.setPaused(false); RuntimeEnvironment.setQualifiers("w860dp-h400dp-land-xhdpi"); c.recreate(); c.windowFocusChanged(true)
        c.waitFor("İndir: 1 fotoğraf"); repeat(20) { idle() }; c.get().shot("sec-yatay")
        assertEquals(ToggleableState.On, c.find("Fotoğraf 2")!!.config.getOrNull(SemanticsProperties.ToggleableState))
    }

    @Test @Config(qualifiers = "w320dp-h568dp-hdpi") fun `kucuk ekran ve acik tema`() {
        val c = press(url("/p/9-3")); runBlocking { c.get().settings.update { it.copy(theme = ThemeMode.LIGHT) } }
        c.tap("Fotoğraf 1"); c.waitFor("İndir: 1 fotoğraf"); c.get().shot("sec-acik-kucuk")
        assertNotNull(c.find("Vazgeç")!!.config.getOrNull(SemanticsActions.OnClick))
    }

    @Test fun `ana ekrana donulunce kapanir`() {
        val c = press(url("/p/3-0")); c.waitFor("Hangileri insin?"); c.userLeaving(); assertTrue(c.get().isFinishing)
    }
}
