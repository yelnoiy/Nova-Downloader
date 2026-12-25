package com.nova.downloader.engine

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

class HttpDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val data = Random(7).nextBytes(6 * 1024 * 1024 + 123)
    private val limiter = SpeedLimiter()
    private val engine = HttpDownloader(OkHttpClient.Builder().readTimeout(3, TimeUnit.SECONDS).build(), limiter)
    private val ranges = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var etag = "\"v1\""

    @Before fun start() { HttpDownloader.BACKOFF_MS = 10; server.start() }
    @After fun stop() = server.shutdown()

    private fun serve(ranged: Boolean = true, hook: (RecordedRequest, Int) -> MockResponse? = { _, _ -> null }) {
        val count = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hook(request, count.incrementAndGet())?.let { return it }
                val range = request.getHeader("Range")
                val ifRange = request.getHeader("If-Range")
                if (!ranged || range == null || ifRange != null && ifRange != etag) return MockResponse().setBody(Buffer().write(data)).setHeader("ETag", etag)
                ranges += range
                val (a, b) = range.removePrefix("bytes=").split('-').map { it.toInt() }
                return MockResponse().setResponseCode(206).setHeader("ETag", etag)
                    .setHeader("Content-Range", "bytes $a-$b/${data.size}").setBody(Buffer().write(data, a, b - a + 1))
            }
        }
    }
    private fun job(f: File, c: Int = 6) = HttpJob(server.url("/f.bin").toString(), mapOf("Referer" to "https://r/"), f, c, 3)
    private fun kind(block: suspend () -> Unit): ErrorKind = runBlocking { try { block(); throw AssertionError("hata bekleniyordu") } catch (e: NovaException) { e.kind } }

    @Test fun `cok baglantiyla indirir ve icerik ayni kalir`() = runBlocking {
        serve(); val f = tmp.root.resolve("a")
        engine.download(job(f)) { _, _ -> }
        assertArrayEquals(data, f.readBytes())
        assertTrue(ranges.size > 4)
        assertFalse(HttpDownloader.stateFile(f).exists())
        assertEquals("https://r/", server.takeRequest().getHeader("Referer"))
    }

    @Test fun `range yoksa tek baglanti kullanir`() = runBlocking {
        serve(ranged = false); val f = tmp.root.resolve("a")
        engine.download(job(f)) { _, _ -> }
        assertArrayEquals(data, f.readBytes())
        assertEquals(2, server.requestCount)
    }

    @Test fun `kucuk dosya tek istekle iner`() = runBlocking {
        serve(); val f = tmp.root.resolve("a")
        engine.download(job(f).copy(small = true)) { _, _ -> }
        assertArrayEquals(data, f.readBytes()); assertEquals(1, server.requestCount); assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test fun `kucuk sanilan buyuk dosya parcali iner`() = runBlocking {
        val big = Random(1).nextBytes(9 * 1024 * 1024)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val r = request.getHeader("Range") ?: return MockResponse().setHeader("Accept-Ranges", "bytes").setBody(Buffer().write(big))
                ranges += r; val (a, b) = r.removePrefix("bytes=").split('-').map { it.toInt() }
                return MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes $a-$b/${big.size}").setBody(Buffer().write(big, a, b - a + 1))
            }
        }
        val f = tmp.root.resolve("b"); engine.download(job(f).copy(small = true)) { _, _ -> }
        assertArrayEquals(big, f.readBytes()); assertTrue(ranges.size > 4)
    }

    @Test fun `kucuk dosyada kopan baglanti ve html`() = runBlocking {
        serve { _, n -> if (n == 1) MockResponse().setResponseCode(503) else null }
        val f = tmp.root.resolve("a"); engine.download(job(f).copy(small = true)) { _, _ -> }; assertArrayEquals(data, f.readBytes())
        serve { _, _ -> MockResponse().setHeader("Content-Type", "text/html").setBody("<html>") }
        assertEquals(ErrorKind.UNSUPPORTED, kind { engine.download(job(f).copy(small = true, rejectHtml = true)) { _, _ -> } })
    }

    @Test fun `duraklatilip kaldigi yerden devam eder`() = runBlocking {
        serve(); val f = tmp.root.resolve("a")
        limiter.bytesPerSecond = 3L * 1024 * 1024
        var seen = 0L
        val j = launch(Dispatchers.Default) { engine.download(job(f)) { d, _ -> seen = d } }
        while (seen < 1024 * 1024) delay(20)
        j.cancelAndJoin()
        assertTrue(HttpDownloader.stateFile(f).exists())
        limiter.bytesPerSecond = 0; ranges.clear()
        engine.download(job(f)) { _, _ -> }
        assertArrayEquals(data, f.readBytes())
        val asked = ranges.drop(1).sumOf { r -> r.removePrefix("bytes=").split('-').map(String::toLong).let { it[1] - it[0] + 1 } }
        assertTrue("yeniden istenen $asked", asked < data.size)
    }

    @Test fun `dosya degisirse bastan indirir`() = runBlocking {
        serve(); val f = tmp.root.resolve("a")
        limiter.bytesPerSecond = 3L * 1024 * 1024
        var seen = 0L
        val j = launch(Dispatchers.Default) { engine.download(job(f)) { d, _ -> seen = d } }
        while (seen < 1024 * 1024) delay(20)
        j.cancelAndJoin(); limiter.bytesPerSecond = 0
        etag = "\"v2\""; data.fill(9)
        engine.download(job(f)) { _, _ -> }
        assertArrayEquals(data, f.readBytes())
    }

    @Test fun `kopan baglantida yeniden dener`() = runBlocking {
        serve { _, n -> if (n in 3..5) MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START) else null }
        val f = tmp.root.resolve("a")
        engine.download(job(f)) { _, _ -> }
        assertArrayEquals(data, f.readBytes())
    }

    @Test fun `sunucu fazla baglantiyi reddederse azaltir`() = runBlocking {
        val open = AtomicInteger()
        serve { _, n -> if (n > 1 && open.incrementAndGet() > 2 && n < 8) MockResponse().setResponseCode(503) else null }
        val f = tmp.root.resolve("a")
        engine.download(job(f)) { _, _ -> }
        assertArrayEquals(data, f.readBytes())
    }

    @Test fun `hata kodlari dogru siniflanir`() {
        for ((code, want) in mapOf(403 to ErrorKind.FORBIDDEN, 404 to ErrorKind.NOT_FOUND, 429 to ErrorKind.RATE_LIMITED, 410 to ErrorKind.EXPIRED)) {
            serve { _, _ -> MockResponse().setResponseCode(code) }
            assertEquals(want, kind { engine.download(job(tmp.root.resolve("e$code"))) { _, _ -> } })
        }
    }

    @Test fun `medya yerine html gelirse reddeder`() {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setHeader("Content-Type", "text/html").setBody("<html>") }
        assertEquals(ErrorKind.UNSUPPORTED, kind { engine.download(job(tmp.root.resolve("a")).copy(rejectHtml = true)) { _, _ -> } })
    }

    @Test fun `hiz siniri uygulanir`() = runBlocking {
        serve(); limiter.bytesPerSecond = 4L * 1024 * 1024
        val t = System.nanoTime()
        engine.download(job(tmp.root.resolve("a"))) { _, _ -> }
        assertTrue((System.nanoTime() - t) / 1e9 > 1.2)
    }
}
