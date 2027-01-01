package com.nova.downloader

import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.nova.downloader.analyzer.AnalysisState
import com.nova.downloader.core.*
import com.nova.downloader.database.*
import com.nova.downloader.engine.LiveProgress
import com.nova.downloader.image.Gallery
import com.nova.downloader.image.ImageScreen
import com.nova.downloader.settings.*
import com.nova.downloader.ui.NovaTheme
import com.nova.downloader.ui.nova
import com.nova.downloader.video.VideoScreen
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Her ekranı örnek veriyle çizer, temel etkileşimi dener ve görüntüsünü build/ekranlar altına koyar. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun show(name: String, theme: ThemeMode = ThemeMode.DARK, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { NovaTheme(theme) { Box(Modifier.fillMaxSize().background(nova.bg)) { content() } } }
        rule.mainClock.advanceTimeBy(900)
        save(name)
    }
    private fun save(name: String) = rule.runOnUiThread { rule.activity.shot(name) }
    private fun d(id: Long, name: String, s: DownloadStatus, kind: MediaKind = MediaKind.VIDEO, q: String? = "1080p", err: String? = null, size: Long = 734_003_200) =
        DownloadEntity(id, "https://a.com", "https://a.com", name, name, "Klasör", kind, if (kind == MediaKind.GALLERY) Transport.BUNDLE else Transport.HTTP, platform = if (kind == MediaKind.GALLERY) "Pixiv" else "Vimeo", quality = q, status = s, totalBytes = size, doneBytes = size / 3, error = err, finishedAt = 1_766_500_000_000 + id, fileUri = "content://x/$id", favorite = id == 11L)
    private val active = listOf(d(1, "Big Buck Bunny [1080p].mp4", DownloadStatus.RUNNING), d(2, "Yaz Gecesi.zip", DownloadStatus.RUNNING, MediaKind.GALLERY, "12 görsel"), d(3, "Uzun bir belgesel adı ikinci satıra taşacak kadar uzun olsun [2160p].mkv", DownloadStatus.PAUSED, q = "2160p"), d(4, "Röportaj.mp3", DownloadStatus.QUEUED, MediaKind.AUDIO, "MP3"), d(5, "eski.mp4", DownloadStatus.FAILED, err = ErrorKind.EXPIRED.message))
    private val live = mapOf(1L to LiveProgress(312_000_000, 734_003_200, 8_600_000), 2L to LiveProgress(5, 12, 1_200_000, bytes = 23_000_000))
    private val done = listOf(d(11, "Sintel [1080p].mp4", DownloadStatus.DONE, MediaKind.MOVIE), d(12, "Çiçek_1.png", DownloadStatus.DONE, MediaKind.IMAGE, "2000×3000", size = 4_500_000), d(13, "ses kaydı.mp3", DownloadStatus.DONE, MediaKind.AUDIO, "MP3", size = 9_000_000))
    private val storage = Storage(256_000_000_000, 61_000_000_000)
    private val video = MediaAnalysis("https://v", MediaKind.VIDEO, "Dağların Ardında: Kuzey Rotası", "YouTube", "Gezgin Kanal", null, 754, listOf(VideoSource("a", "https://v", "V", Transport.YTDLP, listOf(
        Quality(2160, 3840, 60, "AV1", 1_610_612_736), Quality(1080, 1920, 60, "H.264", 412_000_000), Quality(720, 1280, 30, "H.264", 188_000_000, true), Quality(360, 640, 30, "H.264")),
        true, listOf(SubtitleTrack("tr", "Türkçe", false), SubtitleTrack("en", "İngilizce", true)), previewUrl = "https://p", hasWebm = true)))
    private val gallery = MediaAnalysis("https://g", MediaKind.GALLERY, "Yaz Gecesi", "Pixiv", "Sanatçı", images = List(7) { ImageItem("https://i/$it.png", width = 1400 + it * 200, height = if (it % 2 == 0) 2100 else 1200, sizeBytes = 2_400_000L + it) })

    @Composable private fun Home(state: AnalysisState = AnalysisState.Idle, clip: String? = "https://vimeo.com/1", onAnalyze: (String) -> Unit = {}) = HomeScreen(state, active, live, done, storage, clip, onAnalyze, {}, {}, {}, {}, {})
    @Composable private fun Downloads(tab: Int) = DownloadsScreen(active, done, live, { _, _ -> }, {}, {}, {}, {}, {}, tab)

    @Test fun `ana ekran`() {
        var got = ""
        show("ana-koyu") { Home { got = it } }
        rule.onNodeWithContentDescription("Bağlantı").performTextInput("https://a.com/v"); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Bul").performClick(); assertEquals("https://a.com/v", got)
    }
    @Test fun `ana ekran acik tema`() = show("ana-acik", ThemeMode.LIGHT) { Home(AnalysisState.Failed("https://a", NovaException(ErrorKind.LOGIN_REQUIRED), "https://l")) }
    @Test @Config(qualifiers = "w320dp-h568dp-hdpi") fun `engellenen gonderi tarayicida acilir`() {
        var opened: String? = null
        show("engel-kucuk") { com.nova.downloader.ui.FailurePanel(NovaException(ErrorKind.BLOCKED), "https://giris", { opened = it }, "https://gonderi") }
        rule.onNodeWithText("Gönderiyi aç").performClick(); assertEquals("https://gonderi", opened)
        rule.onNodeWithText("Giriş yap").performClick(); assertEquals("https://giris", opened)
    }
    @Test @Config(qualifiers = "w320dp-h568dp-hdpi") fun `ana ekran kucuk`() = show("ana-kucuk") { Home() }
    @Test fun `video sonucu`() {
        var c: com.nova.downloader.engine.VideoChoice? = null
        show("video-koyu") { VideoScreen(AnalysisState.Ready(video), emptyList(), {}, {}, { _, x -> c = x }, { _, _ -> }, {}) }
        rule.onNodeWithText("1080p").performClick(); rule.mainClock.advanceTimeBy(300)
        rule.onNode(hasText("1080p indir", substring = true)).performClick(); assertEquals(1080, c!!.quality!!.height); assertNull(c!!.audio)
    }
    @Test fun `kaliteler okunurken de indirilir`() {
        var c: com.nova.downloader.engine.VideoChoice? = null
        val early = video.copy(pending = true, videos = listOf(video.videos[0].copy(qualities = com.nova.downloader.analyzer.Manifests.upTo(false), subtitles = emptyList(), previewUrl = null, hasWebm = false)))
        var state by androidx.compose.runtime.mutableStateOf<AnalysisState>(AnalysisState.Ready(early))
        show("video-okunuyor") { VideoScreen(state, emptyList(), {}, {}, { _, x -> c = x }, { _, _ -> }, {}) }
        rule.onNodeWithText("En çok 720p").performClick(); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("İndir · En çok 720p").performClick(); assertTrue("height<=720" in c!!.quality!!.selector!!)
        assertNull(com.nova.downloader.engine.Requests.video(early, c!!, NovaSettings()).quality)
        state = AnalysisState.Ready(video); rule.mainClock.advanceTimeBy(600)
        rule.onNode(hasText("720p indir", substring = true)).performClick(); assertEquals(720, c!!.quality!!.height); assertFalse(c!!.quality!!.upTo)
    }
    @Test @Config(qualifiers = "w320dp-h568dp-hdpi") fun `video sonucu kucuk`() = show("video-kucuk", ThemeMode.LIGHT) { VideoScreen(AnalysisState.Ready(video), emptyList(), {}, {}, { _, _ -> }, { _, _ -> }, {}) }
    @Test fun `gorsel galerisi`() {
        var zip: Pair<Int, Boolean>? = null
        show("gorsel-koyu") { ImageScreen(AnalysisState.Ready(gallery), Gallery(gallery), emptyList(), {}, {}, { _, p, z -> zip = p.size to z }, { _, _ -> }, {}) }
        rule.onNodeWithContentDescription("Görsel 1").performClick(); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("ZIP").performClick(); assertEquals(6 to true, zip)
    }
    @Test @Config(qualifiers = "w900dp-h700dp-mdpi") fun `gorsel tablet`() = show("gorsel-tablet") { ImageScreen(AnalysisState.Ready(gallery), Gallery(gallery), emptyList(), {}, {}, { _, _, _ -> }, { _, _ -> }, {}) }
    @Test fun `google girisi uyarisi`() {
        var closed = false
        show("google-uyari") { com.nova.downloader.browser.GoogleNotice { closed = true } }
        rule.onNodeWithText("Anladım").performClick(); assertTrue(closed)
        val g = com.nova.downloader.browser.MediaSniffer::isGoogleLogin
        for (u in listOf("https://accounts.google.com/o/oauth2/v2/auth?client_id=1", "https://accounts.google.com/gsi/select?x=1", "https://accounts.google.com/v3/signin/identifier?x")) assertTrue(u, g(u))
        for (u in listOf("https://accounts.google.com/ServiceLogin?passive=true", "https://www.youtube.com/oauth", "https://accounts.google.com.kotu.net/o/oauth2/auth", "https://www.deviantart.com/users/login")) assertFalse(u, g(u))
    }
    @Test fun `gorsel girisleri`() {
        val opened = mutableListOf<String>()
        show("gorsel-giris") { ImageScreen(AnalysisState.Idle, null, emptyList(), {}, {}, { _, _, _ -> }, { _, _ -> }, { opened += it }) }
        rule.onNodeWithContentDescription("DeviantArt girişi").performClick(); rule.onNodeWithContentDescription("Pixiv girişi").performClick()
        assertEquals(listOf("https://www.deviantart.com/users/login", "https://accounts.pixiv.net/login"), opened)
    }
    @Test fun `suren indirmeler`() = show("indirmeler-koyu") { Downloads(0) }
    // Alt pencere ve onay kutusu ayrı pencerelerde açılır; en üstteki pencere çizilir.
    private fun top(name: String) = rule.runOnUiThread {
        val g = Class.forName("android.view.WindowManagerGlobal"); val views = g.getMethod("getWindowViews").invoke(g.getMethod("getInstance").invoke(null)) as List<*>
        val v = views.map { it as android.view.View }.last { it.width > 0 }; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
        java.io.File("build/ekranlar/$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
    }
    @Test fun `dosya secenekleri ve silme onayi`() {
        show("secenekler") { Downloads(1) }
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Seçenekler"))[0].performClick(); repeat(5) { rule.mainClock.advanceTimeBy(300); org.robolectric.shadows.ShadowLooper.idleMainLooper() }; top("secenekler")
        rule.onNodeWithText("Dosyayı sil").performClick(); repeat(5) { rule.mainClock.advanceTimeBy(300); org.robolectric.shadows.ShadowLooper.idleMainLooper() }; top("silme-onayi")
        rule.onNodeWithText("Dosya silinsin mi?").assertExists()
    }
    private fun settle() = repeat(5) { rule.mainClock.advanceTimeBy(300); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    @Test fun `sese cevirme ve kucultme`() {
        var got: Pair<Long, com.nova.downloader.engine.ConvertOptions>? = null
        show("donustur") { DownloadsScreen(active, done, live, { _, _ -> }, {}, {}, {}, {}, {}, 1, onConvert = { x, o -> got = x.id to o }) }
        rule.onAllNodes(hasContentDescription("Seçenekler"))[2].performClick(); settle()
        rule.onNodeWithText("Sese çevir ya da küçült").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle(); top("donustur")
        rule.onNodeWithText("En çok 100 MB").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle()
        assertEquals(100L shl 20, got!!.second.targetBytes); assertTrue(got!!.first in done.map { it.id })
        assertEquals(listOf(16L, 25L).map { it shl 20 }, shrinkSizes(30L shl 20)); assertTrue(shrinkSizes(10L shl 20).isEmpty())
    }
    @Test fun `donusturme karti`() {
        val c = listOf(d(1, "Ders kaydı.mp3", DownloadStatus.RUNNING, MediaKind.AUDIO, "MP3").copy(transport = Transport.CONVERT))
        show("donusuyor") { DownloadsScreen(c, emptyList(), mapOf(1L to LiveProgress(420, 1000, ratio = true)), { _, _ -> }, {}, {}, {}, {}, {}, 0) }
        rule.onNodeWithText("Dönüştürülüyor", substring = true).assertExists(); rule.onNodeWithContentDescription("Duraklat").assertDoesNotExist(); rule.onNodeWithText("Duraklat").assertDoesNotExist(); rule.onAllNodes(hasText("KB", substring = true)).assertCountEquals(0)
    }
    @Test @Config(qualifiers = "w400dp-h1500dp-xhdpi") fun `bolum ve altyazi`() {
        var c: com.nova.downloader.engine.VideoChoice? = null
        show("bolum") { VideoScreen(AnalysisState.Ready(video), emptyList(), {}, {}, { _, x -> c = x }, { _, _ -> }, {}, language = SubtitleLang.TR) }
        fun tap(t: String) { rule.onNode(hasText(t, substring = true) and hasClickAction()).performClick(); rule.mainClock.advanceTimeBy(500) }
        tap("2160p indir"); assertEquals(listOf("tr"), c!!.subtitles); assertFalse(c!!.wish); assertNull(c!!.clip)
        rule.onNodeWithText("Yalnızca bir bölümünü indir").performClick(); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithText("Bölümü indir").assertIsNotEnabled()
        "1230".forEach { k -> rule.onNodeWithContentDescription("Başlangıç").performTextInput("$k"); rule.mainClock.advanceTimeBy(60) }
        rule.onNodeWithText("12:30").assertExists()
        rule.onNodeWithContentDescription("Bitiş").performTextInput("1000"); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Bitiş, başlangıçtan sonra olmalı.").assertExists(); rule.onNodeWithText("Bölümü indir").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Bitiş").performTextReplacement("1234"); rule.mainClock.advanceTimeBy(500); save("bolum")
        rule.onNodeWithText("Bölümü indir").performClick(); assertEquals(com.nova.downloader.engine.Clip(750, 754), c!!.clip)
    }
    @Test @Config(qualifiers = "w400dp-h4500dp-xhdpi") fun `yeni ayarlar`() {
        var s = NovaSettings(); val asked = mutableListOf<String>()
        show("ayarlar-yeni") { SettingsScreen(s, { f -> s = f(s) }, storage, {}, {}, {}, {}, "2.2.0", true, UpdateState.Idle, {}, {}, {}, "", false, {}, null, {}, {}, { asked += "panel" }, { asked += "widget" }) }
        rule.onNodeWithText("Bildirim paneline ekle").performClick(); rule.onNodeWithText("Ana ekrana widget ekle").performClick(); assertEquals(listOf("panel", "widget"), asked)
        rule.onNodeWithContentDescription("Deniz").performClick(); assertEquals(Accent.DENIZ, s.accent)
        rule.onNodeWithText("Türkçe").performClick(); assertEquals(SubtitleLang.TR, s.subtitle)
        rule.onNodeWithText("Fotoğrafları seçerek indir").performClick(); assertTrue(s.pickPhotos)
    }
    @Test fun `renkler`() {
        rule.mainClock.autoAdvance = false
        var a by androidx.compose.runtime.mutableStateOf(Accent.NAR); var t by androidx.compose.runtime.mutableStateOf(ThemeMode.DARK)
        rule.setContent { NovaTheme(t, true, a) { Box(Modifier.fillMaxSize().background(nova.bg)) { Home() } } }
        for (x in Accent.entries - Accent.WALLPAPER) for (m in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) { a = x; t = m; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(900); save("renk-${x.name}-${if (m == ThemeMode.DARK) "koyu" else "acik"}") }
    }
    @Test fun `kitaplik`() = show("kitaplik-acik", ThemeMode.LIGHT) { Downloads(1) }
    @Test @Config(qualifiers = "w400dp-h4500dp-xhdpi") fun `ayarlar`() = show("ayarlar-koyu") {
        SettingsScreen(NovaSettings(), {}, storage, {}, {}, {}, {}, "1.0.0", true, UpdateState.Available(UpdateInfo(2, "1.1.0", "Daha hızlı analiz.", "a.apk", 90_000_000, "")), {}, {}, {}, "2025.11.12", false, {}, null, {})
    }
    @Test fun `kitaplik arama ve siralama`() {
        assertEquals(listOf("Çiçek_1.png"), library(done, "çiç", LibraryFilter.ALL, LibrarySort.NEW).map { it.fileName })
        assertEquals(listOf("Çiçek_1.png", "ses kaydı.mp3", "Sintel [1080p].mp4"), library(done, "", LibraryFilter.ALL, LibrarySort.NAME).map { it.fileName })
        assertEquals(1, library(done, "", LibraryFilter.FAVORITES, LibrarySort.NEW).size)
    }
    @Test fun `ana ekran ararken`() = show("ana-arama") { Home(AnalysisState.Loading("https://a.com/v")) }
    @Test fun `video arama ekrani`() = show("video-giris", ThemeMode.LIGHT) { VideoScreen(AnalysisState.Idle, emptyList(), {}, {}, { _, _ -> }, { _, _ -> }, {}) }
    @Test fun `ayarda sayi artirilir`() {
        var s = NovaSettings(maxConcurrent = 3)
        show("ayarlar-acik", ThemeMode.LIGHT) { SettingsScreen(NovaSettings(maxConcurrent = 3), { f -> s = f(s) }, storage, {}, {}, {}, {}, "2.0.0", true, UpdateState.Idle, {}, {}, {}, "", false, {}, null, {}) }
        repeat(2) { rule.onNodeWithContentDescription("Aynı anda indirme: artır").performClick() }
        assertEquals(5, s.maxConcurrent)
    }
    @Test fun `durum seridi`() {
        val seen = mutableListOf<com.nova.downloader.engine.Tray>(); var opened = 0
        val T = com.nova.downloader.engine.Tray(setOf(1, 2), 3); val ok = T.copy(pending = emptySet(), done = 5); val one = ok.copy(done = 1, name = "Tatil_1.jpg")
        show("serit") { androidx.compose.foundation.layout.Column { for (t in listOf(T, ok, one, ok.copy(failed = 1))) TrayBar(t, live, { seen += it }, { opened++ }) } }
        rule.onNodeWithText("3/5 iniyor").performClick(); assertEquals(1, opened)
        rule.onNodeWithText("5 dosya indirildi").assertExists(); rule.onNodeWithText("Tatil_1.jpg").assertExists(); rule.onNodeWithText("5 indirildi, 1 indirilemedi").assertExists()
        rule.mainClock.advanceTimeBy(4_500); rule.waitForIdle(); assertEquals(listOf(ok, one), seen)
    }
    @Test @Config(qualifiers = "w400dp-h4500dp-xhdpi") fun `gecmis kapatilir`() {
        var s = NovaSettings()
        show("ayar-gecmis") { SettingsScreen(s, { f -> s = f(s) }, storage, {}, {}, {}, {}, "2.0.2", true, UpdateState.Idle, {}, {}, {}, "", false, {}, null, {}) }
        rule.onNodeWithText("İndirme geçmişini tut").performClick(); assertFalse(s.keepHistory)
    }
    @Test @Config(qualifiers = "w400dp-h4500dp-xhdpi") fun `gorsel klasoru secilir`() {
        var s = NovaSettings(folderUri = "u", folderLabel = "IDM", imageFolderUri = "x", imageFolderLabel = "X"); var asked = 0
        show("ayar-klasor") { SettingsScreen(s, { f -> s = f(s) }, storage, {}, {}, {}, {}, "2.0.6", true, UpdateState.Idle, {}, {}, {}, "", false, {}, null, {}, { asked++ }) }
        rule.onNodeWithText("Görsel klasörü seç").performClick(); assertEquals(1, asked)
        rule.onNodeWithText("Kaldır").performClick(); assertEquals("" to "u", s.imageFolderUri to s.folderUri)
    }
    @Test fun `secilen klasor acilir`() {
        val tree = "content://com.android.externalstorage.documents/tree/primary%3AIDM"
        val want = "content://com.android.externalstorage.documents/document/primary%3AIDM"
        for (u in listOf(tree, "$tree/document/primary%3AIDM%2Fa.mp4")) assertEquals(want, chosenFolder(u).toString())
        for (u in listOf(null, "", "content://media/external/downloads/5")) assertNull(chosenFolder(u))
    }
    private val bulk = listOf(
        BulkItem("https://instagram.com/p/1", gallery.copy(title = "Tatil karışık", platform = "Instagram", videos = List(2) { VideoSource("v$it", "https://v/$it", "Video", Transport.HTTP, listOf(Quality(720))) })),
        BulkItem("https://youtu.be/2", video), BulkItem("https://www.instagram.com/p/gizli", error = ErrorKind.BLOCKED.message), BulkItem("https://www.tiktok.com/@a/video/123456", reading = true), BulkItem("https://vimeo.com/9", video.copy(title = "Beşinci bağlantı"))
    )
    private fun bulkScreen(name: String, items: List<BulkItem>, theme: ThemeMode = ThemeMode.DARK, onAdd: (List<String>) -> Unit = {}, onRemove: (String) -> Unit = {}, onRetry: (String) -> Unit = {}, onDownload: (BulkQuality) -> Unit = {}) {
        var open by androidx.compose.runtime.mutableStateOf(false)
        show("$name-kapali", theme) { HomeScreen(AnalysisState.Idle, emptyList(), emptyMap(), done, storage, "https://vimeo.com/1", {}, {}, {}, {}, {}, {}, open, items.size, { open = !open }, { BulkPanel(items, { onAdd(it); it.size }, onRemove, onRetry, {}, onDownload = onDownload) }) }
        rule.onNodeWithText("Toplu link").assertIsDisplayed().performClick(); rule.mainClock.advanceTimeBy(900); save(name)
        assertTrue(open); rule.onNodeWithText("Zembile ne koyalım?").assertDoesNotExist()
    }
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun `toplu link kucuk ekranda kaydirmadan acilir`() {
        val removed = mutableListOf<String>(); val retried = mutableListOf<String>(); val asked = mutableListOf<BulkQuality>()
        bulkScreen("toplu-kucuk", bulk, onRemove = { removed += it }, onRetry = { retried += it }, onDownload = { asked += it })
        rule.onNodeWithText("720p").assertIsDisplayed().performClick(); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("İndir: 7 fotoğraf, 4 video").assertIsDisplayed().performClick(); assertEquals(listOf(BulkQuality.P720), asked)
        rule.onAllNodesWithContentDescription("Listeden çıkar")[0].assertIsDisplayed().performClick(); assertEquals(listOf("https://vimeo.com/9"), removed)
        rule.onNodeWithContentDescription("Yeniden dene").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); assertEquals(listOf("https://www.instagram.com/p/gizli"), retried)
    }
    @Test fun `toplu link acik tema`() = bulkScreen("toplu-acik", bulk, ThemeMode.LIGHT)
    @Test fun `toplu linke yapistirilan baglantilar eklenir`() {
        val added = mutableListOf<List<String>>()
        bulkScreen("toplu-bos", emptyList(), onAdd = { added += it })
        rule.onNodeWithContentDescription("Bağlantı").performTextInput("bak https://www.instagram.com/p/a/ ve\nhttps://youtu.be/b"); rule.mainClock.advanceTimeBy(300)
        assertEquals(listOf(listOf("https://www.instagram.com/p/a/", "https://youtu.be/b")), added)
        rule.onNodeWithContentDescription("Panodan yapıştır").performClick(); rule.mainClock.advanceTimeBy(300); rule.onNodeWithText("Panoda bağlantı yok.").assertIsDisplayed()
    }
    @Test @Config(qualifiers = "w400dp-h4500dp-xhdpi") fun `arama motoru secilir`() {
        var s = NovaSettings()
        show("ayar-arama") { SettingsScreen(s, { f -> s = f(s) }, storage, {}, {}, {}, {}, "2.0.8", true, UpdateState.Idle, {}, {}, {}, "", false, {}, null, {}) }
        rule.onNodeWithText("Yandex").performClick(); assertEquals(SearchEngine.YANDEX, s.search)
        val a = com.nova.downloader.browser.MediaSniffer::address
        assertEquals("https://www.google.com/search?q=kedi+foto%C4%9Fraf%C4%B1", a(" kedi fotoğrafı ", SearchEngine.GOOGLE))
        assertEquals("https://site.com", a("site.com", SearchEngine.GOOGLE)); assertNull(a(" ", SearchEngine.GOOGLE))
    }
    private val list = com.nova.downloader.adapters.Playlist("Lineer Cebir Dersleri", "Matematik Kanalı", List(12) { com.nova.downloader.adapters.PlaylistItem(it + 1, "https://www.youtube.com/watch?v=v$it", if (it == 2) "[Private video]" else "Ders ${it + 1}: Vektör uzayları ve doğrusal bağımsızlık", "Matematik Kanalı", 2400L + it * 61, null, if (it == 2) "Gizli video" else null) }, 12)
    @Test fun `listeden secilir`() {
        var got: Triple<List<Int>, BulkQuality, Boolean>? = null
        show("liste") { PlaylistScreen(PlaylistState(list), {}, {}) { p, q, n -> got = Triple(p.map { it.index }, q, n) } }
        rule.onNodeWithText("11 videoyu indir").assertIsDisplayed()
        rule.onNodeWithText("1. Ders 1", substring = true).performClick(); rule.onNodeWithText("Ses (MP3)").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("10 sesi indir").performClick(); assertEquals(Triple(listOf(2) + (4..12), BulkQuality.AUDIO, true), got)
        rule.onNodeWithText("Seçimi kaldır").performClick(); rule.mainClock.advanceTimeBy(300); rule.onNodeWithText("Video seç").assertIsNotEnabled()
        rule.onNodeWithText("Tümünü seç").performClick(); rule.mainClock.advanceTimeBy(300); rule.onNodeWithText("11 sesi indir").assertExists()
    }
    @Test fun `liste hatasi`() { var again = 0; show("liste-hata", ThemeMode.LIGHT) { PlaylistScreen(PlaylistState(error = "Bu liste boş ya da gizli."), {}, { again++ }) { _, _, _ -> } }; rule.onNodeWithText("Yeniden dene").performClick(); assertEquals(1, again) }
    private val locked = listOf(VaultItem("a.mp4", "Tatil [1080p].mp4", "Tatil", MediaKind.VIDEO, 210_000_000, quality = "1080p"), VaultItem("b.jpg", "Kimlik.jpg", "Kimlik", MediaKind.IMAGE, 2_400_000))
    @Test fun `kilitli klasor`() {
        var out: VaultItem? = null; var added = emptyList<Long>()
        show("kilitli") { VaultScreen(locked, done, null, {}, { _, _ -> }, {}, { added = it.map { d -> d.id } }, { out = it }, {}, { java.io.File("yok") }) }
        rule.onNodeWithText(VAULT_WARNING).assertIsDisplayed()
        fun settle() = repeat(5) { rule.mainClock.advanceTimeBy(300); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        rule.onAllNodesWithContentDescription("Seçenekler")[1].performClick(); settle(); rule.onNodeWithText("Kilitten çıkar").performClick(); settle(); assertEquals("b.jpg", out!!.file)
        rule.onNodeWithContentDescription("Kitaplıktan ekle").performClick(); settle(); top("kilitli-ekle")
        rule.onAllNodesWithText("ses kaydı.mp3").onLast().performClick(); rule.mainClock.advanceTimeBy(300); rule.onNodeWithText("1 dosyayı kilitle").performClick(); assertEquals(listOf(13L), added)
    }
    @Test fun `kilitli klasorde kategoriler`() {
        val l = locked + VaultItem("c.jpg", "Bilet.jpg", "Bilet", MediaKind.IMAGE, 1_000_000) + VaultItem("d.mp3", "Kayıt.mp3", "Kayıt", MediaKind.AUDIO, 3_000_000)
        var order = emptyList<String>()
        show("kilitli-kategori") { VaultScreen(l, done, null, {}, { _, s -> order = s.map { it.file } }, {}, {}, {}, {}, { java.io.File("yok") }) }
        rule.onNodeWithText("Tümü 4").assertExists(); rule.onNodeWithText("Ses 1").assertExists(); rule.onNodeWithText("Diğer 0").assertDoesNotExist()
        rule.onNodeWithText("Fotoğraf 2").performClick(); rule.onNodeWithText("Bilet.jpg").performClick(); assertEquals(listOf("b.jpg", "c.jpg"), order); rule.onNodeWithText("Tatil [1080p].mp4").assertIsNotDisplayed()
    }
    @Test fun `kilitli klasorde kategoriler kapatilinca`() { show("kilitli-duz") { VaultScreen(locked, done, null, {}, { _, _ -> }, {}, {}, {}, {}, { java.io.File("yok") }, groups = false) }; rule.onNodeWithText("Tümü 2").assertDoesNotExist(); rule.onNodeWithText("Kimlik.jpg").assertExists() }

    /** Parmak oynatıcının üstündeyken de sayfa döner. */
    @Test fun `kilitli videolar arasinda kaydirilir`() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"))
        val l = List(3) { i -> java.io.File(dir, "v$i.mp4").let { f -> ViewItem(f.toURI().toString(), f.toURI().toString(), emptyMap(), PlayerRequest(f.toURI().toString(), "Video $i", secret = true), f) } }
        show("kilitli-video") { ViewerScreen(ViewerRequest(l, 0, true)) {} }
        rule.onNodeWithText("1 / 3 · Video 0").assertExists()
        rule.onRoot().performTouchInput { swipeLeft() }; rule.waitForIdle(); rule.onNodeWithText("2 / 3 · Video 1").assertExists()
        rule.onRoot().performTouchInput { swipeLeft() }; rule.waitForIdle(); rule.onNodeWithText("3 / 3 · Video 2").assertExists()
        rule.onRoot().performTouchInput { swipeRight() }; rule.waitForIdle(); rule.onNodeWithText("2 / 3 · Video 1").assertExists()
    }
    @Test fun `kilitli klasor kapali`() { var asked = 0; show("kilitli-kapali", ThemeMode.LIGHT) { VaultLocked(null, {}, { asked++ }) }; rule.onNodeWithText("Kilidi aç").performClick(); assertEquals(1, asked) }
    @Test fun `dosya kilitlenmeden once sorulur`() {
        val acts = mutableListOf<Action>()
        show("kilitle-onay") { DownloadsScreen(active, done, live, { a, _ -> acts += a }, {}, {}, {}, {}, {}, 1) }
        fun settle() = repeat(5) { rule.mainClock.advanceTimeBy(300); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        rule.onAllNodesWithContentDescription("Seçenekler")[0].performClick(); settle(); rule.onNodeWithText("Kilitli klasöre taşı").performClick(); settle(); top("kilitle-onay"); assertTrue(acts.isEmpty())
        rule.onNodeWithText("Kilitle").performClick(); assertEquals(listOf(Action.LOCK), acts)
    }
    @Test fun `logo`() = show("logo") { androidx.compose.foundation.layout.Column { for (id in listOf(R.mipmap.ic_launcher, com.nova.downloader.engine.R.drawable.ic_nova_notice)) androidx.compose.ui.viewinterop.AndroidView({ c -> android.widget.ImageView(c).apply { setImageResource(id) } }, Modifier.size(200.dp)) } }
}
