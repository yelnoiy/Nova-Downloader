package com.nova.downloader.engine

import android.net.Uri
import com.nova.downloader.core.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** NOVA_FFMPEG gerçek bir ffmpeg'i gösterirse dönüştürmeler onunla yapılır ve sonuç dosyası ölçülür. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ConverterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val real = System.getenv("NOVA_FFMPEG")

    @Test fun `medya bilgisi okunur`() {
        val f = MediaFacts.parse("  Duration: 01:02:03.50, start: 0.0, bitrate: 1 kb/s\n  Stream #0:0(und): Video: h264 (High) (avc1 / 0x31637661), yuv420p(tv, bt709), 1080x1920 [SAR 1:1 DAR 9:16], 30 fps\n  Stream #0:1: Audio: aac")
        assertEquals(MediaFacts(3723.5, 1080, 1920, true), f)
        assertEquals(MediaFacts(null, null, null, true), MediaFacts.parse("Duration: N/A\nStream #0:0: Audio: mp3\nStream #0:1: Video: mjpeg, 800x800 (attached pic)"))
    }

    @Test fun `boyuta gore cozunurluk secilir`() {
        fun side(mb: Long, sec: Double, w: Int = 1920, h: Int = 1080) = ConvertArgs.shrink(File("a"), File("b"), MediaFacts(sec, w, h, true), mb shl 20).let { a -> Regex("-2,(\\d+)").find(a[a.indexOf("-vf") + 1])!!.groupValues[1].toInt() }
        assertEquals(listOf(1080, 720, 480, 480), listOf(100L, 50, 25, 16).map { side(it, 240.0) }); assertEquals(480, side(200, 60.0, 854, 480))
        assertEquals(ErrorKind.TOO_LONG, assertThrows(NovaException::class.java) { side(16, 7200.0) }.kind)
        assertEquals(2.5, ConvertArgs.seconds("out_time_us=2500000")!!, .0); assertNull(ConvertArgs.seconds("out_time_us=N/A"))
    }

    @Test fun `altyazi bolume gore kirpilir`() {
        val srt = "1\n00:00:01,000 --> 00:00:04,000\nbir\n\n2\n00:00:09,000 --> 00:00:12,500\niki\nsatır\n\n3\n00:00:15,000 --> 00:00:25,000\nüç\n\n4\n00:00:30,000 --> 00:00:31,000\ndört\n"
        assertEquals("1\n00:00:00,000 --> 00:00:02,500\niki\nsatır\n\n2\n00:00:05,000 --> 00:00:10,000\nüç\n", Subtitles.clip(srt, 10, 20))
        assertEquals("WEBVTT\n\n00:00:01.000 --> 00:00:02.000 align:start\nx\n", Subtitles.clip("WEBVTT\n\n01:01.000 --> 01:02.000 align:start\nx", 60, null))
    }

    private fun ff(vararg a: String): String = ProcessBuilder(listOf(real) + a).redirectErrorStream(true).start().let { p -> p.outputStream.close(); p.inputStream.bufferedReader().readText().also { p.waitFor() } }
    private val converter get() = FfmpegConverter(RuntimeEnvironment.getApplication(), object : FfmpegTool { override suspend fun ffmpeg() = FfmpegTool.Binary(real, emptyMap()) })
    private fun sample(sec: Int, size: String, sound: Boolean = true) = tmp.newFile("örnek $size $sound.mp4").also { f ->
        ff(*(listOf("-y", "-f", "lavfi", "-i", "testsrc2=s=$size:r=60:d=$sec") + (if (sound) listOf("-f", "lavfi", "-i", "sine=d=$sec") else emptyList()) + listOf("-c:v", "libx264", "-preset", "ultrafast", "-qp", "18", f.path)).toTypedArray())
    }

    @Test fun `gercek ffmpeg ile mp3 ve kucultme`() = runBlocking {
        Assume.assumeTrue(real != null)
        for (size in listOf("1920x1080", "720x1280")) {
            val src = sample(12, size); val was = src.length(); val seen = mutableListOf<Float>()
            val target = 2L shl 20
            val out = converter.convert(Uri.fromFile(src).toString(), ConvertOptions(target), tmp.newFolder()) { seen += it }
            val f = MediaFacts.parse(ff("-i", out.path)); println("KUCUK $size $was -> ${out.length()} $f ilerleme ${seen.size}")
            assertEquals(12.0, f.seconds!!, .3); assertTrue(f.hasAudio); assertTrue("${out.length()}", out.length() in target / 3..target)
            assertEquals(size == "720x1280", f.height!! > f.width!!); assertTrue(seen.last() > .9f); assertEquals(was, src.length())
            val mp3 = converter.convert(Uri.fromFile(src).toString(), ConvertOptions(), tmp.newFolder()) {}
            MediaFacts.parse(ff("-i", mp3.path)).let { assertEquals("sonuc.mp3", mp3.name); assertNull(it.width); assertEquals(12.0, it.seconds!!, .3) }
        }
        val mute = sample(2, "320x240", false)
        assertEquals(ErrorKind.NO_AUDIO, runCatching { converter.convert(Uri.fromFile(mute).toString(), ConvertOptions(), tmp.newFolder()) {} }.exceptionOrNull().let { (it as NovaException).kind })
        assertTrue(converter.convert(Uri.fromFile(mute).toString(), ConvertOptions(1L shl 20), tmp.newFolder()) {}.length() > 0)
        val bad = tmp.newFile("bozuk.mp4").apply { writeText("x".repeat(5000)) }
        assertEquals(ErrorKind.CONVERT, runCatching { converter.convert(Uri.fromFile(bad).toString(), ConvertOptions(1L shl 20), tmp.newFolder()) {} }.exceptionOrNull().let { (it as NovaException).kind })
        assertEquals(ErrorKind.MISSING, runCatching { converter.convert(Uri.fromFile(File(tmp.root, "yok")).toString(), ConvertOptions(), tmp.newFolder()) {} }.exceptionOrNull().let { (it as NovaException).kind })
    }

    @Test fun `iptal ffmpeg surecini kapatir`() = runBlocking {
        Assume.assumeTrue(real != null)
        val src = sample(12, "1920x1080"); val dir = tmp.newFolder()
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) { converter.convert(Uri.fromFile(src).toString(), ConvertOptions(3L shl 20), dir) { if (it > 0) started.complete(Unit) } }
        withTimeout(20_000) { started.await() }; withTimeout(5000) { job.cancelAndJoin() }
        // Windows açık dosyayı sildirmez; silinebiliyorsa süreç gerçekten kapanmıştır.
        val end = System.currentTimeMillis() + 3000; while (dir.exists() && System.currentTimeMillis() < end) { dir.deleteRecursively(); Thread.sleep(50) }
        assertFalse(dir.exists())
    }

    /** NOVA_KESIT: canlı bir video adresi. Bilgisayardaki yt-dlp ile yalnızca bölümü ve altyazısı iner. */
    @Test fun `canli bolum ve altyazi`() = runBlocking {
        val url = System.getenv("NOVA_KESIT"); Assume.assumeTrue(url != null && real != null)
        val lines = mutableListOf<String>()
        val pc = object : YtDlp {
            override suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String {
                val p = ProcessBuilder(listOf("yt-dlp", "--ffmpeg-location", real) + args.flatMap { (k, v) -> listOfNotNull(k, v) } + url).redirectErrorStream(true).start()
                val out = StringBuilder(); p.inputStream.bufferedReader().forEachLine { out.appendLine(it); lines += it; onLine?.invoke(it) }
                if (p.waitFor() != 0) throw Errors.fromYtDlp(out.toString()); return out.toString()
            }
            override suspend fun version() = "pc"; override suspend fun update() = false
        }
        val none = object : SessionStore { override fun cookieHeader(url: String): String? = null; override fun clear() {} }
        val dir = tmp.newFolder(); val seen = mutableListOf<Triple<Long, Long, Boolean>>()
        val files = YtDlpTask(pc, CookieFile(RuntimeEnvironment.getApplication(), none), InfoCache(tmp.newFolder()) { 0 }).download(url, emptyMap(), YtOptions("bv*[height<=360]+ba/b", wish = "tr", start = 60, end = 80), dir, 4, 3, 0) { a, b, c -> seen += Triple(a, b, c) }
        println("KESIT ${files.map { it.name to it.length() }} ${MediaFacts.parse(ff("-i", files[0].path))} ilerleme $seen"); println(lines.filter { "NOVA" in it || "sub" in it.lowercase() }.take(12).joinToString("\n"))
        println(files.getOrNull(1)?.readText()?.take(300))
        assertEquals(20.0, MediaFacts.parse(ff("-i", files[0].path)).seconds!!, 6.0); assertEquals(2, files.size)
    }
}
