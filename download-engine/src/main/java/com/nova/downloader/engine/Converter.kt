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

/** [edit] doluysa düzenleme ekranındaki seçimler uygulanır. Değilse [targetBytes] boşken dosya MP3'e çevrilir, doluyken video en çok bu boyuta küçültülür. */
data class ConvertOptions(val targetBytes: Long? = null, val edit: EditOptions? = null) {
    fun toJson(): String = JSONObject().putOpt("target", targetBytes).putOpt("edit", edit?.json()).toString()
    companion object { fun fromJson(s: String) = JSONObject(s).let { o -> ConvertOptions(o.optLong("target").takeIf { it > 0 }, o.optJSONObject("edit")?.let(EditOptions::from)) } }
}

interface Converter {
    /** Telefondaki dosyadan [dir] içinde yeni bir dosya üretir; kaynağa dokunmaz. */
    suspend fun convert(source: String, o: ConvertOptions, dir: File, onProgress: (Float) -> Unit): File
    /** İnmiş [file] dosyasının içine kapak, ad ve altyazı koyar. Olmazsa dosya olduğu gibi kalır. true: altyazılar içine girdi. */
    suspend fun embed(file: File, ext: String, e: Embed): Boolean = false
}

/** Çalıştırılabilir FFmpeg ve ihtiyaç duyduğu ortam. */
interface FfmpegTool {
    data class Binary(val path: String, val env: Map<String, String>)
    suspend fun ffmpeg(): Binary
}

data class MediaFacts(val seconds: Double?, val width: Int?, val height: Int?, val hasAudio: Boolean, /** Yan kaydedilmiş; oynatılırken eni ile boyu yer değiştirir. */ val turned: Boolean = false) {
    companion object {
        private val DURATION = Regex("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)")
        private val SIZE = Regex("[ ,](\\d{2,5})x(\\d{2,5})[ ,]")
        private val ROTATION = Regex("rotation of (-?\\d+(?:\\.\\d+)?) degrees")
        /** "ffmpeg -i" çıktısından okunur. Müzik kapağı da video akışı gibi görünür; sayılmaz. */
        fun parse(out: String): MediaFacts {
            val streams = out.lines().filter { "Stream #" in it }
            val size = streams.firstOrNull { "Video:" in it && "attached pic" !in it }?.let { SIZE.find("$it ") }?.groupValues
            return MediaFacts(DURATION.find(out)?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toDouble() }?.takeIf { it > 0 }, size?.get(1)?.toInt(), size?.get(2)?.toInt(), streams.any { "Audio:" in it },
                ROTATION.find(out)?.groupValues?.get(1)?.toDoubleOrNull()?.let { Math.round(Math.abs(it)) % 180 == 90L } ?: false)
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
        o.edit?.let { return edit(bin, it, dir, onProgress) }
        val input = File(dir, "kaynak")
        withContext(Dispatchers.IO) { dir.deleteRecursively(); dir.mkdirs(); copy(Uri.parse(source), input, o.targetBytes ?: 0) }
        val facts = MediaFacts.parse(run(bin, listOf("-hide_banner", "-nostdin", "-i", input.path)) {}.second)
        if (o.targetBytes == null && !facts.hasAudio) throw NovaException(ErrorKind.NO_AUDIO)
        val out = File(dir, if (o.targetBytes == null) "sonuc.mp3" else "sonuc.mp4")
        val args = if (o.targetBytes == null) ConvertArgs.mp3(input, out) else ConvertArgs.shrink(input, out, facts, o.targetBytes)
        val (code, log) = run(bin, args) { l -> ConvertArgs.seconds(l)?.let { s -> facts.seconds?.let { onProgress((s / it).toFloat().coerceIn(0f, 1f)) } } }
        if (code != 0 || out.length() == 0L) throw failure(log)
        input.delete()
        return out
    }

    override suspend fun embed(file: File, ext: String, e: Embed): Boolean {
        if (e.empty || !EmbedArgs.supports(ext)) return false
        // Yeni kap ve ardından kitaplığa kopya için yer yoksa süs yapılmaz; indirme yine de tamamlanır.
        if (withContext(Dispatchers.IO) { file.parentFile!!.usableSpace } < file.length() * 2 + (32L shl 20)) return false
        val out = File(file.parentFile, "gomulu.${EmbedArgs.output(ext)}")
        try {
            val bin = tool.ffmpeg()
            val log = run(bin, listOf("-hide_banner", "-nostdin", "-i", file.path)) {}.second
            // Altyazı bozuksa kapak ve ad yine de yazılır.
            for (t in listOf(e, e.copy(subtitles = emptyList())).distinct()) {
                if (t.empty) break
                val (code, _) = run(bin, EmbedArgs.build(file, ext, t, log, out)) {}
                if (code == 0 && out.length() > file.length() / 10 * 9) {
                    withContext(Dispatchers.IO) { java.nio.file.Files.move(out.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                    return t.subtitles.isNotEmpty() && EmbedArgs.subtitlesFit(ext)
                }
            }
        } catch (_: IOException) { /* NovaException da buradadır: süs için indirme bozulmaz. */ } finally { out.delete() }
        return false
    }

    private fun failure(log: String) = NovaException(if ("No space left" in log) ErrorKind.STORAGE_FULL else ErrorKind.CONVERT, log.trim().lines().lastOrNull())

    private suspend fun facts(bin: FfmpegTool.Binary, f: File) = MediaFacts.parse(run(bin, listOf("-hide_banner", "-nostdin", "-i", f.path)) {}.second)

    /** Düzenleme ekranından gelen iş. Görüntüye dokunulmuyorsa önce yeniden işlemeden kopyalamak denenir; bu saniyeler sürer ve kaliteyi korur. */
    private suspend fun edit(bin: FfmpegTool.Binary, o: EditOptions, dir: File, onProgress: (Float) -> Unit): File {
        if (o.pieces.isEmpty()) throw NovaException(ErrorKind.CONVERT)
        val type = o.output; val out = File(dir, "sonuc.${type.ext}")
        withContext(Dispatchers.IO) { dir.deleteRecursively(); dir.mkdirs() }
        // Aynı dosyanın kısımları tek kopyayı paylaşır.
        val files = LinkedHashMap<String, File>()
        for (uri in o.pieces.map { it.uri }.distinct()) File(dir, "kaynak${files.size}").let { f -> withContext(Dispatchers.IO) { copy(Uri.parse(uri), f, 0, if (type.video) 2 else 10) }; files[uri] = f }
        val known = files.mapValues { facts(bin, it.value) }
        val inputs = o.pieces.map { p ->
            val f = known.getValue(p.uri); val end = f.seconds?.let { s -> p.end?.div(1000.0)?.coerceAtMost(s) ?: s } ?: p.end?.div(1000.0) ?: throw NovaException(ErrorKind.CONVERT)
            // Son karenin süresi dosyanınkinden az önce başlar.
            val start = (p.start / 1000.0).let { if (type == EditOutput.JPG) it.coerceAtMost(end - .1).coerceAtLeast(.0) else it }
            if (end <= start) throw NovaException(ErrorKind.CONVERT)
            EditInput(files.getValue(p.uri), f, start, end - start, p.end != null)
        }

        /** Komutu çalıştırır; [from]-[to] bu adımın bütün iş içindeki payıdır. */
        suspend fun step(args: List<String>, seconds: Double, from: Float = 0f, to: Float = 1f): Pair<Int, String> =
            run(bin, listOf("-hide_banner", "-nostdin", "-y", "-progress", "pipe:1", "-nostats") + args) { l -> ConvertArgs.seconds(l)?.let { s -> onProgress(from + (to - from) * (s / seconds).toFloat().coerceIn(0f, 1f)) } }
        suspend fun need(args: List<String>, seconds: Double, from: Float = 0f, to: Float = 1f) { val (code, log) = step(args, seconds, from, to); if (code != 0) throw failure(log) }

        if (type == EditOutput.JPG) { need(EditArgs.frame(inputs[0], o, out), 1.0); if (out.length() == 0L) throw NovaException(ErrorKind.CONVERT); return out }

        val raw = inputs.sumOf { it.length }; val seconds = raw * 100 / o.speed
        if (o.reverse && raw > EditArgs.REVERSE_MAX) throw NovaException(ErrorKind.REVERSE_LONG)
        val picture = !type.audio
        val sound = type != EditOutput.GIF && o.volume > 0 && inputs.any { it.facts.hasAudio }
        val music = o.music?.takeIf { type != EditOutput.GIF }?.let { m -> File(dir, "muzik").also { f -> withContext(Dispatchers.IO) { copy(Uri.parse(m.uri), f, 0) }; if (!facts(bin, f).hasAudio) throw NovaException(ErrorKind.NO_AUDIO) } }
        if (type.audio && !sound && music == null) throw NovaException(ErrorKind.NO_AUDIO)
        // Tersten oynayan videoda altyazının zamanı anlamını yitirir.
        val subtitle = o.subtitle?.takeIf { type.video && !o.reverse }?.let { s -> withContext(Dispatchers.IO) { subtitle(s, o, dir) } }
        val soft = subtitle?.takeIf { !o.burn }
        val burn = subtitle?.takeIf { o.burn }?.let { it to withContext(Dispatchers.IO) { fonts(dir) } }

        fun softMap(index: Int) = if (soft == null) emptyList() else listOf("-map", "$index:s:0", "-c:s", EditArgs.subtitleCodec(type), "-disposition:s:0", "default")

        val one = inputs[0]; val untouched = o.pieces.size == 1 && (o.pieces[0].whole || o.quick)
        if (type.video && o.samePicture && untouched && one.facts.width != null) {
            val head = EditArgs.inputs(inputs) + (if (music != null) listOf("-stream_loop", "-1", "-i", music.path) else emptyList()) + (soft?.let { listOf("-i", it.path) } ?: emptyList())
            val at = if (music != null) 2 else 1
            val filters = listOfNotNull(if (sound && !o.sameSound) EditArgs.graph(inputs, o, picture = false, sound = true) else null, if (music != null) EditArgs.music(1, o.musicVolume, seconds, sound) else null)
            val audio = when { filters.isNotEmpty() -> listOf("-map", if (music != null) "[son]" else "[a]") + EditArgs.audioCodec(type); sound -> listOf("-map", "0:a", "-c:a", "copy"); else -> emptyList() }
            val base = head + (if (filters.isEmpty()) emptyList() else listOf("-filter_complex", filters.joinToString(";"))) + listOf("-map", "0:v:0", "-c:v", "copy") + audio
            val tail = listOf("-dn", "-avoid_negative_ts", "make_zero") + EditArgs.container(type) + out.path
            // Dosyanın kendi altyazıları yeni biçime sığıyorsa korunur.
            val tries = if (soft != null) listOf(softMap(at)) else if (o.pieces[0].whole) listOf(listOf("-map", "0:s?", "-c:s", EditArgs.subtitleCodec(type)), emptyList()) else listOf(emptyList())
            for (t in tries) { val (code, log) = step(base + t + tail, seconds); if (code == 0 && out.length() > 0) return out; out.delete(); if ("No space left" in log) throw failure(log) }
        }
        if (type == EditOutput.M4A && o.sameSound) {
            val (code, _) = step(EditArgs.inputs(inputs) + listOf("-map", "0:a:0", "-vn", "-c:a", "copy") + EditArgs.container(type) + out.path, seconds)
            if (code == 0 && out.length() > 0) return out
            out.delete()
        }

        // Bundan sonrası "[v]" ve "[a]" üretir: ya doğrudan kaynaklardan ya da tersine çevrilmiş ara dosyalardan.
        val turned = o.reverse && picture; val begin = if (turned) .7f else 0f
        val head: List<String>; val graph: String; val count: Int
        if (turned) {
            backwards(inputs, o, sound, dir, seconds, { a, s, x, y -> need(a, s, x, y) })
            head = listOf("-f", "concat", "-safe", "0", "-i", File(dir, "liste.txt").path) + if (sound) listOf("-i", File(dir, "ses.wav").path) else emptyList()
            graph = "[0:v:0]format=yuv420p[v]" + if (sound) ";[1:a:0]areverse[a]" else ""
            count = if (sound) 2 else 1
        } else { head = EditArgs.inputs(inputs); graph = EditArgs.graph(inputs, o, picture, sound, burn); count = inputs.size }

        if (type == EditOutput.GIF) {
            val palette = File(dir, "palet.png"); val half = (begin + 1) / 2
            need(head + listOf("-filter_complex", "$graph;${EditArgs.GIF},palettegen=stats_mode=diff[p]", "-map", "[p]", "-frames:v", "1", "-update", "1", palette.path), seconds, begin, half)
            need(head + listOf("-i", palette.path, "-filter_complex", "$graph;${EditArgs.GIF}[x];[x][$count:v]paletteuse=dither=bayer:bayer_scale=4[g]", "-map", "[g]", "-loop", "0", out.path), seconds, half, 1f)
        } else {
            val extra = (if (music != null) listOf("-stream_loop", "-1", "-i", music.path) else emptyList()) + (soft?.let { listOf("-i", it.path) } ?: emptyList())
            val filters = listOfNotNull(graph.takeIf { picture || sound }, if (music != null) EditArgs.music(count, o.musicVolume, seconds, sound) else null).joinToString(";")
            need(head + extra + listOf("-filter_complex", filters) + (if (picture) listOf("-map", "[v]") + EditArgs.videoCodec(type) else emptyList()) +
                (if (music != null) listOf("-map", "[son]") + EditArgs.audioCodec(type) else if (sound) listOf("-map", "[a]") + EditArgs.audioCodec(type) else emptyList()) +
                softMap(count + if (music != null) 1 else 0) + EditArgs.container(type) + out.path, seconds, begin, 1f)
        }
        if (out.length() == 0L) throw NovaException(ErrorKind.CONVERT)
        return out
    }

    /**
     * Görüntüyü tersine çevirir. FFmpeg'in "reverse" süzgeci bütün kareleri bellekte tuttuğu için video birer saniyelik dosyalara bölünür,
     * her biri ayrı çevrilir ve "liste.txt" ile sondan başa dizilir. Ses "ses.wav" olarak düz bırakılır; çok daha az yer tutar ve sonradan tek seferde çevrilir.
     */
    private suspend fun backwards(inputs: List<EditInput>, o: EditOptions, sound: Boolean, dir: File, seconds: Double, need: suspend (List<String>, Double, Float, Float) -> Unit) {
        val fast = listOf("-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-bf", "0")
        need(EditArgs.inputs(inputs) + listOf("-filter_complex", EditArgs.graph(inputs, o, true, sound), "-map", "[v]") + fast +
            listOf("-g", "30", "-force_key_frames", "expr:gte(t,n_forced*1)", "-f", "segment", "-segment_time", "1", "-segment_format", "matroska", "-reset_timestamps", "1", File(dir, "duz%05d.mkv").path) +
            (if (sound) listOf("-map", "[a]", "-c:a", "pcm_s16le", File(dir, "ses.wav").path) else emptyList()), seconds, 0f, .4f)
        val parts = withContext(Dispatchers.IO) { dir.listFiles().orEmpty().filter { it.name.startsWith("duz") && it.length() > 0 }.sortedBy { it.name } }
        if (parts.isEmpty()) throw NovaException(ErrorKind.CONVERT)
        val done = parts.mapIndexed { i, p ->
            val to = File(dir, p.name.replace("duz", "ters")); val step = .3f / parts.size
            need(listOf("-i", p.path, "-vf", "reverse", "-an") + fast + to.path, 1.0, .4f + step * i, .4f + step * (i + 1))
            p.delete(); to
        }
        withContext(Dispatchers.IO) { File(dir, "liste.txt").writeText(done.reversed().joinToString("\n") { "file '${it.name}'" }) }
    }

    /** Altyazıyı ilk kısmın süresine ve hıza göre yeniden zamanlar. Eski Türkçe dosyalar UTF-8 değildir. */
    private suspend fun subtitle(s: Extra, o: EditOptions, dir: File): File {
        val source = File(dir, "altyazi"); copy(Uri.parse(s.uri), source, 0)
        if (source.length() > 8L shl 20) throw NovaException(ErrorKind.SUBTITLE)
        val text = Subtitles.decode(source.readBytes())
        if (!Subtitles.valid(text)) throw NovaException(ErrorKind.SUBTITLE)
        val p = o.pieces[0]
        return File(dir, if (text.startsWith("WEBVTT")) "altyazi.vtt" else "altyazi.srt").apply { writeText(Subtitles.retime(text, p.start, p.end, o.speed / 100.0)) }
    }

    /** libass bütün sistem yazı tiplerini belleğe almasın diye yalnızca biri verilir. */
    private fun fonts(dir: File) = File(dir, "yazi").apply {
        mkdirs()
        listOf("Roboto-Regular.ttf", "DroidSans.ttf", "NotoSans-Regular.ttf").map { File("/system/fonts", it) }.firstOrNull { it.canRead() }?.copyTo(File(this, "yazi.ttf"), true)
    }

    /** FFmpeg "content:" adreslerini açamaz; dosya önce uygulamanın kendi alanına kopyalanır. */
    private suspend fun copy(from: Uri, to: File, extra: Long, share: Int = 10) {
        try {
            val size = context.contentResolver.openAssetFileDescriptor(from, "r")?.use { it.length } ?: throw NovaException(ErrorKind.MISSING)
            // Kopya, sonuç ve sonucun kitaplığa taşınması için yer.
            if (to.parentFile!!.usableSpace < size + maxOf(extra, size / share) * 2) throw NovaException(ErrorKind.STORAGE_FULL)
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
