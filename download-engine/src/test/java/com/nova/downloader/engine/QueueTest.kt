package com.nova.downloader.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nova.downloader.core.*
import com.nova.downloader.database.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class QueueTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db = Room.inMemoryDatabaseBuilder(context, NovaDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.downloads()
    private val server = MockWebServer()
    private val data = Random(3).nextBytes(3 * 1024 * 1024)
    private val prefs = MutableStateFlow(NovaSettings(maxRetries = 1))
    private val limiter = SpeedLimiter()
    private val launches = AtomicInteger()
    private var online = true
    private val messages = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val out by lazy { tmp.newFolder("cikti") }
    private var ytArgs: List<Pair<String, String?>> = emptyList()

    private var ytRuns = 0
    private var ytFail = false
    private var subFail = false
    private val allArgs = mutableListOf<List<Pair<String, String?>>>()
    private var convert: suspend (File) -> File = { d -> d.mkdirs(); d.resolve("sonuc.mp3").apply { writeText("ses") } }
    private var converting = 0
    private val infos by lazy { InfoCache(tmp.newFolder("bilgi")) { clock } }
    private var clock = System.currentTimeMillis()
    private val fakeYt = object : YtDlp {
        override suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String {
            ytArgs = args; allArgs += args; ytRuns++
            if (ytFail && args.any { it.first == "--load-info-json" }) throw NovaException(ErrorKind.EXPIRED)
            val dir = File(args.first { it.first == "-o" }.second!!).parentFile!!
            onLine?.invoke("NOVA|137|50|100"); onLine?.invoke("NOVA|140|10|20")
            if (args.any { it.first == "--write-subs" }) { if (subFail) throw NovaException(ErrorKind.RATE_LIMITED); dir.resolve("media.tr.srt").writeText("alt") } else dir.resolve("media.mp4").writeText("video")
            return ""
        }
        override suspend fun version() = "x"
        override suspend fun update() = false
    }
    private val trees = mutableListOf<Pair<String, String>>()
    private val publisher = object : Publisher {
        override suspend fun publish(file: File, name: String, kind: MediaKind, folder: String, treeUri: String): Published {
            trees += name to treeUri
            val t = out.resolve(folder).apply { mkdirs() }.resolve(name); file.copyTo(t, true)
            return Published(t.path, name, t.length(), "sha")
        }
        override suspend fun delete(uri: String) = File(uri).delete()
        override suspend fun exists(uri: String) = File(uri).exists()
    }
    private val sessions = object : SessionStore { override fun cookieHeader(url: String): String? = null; override fun clear() {} }
    private val manager by lazy {
        val http = HttpDownloader(OkHttpClient(), limiter)
        DownloadManager(dao, http, YtDlpTask(fakeYt, CookieFile(context, sessions), infos), BundleTask(http), publisher,
            object : SettingsRepository { override val settings = prefs; override suspend fun update(transform: (NovaSettings) -> NovaSettings) { prefs.value = transform(prefs.value) } },
            limiter, WorkDirs(tmp.root), object : QueueLauncher { override fun launch() { launches.incrementAndGet() }; override fun launchConvert() { converting++ } },
            object : Connectivity { override fun online() = online },
            object : DownloadEvents { override fun done(item: DownloadEntity, note: String?) { messages += "ok ${item.fileName}"; note?.let { messages += it } }; override fun failed(item: DownloadEntity, message: String) { messages += message } }, AudioTagger(okhttp3.OkHttpClient()),
            object : Converter { override suspend fun convert(source: String, o: ConvertOptions, dir: File, onProgress: (Float) -> Unit): File { onProgress(.5f); return convert(dir) } })
    }

    @Before fun start() {
        HttpDownloader.BACKOFF_MS = 5
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path!!.startsWith("/yok")) return MockResponse().setResponseCode(404)
                val r = request.getHeader("Range") ?: return MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(data))
                val (a, b) = r.removePrefix("bytes=").split('-').map { it.toInt() }
                return MockResponse().setResponseCode(206).setHeader("Content-Type", "image/png").setHeader("Content-Range", "bytes $a-$b/${data.size}").setBody(Buffer().write(data, a, b - a + 1))
            }
        }
        server.start()
    }
    @After fun stop() { server.shutdown(); db.close() }

    private fun item(name: String, path: String = "/$name", kind: MediaKind = MediaKind.IMAGE, t: Transport = Transport.HTTP, options: String = "{}") =
        DownloadEntity(url = server.url(path).toString(), pageUrl = "p", title = name, fileName = name, folder = "S/E", kind = kind, transport = t, options = options)

    @Test fun `kuyruk biter hata digerlerini durdurmaz`() = runBlocking {
        manager.enqueue(listOf(item("a.jpg"), item("b", "/yok"), item("c")))
        assertEquals(1, launches.get())
        assertFalse(manager.runQueue())
        val all = (1L..3L).map { dao.get(it)!! }
        assertEquals(listOf(DownloadStatus.DONE, DownloadStatus.FAILED, DownloadStatus.DONE), all.map { it.status })
        assertEquals("a.png", all[0].fileName)
        assertEquals("NOT_FOUND", all[1].errorKind)
        assertArrayEquals(data, out.resolve("S/E/c.png").readBytes())
        assertTrue(WorkDirs(tmp.root).base.listFiles().orEmpty().none { it.name == "1" })
    }

    @Test fun `gorseller ayri klasore gider`() = runBlocking {
        prefs.value = prefs.value.copy(folderUri = "IDM", imageFolderUri = "X")
        manager.enqueue(listOf(item("a.png"), item("b.zip", kind = MediaKind.FILE))); manager.runQueue()
        prefs.value = prefs.value.copy(imageFolderUri = "")
        manager.enqueue(listOf(item("c.png"))); manager.runQueue()
        assertEquals(mapOf("a.png" to "X", "b.zip" to "IDM", "c.png" to "IDM"), trees.toMap())
        val s = NovaSettings(folderUri = "IDM", imageFolderUri = "X")
        assertEquals(listOf("X", "X", "IDM", "IDM", "IDM", "IDM"), listOf(MediaKind.IMAGE, MediaKind.GALLERY, MediaKind.VIDEO, MediaKind.MOVIE, MediaKind.AUDIO, MediaKind.FILE).map(s::folderFor))
    }

    @Test fun `duraklat devam et iptal`() = runBlocking {
        prefs.value = prefs.value.copy(speedLimit = 1024 * 1024)
        manager.enqueue(listOf(item("a.png"), item("b.png")))
        val loop = launch(Dispatchers.Default) { manager.runQueue() }
        while ((manager.live.value[1]?.done ?: 0) < 200_000) delay(20)
        manager.pause(1)
        assertEquals(DownloadStatus.PAUSED, dao.get(1)!!.status)
        assertTrue(dao.get(1)!!.doneBytes > 0)
        manager.cancel(2)
        withTimeout(5000) { loop.join() }
        assertNull(dao.get(2)); assertFalse(WorkDirs(tmp.root).of(2).exists())
        prefs.value = prefs.value.copy(speedLimit = 0)
        manager.resume(1); manager.runQueue()
        assertEquals(DownloadStatus.DONE, dao.get(1)!!.status)
        assertArrayEquals(data, out.resolve("S/E/a.png").readBytes())
    }

    @Test fun `sistem durdurursa is kuyruga doner`() = runBlocking {
        prefs.value = prefs.value.copy(speedLimit = 512 * 1024)
        manager.enqueue(listOf(item("a.png")))
        val loop = launch(Dispatchers.Default) { manager.runQueue() }
        while ((manager.live.value[1]?.done ?: 0) < 100_000) delay(20)
        loop.cancelAndJoin()
        assertEquals(DownloadStatus.QUEUED, dao.get(1)!!.status)
        prefs.value = prefs.value.copy(speedLimit = 0)
        manager.runQueue()
        assertEquals(DownloadStatus.DONE, dao.get(1)!!.status)
    }

    @Test fun `ag yoksa bekler hata yazmaz`() = runBlocking {
        online = false
        val it = item("a.png"); server.shutdown()
        manager.enqueue(listOf(it))
        assertTrue(manager.runQueue())
        assertEquals(DownloadStatus.QUEUED, dao.get(1)!!.status)
        assertTrue(messages.isEmpty())
    }

    @Test fun `gecmis kapaliyken kayit kalmaz dosya kalir`() = runBlocking {
        prefs.value = prefs.value.copy(keepHistory = false)
        manager.enqueue(listOf(item("a.png"), item("b", "/yok"), item("Film", kind = MediaKind.MOVIE, t = Transport.YTDLP, options = YtOptions(subtitles = listOf("tr")).toJson())))
        assertEquals(3, manager.tray.value!!.pending.size)
        manager.runQueue()
        assertNull(dao.get(1)); assertEquals(DownloadStatus.FAILED, dao.get(2)!!.status); assertNull(dao.get(3)); assertTrue(dao.group("sub:3").isEmpty())
        assertArrayEquals(data, out.resolve("S/E/a.png").readBytes()); assertTrue(out.resolve("S/E/Film.tr.srt").exists()); assertTrue("ok a.png" in messages)
        val t = manager.tray.value!!; assertTrue(t.finished); assertEquals(2 to 1, t.done to t.failed)
        manager.dismissTray(t); assertNull(manager.tray.value)
    }

    @Test fun `iptal ve duraklatma ozetten duser`() = runBlocking {
        manager.enqueue(listOf(item("a.png"), item("b.png"))); manager.cancel(1); assertEquals(setOf(2L), manager.tray.value!!.pending)
        manager.pauseAll(); assertNull(manager.tray.value)
    }

    @Test fun `gorseller iki kati birlikte iner`() = runBlocking {
        prefs.value = prefs.value.copy(maxConcurrent = 2, speedLimit = 512 * 1024)
        manager.enqueue((1..6).map { item("$it.png") })
        val loop = launch(Dispatchers.Default) { manager.runQueue() }
        withTimeout(5000) { while (manager.live.value.size < 4) delay(10) }; delay(200); assertEquals(4, manager.live.value.size)
        loop.cancelAndJoin()
    }

    @Test fun `oncelik sirasi`() = runBlocking {
        prefs.value = prefs.value.copy(maxConcurrent = 1)
        manager.enqueue(listOf(item("a.png"), item("b.png"), item("c.png")))
        manager.prioritize(3); manager.runQueue()
        assertEquals("ok c.png", messages.first())
    }

    @Test fun `zip paketi olusur`() = runBlocking {
        val items = (1..5).map { BundleItem(server.url("/$it").toString(), "sayfa.png", mapOf("Referer" to "https://www.pixiv.net/")) }
        manager.enqueue(listOf(item("Eser", kind = MediaKind.GALLERY, t = Transport.BUNDLE, options = BundleTask.toJson(items))))
        manager.runQueue()
        ZipFile(out.resolve("S/E/Eser.zip")).use { z ->
            assertEquals(listOf("sayfa.png", "sayfa_1.png", "sayfa_2.png", "sayfa_3.png", "sayfa_4.png"), z.entries().toList().map { it.name })
            assertArrayEquals(data, z.getInputStream(z.getEntry("sayfa_4.png")).readBytes())
        }
        assertEquals("https://www.pixiv.net/", server.takeRequest().getHeader("Referer"))
    }

    @Test fun `video ve altyazi yayinlanir`() = runBlocking {
        val opt = YtOptions("bv*[height=720]+ba", Container.MKV, subtitles = listOf("tr"))
        assertEquals(opt, YtOptions.fromJson(opt.toJson()))
        manager.enqueue(listOf(item("Film", kind = MediaKind.MOVIE, t = Transport.YTDLP, options = opt.toJson())))
        manager.runQueue()
        assertEquals("Film.mp4", dao.get(1)!!.fileName)
        assertEquals("Film.tr.srt", dao.group("sub:1").single().fileName)
        assertTrue(("--merge-output-format" to "mkv") in allArgs[0] && ("--sub-langs" to "tr") in allArgs[1])
    }

    @Test fun `altyazi alinamazsa video yine iner`() = runBlocking {
        subFail = true
        fun film(n: String, o: YtOptions) = item(n, kind = MediaKind.VIDEO, t = Transport.YTDLP, options = o.toJson())
        manager.enqueue(listOf(film("Secili", YtOptions(subtitles = listOf("tr"))), film("Ayardan", YtOptions(wish = "tr")))); manager.runQueue()
        assertEquals(listOf(DownloadStatus.DONE, DownloadStatus.DONE), listOf(1L, 2L).map { dao.get(it)!!.status })
        assertEquals(1, messages.count { it == "Altyazı alınamadı" }); assertTrue(dao.group("sub:1").isEmpty())
        assertTrue(allArgs.any { ("--sub-langs" to "tr,tr-TR") in it && ("--write-auto-subs" to null) in it })
    }

    @Test fun `bolum indirirken geri cevrilen istek yeniden denenir`() = runBlocking {
        val dir = tmp.newFolder(); var runs = 0
        val yt = object : YtDlp {
            override suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String {
                if (++runs < 3) { dir.resolve("media.webm").writeText("yarım"); throw Errors.fromYtDlp("Server returned 403 Forbidden (access denied)\nERROR: ffmpeg exited with code 1") }
                dir.resolve("media.mp4").writeText("video"); return ""
            }
            override suspend fun version() = ""; override suspend fun update() = false
        }
        val none = object : SessionStore { override fun cookieHeader(url: String): String? = null; override fun clear() {} }
        val task = YtDlpTask(yt, CookieFile(androidx.test.core.app.ApplicationProvider.getApplicationContext(), none), InfoCache(tmp.newFolder()) { 0 })
        assertEquals(listOf("media.mp4"), task.download("https://a.com", emptyMap(), YtOptions(start = 5), dir, 1, 1, 0) { _, _, _ -> }.map { it.name }); assertEquals(3, runs)
        runs = -9
        val e = runCatching { task.download("https://a.com", emptyMap(), YtOptions(start = 5), dir, 1, 1, 0) { _, _, _ -> } }.exceptionOrNull() as NovaException
        assertEquals(ErrorKind.FORBIDDEN, e.kind); assertEquals(-6, runs)
    }

    @Test fun `donusturme ayri sirada teker teker calisir`() = runBlocking {
        val gate = CompletableDeferred<Unit>(); var now = 0; var most = 0
        convert = { d -> now++; most = maxOf(most, now); gate.await(); now--; d.mkdirs(); d.resolve("sonuc.mp3").apply { writeText("ses") } }
        val source = DownloadEntity(url = "u", pageUrl = "p", title = "Ders", fileName = "Ders.mp4", kind = MediaKind.VIDEO, transport = Transport.HTTP, fileUri = "content://x/1")
        val jobs = listOf(Requests.convert(source, ConvertOptions()), Requests.convert(source, ConvertOptions(50L shl 20)))
        assertEquals(listOf("Ders", "Ders (50,0 MB)"), jobs.map { it.fileName }); assertEquals(ConvertOptions(50L shl 20), ConvertOptions.fromJson(jobs[1].options)); assertEquals(ConvertOptions(), ConvertOptions.fromJson(jobs[0].options))
        manager.enqueue(jobs); assertEquals(0 to 1, launches.get() to converting); assertTrue(manager.tray.value!!.convert)
        manager.enqueue(listOf(item("a.png"))); assertEquals(1, launches.get()); assertFalse(manager.tray.value!!.convert)
        val side = launch(Dispatchers.Default) { manager.runQueue(convert = true) }
        withTimeout(5000) { while (manager.live.value.values.none { it.ratio && it.fraction == .5f }) delay(10) }
        // Dönüştürme sürerken indirme beklemez ve süren dönüştürmeyi kuyruğa geri atmaz.
        assertFalse(manager.runQueue()); assertEquals(DownloadStatus.DONE, dao.get(3)!!.status); assertEquals(DownloadStatus.RUNNING, dao.get(1)!!.status)
        manager.pauseAll(); assertEquals(DownloadStatus.RUNNING, dao.get(1)!!.status)
        gate.complete(Unit); withTimeout(5000) { side.join() }
        assertEquals(1, most); assertEquals("Ders.mp3", dao.get(1)!!.fileName); assertEquals(MediaKind.AUDIO, dao.get(1)!!.kind)
        assertFalse(WorkDirs(tmp.root).of(1).exists())
    }

    @Test fun `analizdeki bilgi yeniden kullanilir ve bozuksa site bastan okunur`() = runBlocking {
        infos.save("https://a.com/v", null, "{}")
        assertNull(infos.find("https://a.com/v", 2))
        runBlocking {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); var over = false
            val read = launch { infos.reading("https://a.com/w") { gate.await() } }; kotlinx.coroutines.yield()
            val wait = launch { infos.await("https://a.com/w"); over = true }; kotlinx.coroutines.yield(); assertFalse(over)
            gate.complete(Unit); read.join(); wait.join(); infos.await("https://a.com/w")
        }
        val task = YtDlpTask(fakeYt, CookieFile(context, sessions), infos)
        suspend fun go() = task.download("https://a.com/v", emptyMap(), YtOptions(), tmp.newFolder(), 1, 1, 0) { _, _, _ -> }
        go(); assertEquals(1, ytRuns); assertTrue(ytArgs.any { it.first == "--load-info-json" })
        ytFail = true; go(); assertEquals(3, ytRuns); assertTrue(ytArgs.none { it.first == "--load-info-json" })
        assertNull(infos.find("https://a.com/v", null))
        infos.save("https://a.com/v", null, "{}"); clock += 3 * 3_600_000L; assertNull(infos.find("https://a.com/v", null))
    }

    @Test fun `yt-dlp ilerlemesi birikir`() {
        val p = YtProgress(1000)
        p.accept("NOVA|137|400|800"); assertEquals(400L, p.done); assertEquals(1000L, p.total)
        p.accept("NOVA|137|800|800"); p.accept("NOVA|140|100|200.5"); assertEquals(900L, p.done)
        p.accept("[Merger] x"); assertTrue(p.processing)
        assertFalse(p.accept("[download] x"))
    }
}
