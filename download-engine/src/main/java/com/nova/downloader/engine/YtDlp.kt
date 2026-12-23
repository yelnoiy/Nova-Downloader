package com.nova.downloader.engine

import android.content.Context
import com.nova.downloader.core.AudioFormat
import com.nova.downloader.core.Container
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.SessionStore
import com.nova.downloader.core.SubtitleFormat
import com.nova.downloader.core.Urls
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** yt-dlp sürecini çalıştıran katman; testlerde yerine sahtesi konabilir. */
interface YtDlp {
    /** Standart çıktıyı döndürür. Coroutine iptal edilirse süreç sonlandırılır. */
    suspend fun run(url: String, args: List<Pair<String, String?>>, onLine: ((String) -> Unit)? = null): String
    suspend fun version(): String?
    /** true: yeni sürüm kuruldu. */
    suspend fun update(): Boolean
}

@Singleton
class AndroidYtDlp @Inject constructor(@ApplicationContext private val context: Context) : YtDlp {
    private val init = Mutex()
    private var ready = false

    private suspend fun ensureReady() = init.withLock {
        if (ready) return@withLock
        withContext(Dispatchers.IO) {
            try {
                YoutubeDL.init(context)
                FFmpeg.init(context)
            } catch (e: YoutubeDLException) {
                throw NovaException(ErrorKind.UNKNOWN, "Medya altyapısı başlatılamadı: ${e.message}", cause = e)
            }
        }
        ready = true
    }

    override suspend fun run(url: String, args: List<Pair<String, String?>>, onLine: ((String) -> Unit)?): String {
        if (!Urls.isValid(url)) throw NovaException(ErrorKind.INVALID_URL)
        ensureReady()
        val request = YoutubeDLRequest(url)
        args.forEach { (k, v) -> if (v == null) request.addOption(k) else request.addOption(k, v) }
        val id = UUID.randomUUID().toString()
        try {
            return runInterruptible(Dispatchers.IO) {
                YoutubeDL.execute(request, id, false, onLine?.let { f -> { _: Float, _: Long, line: String -> f(line) } }).out
            }
        } catch (e: YoutubeDLException) {
            currentCoroutineContext().ensureActive()
            throw Errors.fromYtDlp(e.message.orEmpty())
        } catch (e: YoutubeDL.CanceledException) {
            currentCoroutineContext().ensureActive()
            throw NovaException(ErrorKind.UNKNOWN, "İşlem durduruldu", cause = e)
        } finally {
            YoutubeDL.destroyProcessById(id)
        }
    }

    override suspend fun version(): String? { ensureReady(); return YoutubeDL.versionName(context) ?: YoutubeDL.version(context) }

    override suspend fun update(): Boolean {
        ensureReady()
        return withContext(Dispatchers.IO) {
            try { YoutubeDL.updateYoutubeDL(context) == YoutubeDL.UpdateStatus.DONE }
            catch (e: YoutubeDLException) { throw NovaException(ErrorKind.NETWORK, "Medya altyapısı güncellenemedi.", cause = e) }
        }
    }
}

/** yt-dlp ile inecek bir indirmenin kullanıcı seçimleri; veritabanında JSON olarak durur. */
data class YtOptions(
    val selector: String? = null,
    val container: Container = Container.MP4,
    val audio: AudioFormat? = null,
    val subtitles: List<String> = emptyList(),
    val autoSubtitles: Boolean = false,
    val subtitleFormat: SubtitleFormat = SubtitleFormat.SRT,
    val playlistItem: Int? = null,
    val sizeHint: Long = -1
) {
    fun toJson(): String = JSONObject()
        .put("selector", selector ?: JSONObject.NULL).put("container", container.name).put("audio", audio?.name ?: JSONObject.NULL)
        .put("subs", JSONArray(subtitles)).put("autoSubs", autoSubtitles).put("subFormat", subtitleFormat.name)
        .put("item", playlistItem ?: JSONObject.NULL).put("size", sizeHint).toString()

    companion object {
        fun fromJson(s: String): YtOptions = JSONObject(s).let { o ->
            YtOptions(
                selector = if (o.isNull("selector")) null else o.getString("selector"),
                container = Container.valueOf(o.optString("container", "MP4")),
                audio = if (o.isNull("audio")) null else AudioFormat.valueOf(o.getString("audio")),
                subtitles = o.optJSONArray("subs")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(),
                autoSubtitles = o.optBoolean("autoSubs"),
                subtitleFormat = SubtitleFormat.valueOf(o.optString("subFormat", "SRT")),
                playlistItem = if (o.isNull("item")) null else o.getInt("item"),
                sizeHint = o.optLong("size", -1)
            )
        }
    }
}

/** yt-dlp'nin ilerleme satırlarını toplam ilerlemeye çevirir. Görüntü ve ses ayrı dosya olarak indiğinden toplamları biriktirir. */
class YtProgress(private val sizeHint: Long) {
    private var file = ""
    private var base = 0L
    private var current = 0L
    var done = 0L; private set
    var total = -1L; private set
    var processing = false; private set

    fun accept(line: String): Boolean {
        val t = line.trim()
        if (!t.startsWith(PREFIX)) {
            if (t.startsWith("[Merger]") || t.startsWith("[ExtractAudio]") || t.startsWith("[VideoRemuxer]")) { processing = true; return true }
            return false
        }
        val p = t.removePrefix(PREFIX).split('|')
        if (p.size < 3) return false
        val got = p[1].toDoubleOrNull()?.toLong() ?: return false
        if (p[0] != file) { base += current; file = p[0] }
        current = got
        processing = false
        done = base + got
        val fileTotal = p[2].toDoubleOrNull()?.toLong() ?: -1
        total = maxOf(if (fileTotal > 0) base + fileTotal else -1, sizeHint.takeIf { it >= done } ?: -1)
        return true
    }

    companion object {
        const val PREFIX = "NOVA|"
        const val TEMPLATE = "download:NOVA|%(info.format_id)s|%(progress.downloaded_bytes)s|%(progress.total_bytes,progress.total_bytes_estimate)s"
    }
}

@Singleton
class YtDlpTask @Inject constructor(private val yt: YtDlp, private val cookies: CookieFile) {
    suspend fun download(
        url: String, headers: Map<String, String>, opt: YtOptions, dir: File,
        connections: Int, retries: Int, speedLimit: Long, onProgress: (Long, Long, Boolean) -> Unit
    ): List<File> {
        dir.mkdirs()
        val progress = YtProgress(opt.sizeHint)
        cookies.use(url) { cookieFile ->
            yt.run(url, args(headers, opt, dir, connections, retries, speedLimit, cookieFile)) { line ->
                if (progress.accept(line)) onProgress(progress.done, progress.total, progress.processing)
            }
        }
        val files = dir.listFiles().orEmpty().filter { it.isFile && it.length() > 0 && FileTypes.extOf(it.name).let { e -> e !in setOf("part", "ytdl", "temp", "") } }
        val media = files.filter { FileTypes.extOf(it.name) in FileTypes.video + FileTypes.audio }.maxByOrNull { it.length() }
            ?: throw NovaException(ErrorKind.UNSUPPORTED, "İndirme bitti ama medya dosyası oluşmadı.")
        return listOf(media) + files.filter { FileTypes.extOf(it.name) in setOf("srt", "vtt") }
    }

    companion object {
        fun args(
            headers: Map<String, String>, opt: YtOptions, dir: File, connections: Int, retries: Int, speedLimit: Long, cookieFile: File?
        ): List<Pair<String, String?>> = buildList {
            add("--newline" to null); add("--progress" to null); add("--no-mtime" to null); add("--continue" to null)
            add("--progress-template" to YtProgress.TEMPLATE)
            add("-o" to File(dir, "media.%(ext)s").path)
            add("-N" to connections.coerceIn(1, 16).toString())
            add("--retries" to retries.toString()); add("--fragment-retries" to retries.toString())
            if (opt.playlistItem != null) add("--playlist-items" to opt.playlistItem.toString()) else { add("--no-playlist" to null); add("--playlist-items" to "1") }
            if (speedLimit > 0) add("--limit-rate" to speedLimit.toString())
            headers.forEach { (k, v) -> add("--add-headers" to "$k:$v") }
            cookieFile?.let { add("--cookies" to it.path) }
            if (opt.audio != null) {
                add("-f" to "ba/b"); add("-x" to null); add("--audio-format" to opt.audio.ext); add("--audio-quality" to "0")
            } else {
                add("-f" to (opt.selector ?: "bv*+ba/b"))
                add("--merge-output-format" to opt.container.ext); add("--remux-video" to opt.container.ext)
                if (opt.subtitles.isNotEmpty()) {
                    add("--write-subs" to null)
                    if (opt.autoSubtitles) add("--write-auto-subs" to null)
                    add("--sub-langs" to opt.subtitles.joinToString(",")); add("--convert-subs" to opt.subtitleFormat.ext)
                }
            }
        }
    }
}

/** Tarayıcıdaki oturumu yalnızca tek komut boyunca, uygulamaya özel geçici dosyada yt-dlp'ye verir. */
@Singleton
class CookieFile @Inject constructor(@ApplicationContext private val context: Context, private val sessions: SessionStore) {
    suspend fun <T> use(url: String, block: suspend (File?) -> T): T {
        val header = sessions.cookieHeader(url)?.takeIf { it.isNotBlank() } ?: return block(null)
        val file = File.createTempFile("oturum", ".txt", context.cacheDir)
        try {
            file.writeText(netscape(Urls.host(url), header))
            return block(file)
        } finally {
            file.delete()
        }
    }

    companion object {
        fun netscape(host: String, header: String): String = buildString {
            appendLine("# Netscape HTTP Cookie File")
            val domain = "." + host.split('.').takeLast(2).joinToString(".")
            header.split(';').map { it.trim() }.filter { '=' in it }.forEach {
                appendLine("$domain\tTRUE\t/\tTRUE\t0\t${it.substringBefore('=')}\t${it.substringAfter('=')}")
            }
        }
    }
}
