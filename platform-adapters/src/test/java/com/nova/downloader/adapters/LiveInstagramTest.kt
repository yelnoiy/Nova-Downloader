package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.analyzer.PageSniffer
import com.nova.downloader.core.Section
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Herkese açık gönderilerle canlı deneme; telefondaki tarayıcının yerini Chrome tutar. NOVA_CHROME: chrome.exe yolu, verilmezse atlanır. */
class LiveInstagramTest {
    private val chrome = System.getenv("NOVA_CHROME")
    private fun sniffer() = object : PageSniffer {
        override suspend fun sniff(url: String) = null
        override suspend fun html(url: String, ready: (String) -> Boolean): String? {
            val dir = Files.createTempDirectory("chrome").toFile(); val out = File(dir, "o.html")
            val p = ProcessBuilder(chrome, "--headless=new", "--disable-gpu", "--no-first-run", "--user-data-dir=${dir.path}\\p", "--window-size=412,915", "--virtual-time-budget=15000", "--dump-dom", url).redirectOutput(out).redirectError(File(dir, "hata.txt")).start()
            if (!p.waitFor(40, TimeUnit.SECONDS)) p.destroyForcibly()
            return out.readText().takeIf(ready).also { dir.deleteRecursively() }
        }
    }

    /** JPEG'in kare başlığından genişlik ve yükseklik. */
    private fun jpeg(b: ByteArray): Pair<Int, Int> {
        fun u(i: Int) = b[i].toInt() and 0xff
        var i = 2; assertTrue("JPEG değil", u(0) == 0xff && u(1) == 0xd8)
        while (u(i + 1) !in 0xc0..0xc2) i += 2 + (u(i + 2) shl 8) + u(i + 3)
        return (u(i + 7) shl 8) + u(i + 8) to (u(i + 5) shl 8) + u(i + 6)
    }

    @Test fun `tek fotograf ve coklu gonderi`() = runBlocking {
        assumeTrue(chrome != null)
        // Telefondaki istemci gibi, kimlik verilmeyen isteğe tarayıcı kimliği ekler.
        val phone = "Mozilla/5.0 (Linux; Android 14; Pixel 7 Build/UQ1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        fun client(direct: Boolean) = OkHttpClient.Builder().addNetworkInterceptor { c ->
            val r = c.request()
            c.proceed(if (!direct || r.header("User-Agent")!!.startsWith("okhttp")) r.newBuilder().header("User-Agent", phone).build() else r)
        }.build()
        val gallery = System.getenv("NOVA_GALERI")
        for (direct in listOf(true, false)) {
            val http = client(direct)
            // İlk tur yalnızca doğrudan istekle, ikincisi o yol kapalıyken tarayıcıyla.
            fun reader() = InstagramReader(PageFetcher(http), if (direct) null else sniffer())
            gallery?.let { g ->
                val m = InstagramAdapter(reader(), Section.IMAGE).analyze("https://www.instagram.com/p/$g/")!!
                val sizes = m.images.map { i -> http.newCall(Request.Builder().url(i.url).apply { i.headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use { jpeg(it.body!!.bytes()) } }
                println("INSTA doğrudan=$direct ${m.author} ${m.kind} ${m.images.size} fotoğraf ${m.videos.size} video $sizes")
                assertTrue(m.images.size > 1)
                suspend fun size(u: String) = PageFetcher(http).bytes(u, 5_000_000).size
                println("INSTA önizleme ${m.images.map { i -> size(i.thumbUrl) }} bayt, tam boy ${m.images.map { i -> size(i.url) }} bayt")
                val dir = Files.createTempDirectory("hiz").toFile(); val engine = com.nova.downloader.engine.HttpDownloader(http, com.nova.downloader.engine.SpeedLimiter())
                repeat(4) { n -> val small = n % 2 == 1
                    val t = System.nanoTime()
                    m.images.forEach { i -> engine.download(com.nova.downloader.engine.HttpJob(i.url, i.headers, File(dir, "f$n"), 8, 1, true, small)) { _, _ -> } }
                    println("INSTA indirme ${if (small) "yeni" else "eski"} ${(System.nanoTime() - t) / 1_000_000} ms")
                }
                dir.deleteRecursively()
            }
            val photo = InstagramAdapter(reader(), Section.VIDEO).analyze("https://www.instagram.com/p/BsOGulcndj-/")!!
            val item = photo.images.single()
            http.newCall(Request.Builder().url(item.url).apply { item.headers.forEach { (k, v) -> header(k, v) } }.build()).execute().use { r ->
                val (width, height) = jpeg(r.body!!.bytes())
                println("INSTA doğrudan=$direct ${photo.author} ${photo.title.take(40)} ${width}x$height yazan ${item.width}x${item.height}")
                assertTrue(width >= 500)
            }
            val many = InstagramAdapter(reader(), Section.VIDEO).analyze("https://www.instagram.com/p/BQ0eAlwhDrw/")!!
            println("INSTA doğrudan=$direct ${many.videos.size} video ${many.videos.map { it.qualities[0].label }}")
            assertEquals(3, many.videos.size)
        }
    }
}
