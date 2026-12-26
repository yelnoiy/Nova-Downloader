package com.nova.downloader.engine

import android.content.Context
import android.net.Uri
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import kotlin.concurrent.thread

/** [targetBytes] boşsa dosya MP3'e çevrilir, doluysa video en çok bu boyuta küçültülür. */
data class ConvertOptions(val targetBytes: Long? = null) {
    fun toJson(): String = JSONObject().putOpt("target", targetBytes).toString()
    companion object { fun fromJson(s: String) = ConvertOptions(JSONObject(s).optLong("target").takeIf { it > 0 }) }
}

interface Converter {
    /** Telefondaki dosyadan [dir] içinde yeni bir dosya üretir; kaynağa dokunmaz. */
    suspend fun convert(source: String, o: ConvertOptions, dir: File, onProgress: (Float) -> Unit): File
}

/** Çalıştırılabilir FFmpeg ve ihtiyaç duyduğu ortam. */
interface FfmpegTool {
    data class Binary(val path: String, val env: Map<String, String>)
    suspend fun ffmpeg(): Binary
}

data class MediaFacts(val seconds: Double?, val width: Int?, val height: Int?, val hasAudio: Boolean) {
    companion object {
        private val DURATION = Regex("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)")
        private val SIZE = Regex("[ ,](\\d{2,5})x(\\d{2,5})[ ,]")
        /** "ffmpeg -i" çıktısından okunur. Müzik kapağı da video akışı gibi görünür; sayılmaz. */
        fun parse(out: String): MediaFacts {
            val streams = out.lines().filter { "Stream #" in it }
            val size = streams.firstOrNull { "Video:" in it && "attached pic" !in it }?.let { SIZE.find("$it ") }?.groupValues
            return MediaFacts(DURATION.find(out)?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toDouble() }?.takeIf { it > 0 }, size?.get(1)?.toInt(), size?.get(2)?.toInt(), streams.any { "Audio:" in it })
        }
    }
}

object ConvertArgs {
    private val common = listOf("-hide_banner", "-nostdin", "-y")
    private val report = listOf("-progress", "pipe:1", "-nostats")

    fun mp3(from: File, to: File) = common + listOf("-i", from.path, "-map", "0:a:0", "-vn", "-c:a", "libmp3lame", "-q:a", "2") + report + to.path

    /** Boyutu tutturacak bit hızını ve o hızda düzgün görünecek en büyük çözünürlüğü seçer. */
    fun shrink(from: File, to: File, f: MediaFacts, target: Long): List<String> {
        val seconds = f.seconds ?: throw NovaException(ErrorKind.CONVERT)
        if (f.width == null || f.height == null) throw NovaException(ErrorKind.CONVERT)
        val total = (target * 8 * .94 / seconds).toLong()
        val audio = if (!f.hasAudio) 0L else if (total > 700_000) 128_000L else if (total > 250_000) 64_000L else 40_000L
        val video = (total - audio).coerceAtMost(12_000_000)
        if (video < 60_000) throw NovaException(ErrorKind.TOO_LONG)
        val side = minOf(when { video >= 2_400_000 -> 1080; video >= 1_000_000 -> 720; video >= 450_000 -> 480; video >= 200_000 -> 360; else -> 240 }, minOf(f.width, f.height)) / 2 * 2
        // Kısa kenar sabitlenir; dikey video dikey kalır. x264 çift sayılı kenar ister.
        val scale = "scale='if(gt(iw,ih),-2,$side)':'if(gt(iw,ih),$side,-2)',format=yuv420p"
        return common + listOf("-i", from.path, "-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn", "-vf", scale, "-fpsmax", "30", "-c:v", "libx264", "-preset", "veryfast",
            "-b:v", "$video", "-maxrate", "${video * 3 / 2}", "-bufsize", "${video * 3}") + (if (f.hasAudio) listOf("-c:a", "aac", "-b:a", "$audio", "-ac", "2") else emptyList()) + listOf("-movflags", "+faststart") + report + to.path
    }

    /** "-progress" satırından geçen süre. */
    fun seconds(line: String): Double? = line.takeIf { it.startsWith("out_time_us=") }?.substringAfter('=')?.trim()?.toLongOrNull()?.div(1_000_000.0)
}

class FfmpegConverter @Inject constructor(@ApplicationContext private val context: Context, private val tool: FfmpegTool) : Converter {
    override suspend fun convert(source: String, o: ConvertOptions, dir: File, onProgress: (Float) -> Unit): File {
        val bin = tool.ffmpeg()
        val input = File(dir, "kaynak")
        withContext(Dispatchers.IO) { dir.deleteRecursively(); dir.mkdirs(); copy(Uri.parse(source), input, o.targetBytes ?: 0) }
        val facts = MediaFacts.parse(run(bin, listOf("-hide_banner", "-nostdin", "-i", input.path)) {}.second)
        if (o.targetBytes == null && !facts.hasAudio) throw NovaException(ErrorKind.NO_AUDIO)
        val out = File(dir, if (o.targetBytes == null) "sonuc.mp3" else "sonuc.mp4")
        val args = if (o.targetBytes == null) ConvertArgs.mp3(input, out) else ConvertArgs.shrink(input, out, facts, o.targetBytes)
        val (code, log) = run(bin, args) { l -> ConvertArgs.seconds(l)?.let { s -> facts.seconds?.let { onProgress((s / it).toFloat().coerceIn(0f, 1f)) } } }
        if (code != 0 || out.length() == 0L) throw NovaException(if ("No space left" in log) ErrorKind.STORAGE_FULL else ErrorKind.CONVERT, log.trim().lines().lastOrNull())
        input.delete()
        return out
    }

    /** FFmpeg "content:" adreslerini açamaz; dosya önce uygulamanın kendi alanına kopyalanır. */
    private suspend fun copy(from: Uri, to: File, extra: Long) {
        try {
            val size = context.contentResolver.openAssetFileDescriptor(from, "r")?.use { it.length } ?: throw NovaException(ErrorKind.MISSING)
            // Kopya, sonuç ve sonucun kitaplığa taşınması için yer.
            if (to.parentFile!!.usableSpace < size + maxOf(extra, size / 10) * 2) throw NovaException(ErrorKind.STORAGE_FULL)
            (context.contentResolver.openInputStream(from) ?: throw NovaException(ErrorKind.MISSING)).use { i ->
                to.outputStream().use { o -> val b = ByteArray(256 * 1024); while (true) { val n = i.read(b); if (n < 0) break; currentCoroutineContext().ensureActive(); o.write(b, 0, n) } }
            }
        } catch (e: FileNotFoundException) { throw NovaException(ErrorKind.MISSING, cause = e) } catch (e: SecurityException) { throw NovaException(ErrorKind.MISSING, cause = e) }
    }

    /** Coroutine iptal edilirse süreç kapatılır. */
    private suspend fun run(bin: FfmpegTool.Binary, args: List<String>, onLine: (String) -> Unit): Pair<Int, String> = runInterruptible(Dispatchers.IO) {
        val p = try { ProcessBuilder(listOf(bin.path) + args).redirectErrorStream(true).apply { environment().putAll(bin.env) }.start() } catch (e: IOException) { throw NovaException(ErrorKind.CONVERT, e.message, cause = e) }
        try {
            val tail = ArrayDeque<String>()
            val reader = thread(isDaemon = true) {
                try { p.inputStream.bufferedReader().forEachLine { l -> onLine(l); synchronized(tail) { tail.addLast(l); if (tail.size > 120) tail.removeFirst() } } } catch (_: IOException) { /* Süreç kapatıldı. */ }
            }
            val code = p.waitFor(); reader.join()
            code to synchronized(tail) { tail.joinToString("\n") }
        } finally { p.destroyForcibly() }
    }
}
