package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.analyzer.UniversalAnalyzer
import com.nova.downloader.core.MediaKind
import com.nova.downloader.engine.HttpDownloader
import com.nova.downloader.engine.HttpJob
import com.nova.downloader.engine.SpeedLimiter
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Kamu malı filmlerle canlı deneme. Yalnızca NOVA_ARCHIVE=1 verilince çalışır. */
class LiveArchiveTest {
    private val client = OkHttpClient()
    private fun live() = assumeTrue(System.getenv("NOVA_ARCHIVE") == "1")

    @Test fun `uzun film kaliteleri ve genel yontem`() = runBlocking {
        live()
        val url = "https://archive.org/details/Night.Of.The.Living.Dead_1080p"
        val m = UniversalAnalyzer(PageFetcher(client), setOf(ArchiveAdapter(PageFetcher(client)))).analyze(url)
        for (s in m.videos) println("KAYNAK ${s.label}: " + s.qualities.joinToString { "${it.label} ${it.sizeBytes!! / 1_000_000}MB ${it.directUrl!!.substringAfterLast('/')}" })
        assertEquals(MediaKind.MOVIE, m.kind); assertEquals(1080, m.videos[0].qualities[0].height)
        val g = UniversalAnalyzer(PageFetcher(client), emptySet()).analyze(url)
        for (s in g.videos) println("GENEL ${s.label}: " + s.qualities.joinToString { it.label })
        assertTrue(g.videos.any { v -> v.qualities.any { it.height == 1080 } })
    }

    @Test fun `deviantart herkese acik eser`() = runBlocking {
        assumeTrue(System.getenv("NOVA_DEVIANT") == "1")
        val agent = OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36").build()) }.build()
        val i = DeviantArtAdapter(PageFetcher(agent)).analyze("https://www.deviantart.com/maxharven/art/Green-Plain-Beneath-a-Giant-Blue-Planet-Anime-Landscape-Painting-1418935231")!!.images[0]
        val p = PageFetcher(agent).open(i.url)
        println("DEVIANT ${i.width}x${i.height} ${p.mime} ${p.size} bayt ${i.url.substringBefore("?")}")
        assertTrue(p.mime.startsWith("image/")); assertTrue(i.width!! >= 1000)
    }

    @Test fun `kisa film gercekten iner`() = runBlocking {
        live()
        val m = ArchiveAdapter(PageFetcher(client)).analyze("https://archive.org/details/DogCart1947")!!
        val q = m.videos[0].qualities[0]
        val out = File(Files.createTempDirectory("nova").toFile(), "film.mp4")
        try {
            val t = System.nanoTime()
            HttpDownloader(client, SpeedLimiter()).download(HttpJob(q.directUrl!!, emptyMap(), out, 6, 3, true)) { _, _ -> }
            println("INDI ${m.title} ${q.label} ${out.length()} bayt ${(System.nanoTime() - t) / 1_000_000} ms")
            assertEquals(q.sizeBytes, out.length()); assertEquals("ftyp", String(out.inputStream().use { it.readNBytes(8) }, 4, 4, Charsets.US_ASCII))
        } finally { out.parentFile!!.deleteRecursively() }
    }
}
