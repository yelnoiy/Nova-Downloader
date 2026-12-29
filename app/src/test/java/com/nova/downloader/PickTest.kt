package com.nova.downloader

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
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
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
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

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = Regex("/f(\\d+)\\.jpg").find(request.path!!)?.groupValues?.get(1)?.toInt() ?: return MockResponse().setResponseCode(404)
                return MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(picture(n)))
            }
        }
        server.start()
    }
    /** Açık kalan pencerenin dönen halkası sonraki denemenin karelerini tutmasın. */
    @After fun close() { opened.forEach { runCatching { it.pause().stop().destroy() } }; idle(); ShadowChoreographer.setPaused(false) }
    @After fun stop() { app.manager.tray.value?.let(app.manager::dismissTray); server.shutdown() }

    // Compose'un değişiklik bildirimi sürecin ilk ekranına bağlıdır; sonraki denemelerde elle yollanır.
    private fun idle(ms: Long = 40) { Snapshot.sendApplyNotifications(); ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(ms)); Thread.sleep(5) }
    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!ok()) { if (System.currentTimeMillis() > end) fail("Beklenen olmadı: $what"); idle() } }

    /** Panoya [links] konmuşken düğmeye basılmış gibi açar. */
    private fun press(vararg links: String, on: Boolean = true): ActivityController<PasteActivity> {
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", links.joinToString("\n")))
        val c = Robolectric.buildActivity(PasteActivity::class.java).create().also { opened += it }
        val none = object : PageSniffer { override suspend fun sniff(url: String): SniffedPage? = null }
        BulkList::class.java.getDeclaredField("session").apply { isAccessible = true }.set(c.get().bulk, AnalysisSession(UniversalAnalyzer(PageFetcher(OkHttpClient()), setOf(site)), none))
        runBlocking { c.get().settings.update { it.copy(pickPhotos = on, theme = ThemeMode.DARK) } }
        ShadowToast.reset()
        ShadowChoreographer.setPaused(false); c.start().resume().visible(); idle()
        // Dönen halka hiç durmadığı için kareler bundan sonra ancak saat ilerletilince çizilir.
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16)); c.windowFocusChanged(true)
        return c
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun ActivityController<PasteActivity>.nodes(): List<SemanticsNode> = views(get().window.decorView).filterIsInstance<RootForTest>().flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true) }
    private fun SemanticsNode.says() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    private fun ActivityController<PasteActivity>.find(t: String) = nodes().firstOrNull { n -> n.says().any { t in it } }
    private fun ActivityController<PasteActivity>.waitFor(t: String): SemanticsNode { until("\"$t\" görünmeli; ekranda: ${nodes().flatMap { it.says() }}") { find(t) != null }; repeat(12) { idle() }; return find(t)!! }
    /** Gerçek dokunuş: üstte başka bir şey varsa ona gider. */
    private fun ActivityController<PasteActivity>.touch(x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        for ((a, d) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 30L)) { val e = MotionEvent.obtain(now, now + d, a, x, y, 0); get().window.decorView.dispatchTouchEvent(e); e.recycle(); idle() }
        repeat(8) { idle() }
    }
    private fun ActivityController<PasteActivity>.tap(t: String) = waitFor(t).boundsInRoot.center.let { touch(it.x, it.y) }
    private fun ActivityController<PasteActivity>.closed(says: String?) { until("pencere kapanmalı") { get().isFinishing }; assertEquals(says, ShadowToast.getTextOfLatestToast()) }
    private fun ActivityController<PasteActivity>.queued(): List<DownloadEntity> = runBlocking { app.manager.let { m -> m.javaClass.getDeclaredField("dao").apply { isAccessible = true }.get(m) as com.nova.downloader.database.DownloadDao }.observeActive().first() }

    @Test fun `ayar kapaliyken sorulmadan iner`() {
        val c = press(url("/p/3-0"), on = false); c.closed("Zembil indiriyor: En iyi")
        assertNull(c.find("Hangileri insin?"))
    }

    @Test fun `secilen fotograflar onaylaninca iner`() {
        gate = CompletableDeferred()
        val c = press(url("/p/7-0")); c.waitFor("Bağlantıya bakılıyor"); c.get().shot("sec-okunuyor")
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

    @Test fun `tek fotograf ve video sorulmadan iner`() {
        press(url("/p/1-0")).let { it.closed("Zembil indiriyor: En iyi"); assertEquals(1, it.queued().size) }
        press(url("/p/0-1")).let { it.closed("Zembil indiriyor: En iyi"); assertEquals(2, it.queued().size) }
    }

    @Test fun `yalniz video veren sitede pencere acilmaz`() {
        gate = CompletableDeferred()
        val c = press("https://youtu.be/abc"); c.closed("Zembil indiriyor: En iyi"); assertTrue(c.nodes().isEmpty())
        for (u in listOf("https://www.instagram.com/p/a/", "https://site.com/a")) assertTrue(mayHavePhotos(listOf("https://youtu.be/a", u)))
        assertFalse(mayHavePhotos(emptyList()))
    }

    @Test fun `vazgecince ve disina dokununca hicbir sey inmez`() {
        press(url("/p/3-0")).let { it.tap("Fotoğraf 1"); it.tap("Vazgeç"); it.closed(null); assertTrue(it.queued().isEmpty()) }
        press(url("/p/3-0")).let { c ->
            c.waitFor("Hangileri insin?").boundsInRoot.let { c.touch(it.left + 4, it.top + 4) }; assertFalse("Pencerenin içine dokunmak kapatmaz", c.get().isFinishing)
            c.touch(300f, 100f); c.closed(null); assertTrue(c.queued().isEmpty())
        }
    }

    @Test fun `beklemeden indir`() {
        gate = CompletableDeferred()
        val c = press(url("/p/5-0")); c.tap("Beklemeden indir"); c.closed("Zembil indiriyor: En iyi")
    }

    @Test fun `okunamayan baglanti hatasini gosterir`() {
        broken = true
        val c = press(url("/p/3-0")); c.waitFor(ErrorKind.LOGIN_REQUIRED.message); c.get().shot("sec-hata")
        broken = false; c.tap("Yeniden dene"); c.waitFor("Hangileri insin?")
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
