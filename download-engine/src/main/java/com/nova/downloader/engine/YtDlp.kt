package com.nova.downloader.engine

import android.app.ActivityManager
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** yt-dlp sürecini çalıştıran katman; testlerde yerine sahtesi konabilir. */
interface YtDlp {
    /**
     * Standart çıktıyı döndürür. Coroutine iptal edilirse süreç sonlandırılır.
     * [js] false ise YouTube'un oynatıcı kodu çözülmez: çok daha hızlıdır ama bazı videolarda sonuç vermeyebilir.
     */
    suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean = true, onLine: ((String) -> Unit)? = null): String
    suspend fun version(): String?
    /** İlk kullanımı bekletmemek için altyapıyı önceden açar. */
    suspend fun prepare() {}
    /** Uygulama ekrandayken bir süreç işe hazır bekletilir. */
    fun keepReady(on: Boolean) {}
    /** Birkaç gündür güncellenmediyse true. */
    fun stale(): Boolean = false
    /** true: yeni sürüm kuruldu. */
    suspend fun update(): Boolean
}

@Singleton
class AndroidYtDlp @Inject constructor(@ApplicationContext private val context: Context) : YtDlp, FfmpegTool {
    private val init = Mutex()
    private var ready = false
    private val running = MutableStateFlow(0)
    private val updating = MutableStateFlow(false)
    private val prefs by lazy { context.getSharedPreferences("ytdlp", Context.MODE_PRIVATE) }

    override suspend fun prepare() = ensureReady()
    override suspend fun ffmpeg(): FfmpegTool.Binary { ensureReady(); return FfmpegTool.Binary("$native/libffmpeg.so", env) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val spareLock = Any()
    private var spare: ReadyPython? = null
    @Volatile private var wanted = false
    private var closing: Job? = null
    private val lowMemory by lazy { context.getSystemService(ActivityManager::class.java).isLowRamDevice }

    override fun keepReady(on: Boolean) {
        wanted = on
        closing?.cancel()
        // Kısa süre başka uygulamaya geçip bağlantı kopyalayan kullanıcı döndüğünde süreç hâlâ hazırdır.
        closing = scope.launch { if (on) refill() else { delay(KEEP_MS); drop() } }
    }

    private suspend fun refill() {
        if (!wanted || lowMemory) return
        // Hazırlık yalnızca hız içindir; hangi nedenle olmazsa olsun uygulamayı durdurmaz, iş eski yoldan yapılır.
        try { ensureReady() } catch (e: CancellationException) { throw e } catch (e: Exception) { return } catch (e: LinkageError) { return }
        synchronized(spareLock) {
            if (!wanted || updating.value || spare?.alive == true) return
            spare = try { ReadyPython(File(native, "libpython.so").path, File(context.noBackupFilesDir, "hazir.py"), ytDlp, env) } catch (e: IOException) { null }
        }
    }

    private fun take(): ReadyPython? = synchronized(spareLock) { spare?.takeIf { it.alive && !updating.value }.also { spare = null } }
    private fun drop() = synchronized(spareLock) { spare?.close(); spare = null }

    // YoutubeDL.init'in kurduğu klasörler ve verdiği ortam; kütüphane bunları dışarı açmaz.
    private val native get() = context.applicationInfo.nativeLibraryDir
    private val base get() = File(context.noBackupFilesDir, YoutubeDL.baseName)
    private val ytDlp get() = File(base, "${YoutubeDL.ytdlpDirName}/${YoutubeDL.ytdlpBin}")
    private val env: Map<String, String> get() {
        val packages = File(base, "packages"); val home = File(packages, "python/usr").path
        return mapOf(
            "LD_LIBRARY_PATH" to listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(packages, "$it/usr/lib").path },
            "SSL_CERT_FILE" to "$home/etc/tls/cert.pem", "PATH" to "${System.getenv("PATH")}:$native",
            "PYTHONHOME" to home, "HOME" to home, "TMPDIR" to context.cacheDir.path
        )
    }

    /** Hazır süreç yoksa ya da işi alamadıysa null döner. */
    private suspend fun runReady(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String? {
        val process = take() ?: return null
        try {
            val all = args + listOfNotNull(if (js) "--js-runtimes" to "quickjs:$native/libqjs.so" else null, "--ffmpeg-location" to "$native/libffmpeg.so")
            val r = runInterruptible(Dispatchers.IO) { process.run(all.flatMap { (k, v) -> listOfNotNull(k, v) } + url, onLine) }
            if (!r.accepted) return null
            if (r.code != 0) throw Errors.fromYtDlp(r.err)
            return r.out
        } finally { process.close() }
    }

    override fun stale() = System.currentTimeMillis() - prefs.getLong("guncellendi", 0) > 2 * 86_400_000L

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

    override suspend fun run(url: String, args: List<Pair<String, String?>>, js: Boolean, onLine: ((String) -> Unit)?): String {
        if (!Urls.isValid(url)) throw NovaException(ErrorKind.INVALID_URL)
        ensureReady()
        // Dosyası değiştirilirken başlatmamak için kısa süre beklenir; takılı kalan güncelleme indirmeyi durdurmaz.
        withTimeoutOrNull(15_000) { updating.first { !it } }
        // Verilmezse kütüphane --no-cache-dir ekler ve YouTube'un oynatıcı kodu her seferinde baştan indirilip çözülür.
        val all = listOf("--cache-dir" to File(context.cacheDir, "yt-dlp").path) + args
        val id = UUID.randomUUID().toString()
        running.update { it + 1 }
        try {
            runReady(url, all, js, onLine)?.let { return it }
            val request = YoutubeDLRequest(url)
            all.forEach { (k, v) -> if (v == null) request.addOption(k) else request.addOption(k, v) }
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
            running.update { it - 1 }
            YoutubeDL.destroyProcessById(id)
            // Sıradaki iş (çoğunlukla az önce okunan videonun indirilmesi) de beklemesin.
            scope.launch { refill() }
        }
    }

    private companion object { const val KEEP_MS = 3 * 60_000L }

    override suspend fun version(): String? { ensureReady(); return YoutubeDL.versionName(context) ?: YoutubeDL.version(context) }

    override suspend fun update(): Boolean {
        ensureReady()
        return withContext(Dispatchers.IO) {
            running.first { it == 0 }
            // Hazır süreç eski dosyayı okumaya devam ederdi.
            updating.value = true; drop()
            try {
                (YoutubeDL.updateYoutubeDL(context) == YoutubeDL.UpdateStatus.DONE).also { prefs.edit().putLong("guncellendi", System.currentTimeMillis()).apply() }
            } catch (e: YoutubeDLException) { throw NovaException(ErrorKind.NETWORK, "Medya altyapısı güncellenemedi.", cause = e) }
            finally { updating.value = false; scope.launch { refill() } }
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
    val sizeHint: Long = -1,
    /** MP3 etiketine yazılacaklar. */
    val track: String? = null, val artist: String? = null, val cover: String? = null,
    /** Ayardaki altyazı dili: varsa iner, yoksa indirme etkilenmez. */
    val wish: String? = null,
    /** Yalnızca bu saniyeler arası iner. */
    val start: Long? = null, val end: Long? = null,
    /** Videodan kesilecek SponsorBlock türleri. */
    val skip: List<String> = emptyList(),
    /** Videonun bölüm başlıkları dosyaya yazılır. */
    val chapters: Boolean = false,
    /** İnen altyazılar ayrı dosya yerine videonun içine konur. */
    val embedSubtitles: Boolean = false
) {
    val clipped get() = start != null || end != null
    /** Dosya indikten sonra içine bir şey konacak. */
    val decorated get() = track != null || cover != null || embedSubtitles

    fun toJson(): String = JSONObject()
        .put("selector", selector ?: JSONObject.NULL).put("container", container.name).put("audio", audio?.name ?: JSONObject.NULL)
        .put("subs", JSONArray(subtitles)).put("autoSubs", autoSubtitles).put("subFormat", subtitleFormat.name)
        .put("item", playlistItem ?: JSONObject.NULL).put("size", sizeHint)
        .putOpt("track", track).putOpt("artist", artist).putOpt("cover", cover)
        .putOpt("wish", wish).putOpt("start", start).putOpt("end", end)
        .putOpt("skip", skip.takeIf { it.isNotEmpty() }?.let { JSONArray(it) }).putOpt("chapters", true.takeIf { chapters }).putOpt("embedSubs", true.takeIf { embedSubtitles }).toString()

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
                sizeHint = o.optLong("size", -1),
                track = o.optString("track").ifEmpty { null }, artist = o.optString("artist").ifEmpty { null }, cover = o.optString("cover").ifEmpty { null },
                wish = o.optString("wish").ifEmpty { null }, start = o.optLong("start", -1).takeIf { it >= 0 }, end = o.optLong("end", -1).takeIf { it >= 0 },
                skip = o.optJSONArray("skip")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty(), chapters = o.optBoolean("chapters"), embedSubtitles = o.optBoolean("embedSubs")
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
            if (t.startsWith("[Merger]") || t.startsWith("[ExtractAudio]") || t.startsWith("[VideoRemuxer]") || t.startsWith("[ModifyChapters]")) { processing = true; return true }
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
class YtDlpTask @Inject constructor(private val yt: YtDlp, private val cookies: CookieFile, private val infos: InfoCache) {
    suspend fun download(
        url: String, headers: Map<String, String>, opt: YtOptions, dir: File,
        connections: Int, retries: Int, speedLimit: Long, onNote: (String) -> Unit = {}, onProgress: (Long, Long, Boolean) -> Unit
    ): List<File> {
        dir.mkdirs()
        // Sponsor listesine ulaşılamazsa ya da kesme başarısız olursa video bunlarsız iner.
        var now = opt; var cut = false
        fun trimming(e: NovaException) = (now.skip.isNotEmpty() || now.chapters) && e.kind != ErrorKind.STORAGE_FULL && TRIM.any { e.detail.orEmpty().contains(it, true) }
        suspend fun attempt(info: File?) {
            val progress = YtProgress(opt.sizeHint)
            cookies.use(url) { cookieFile ->
                yt.run(url, args(headers, now, dir, connections, retries, speedLimit, cookieFile, info)) { line ->
                    if (line.trim().startsWith("[ModifyChapters] Removing chapters")) cut = true
                    if (progress.accept(line)) onProgress(progress.done, progress.total, progress.processing)
                }
            }
        }
        // Kaliteler hâlâ okunuyorsa aynı siteyi ikinci kez okumak yerine o sonuç beklenir.
        withTimeoutOrNull(60_000) { infos.await(url) }
        suspend fun whole() {
            val info = infos.find(url, opt.playlistItem)
            try { attempt(info) } catch (e: NovaException) {
                // Analizden kalan adreslerin süresi dolmuş olabilir; bu kez site baştan okunur.
                if (info == null || e.kind in setOf(ErrorKind.STORAGE_FULL, ErrorKind.DRM) || trimming(e)) throw e
                info.delete()
                attempt(null)
            }
        }
        // Bölümü FFmpeg alır ve o, yt-dlp gibi kendisi yeniden denemez; site ara sıra tek bir isteği geri çevirir.
        var left = if (opt.clipped) 2 else 0
        while (true) try { whole(); break } catch (e: NovaException) {
            if (trimming(e)) {
                now = now.copy(skip = emptyList(), chapters = false)
                // Kesilmeye başlanmış dosya yarım olabilir; el değmemişse yeniden indirilmez.
                dir.listFiles().orEmpty().filter { it.isFile && (cut || ".temp." in it.name || ".uncut." in it.name) }.forEach { it.delete() }
                cut = false
                continue
            }
            if (left-- == 0 || "ffmpeg exited" !in e.detail.orEmpty()) throw e
            dir.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
            delay(2000)
        }
        val files = dir.listFiles().orEmpty().filter { it.isFile && it.length() > 0 && FileTypes.extOf(it.name).let { e -> e !in setOf("part", "ytdl", "temp", "") } }
        // Kesme sırasında durdurulmuş işten kalan ara dosyalar sonuç sayılmaz.
        val media = files.filter { FileTypes.extOf(it.name) in FileTypes.video + FileTypes.audio && ".uncut." !in it.name && ".temp." !in it.name }.maxByOrNull { it.length() }
            ?: throw NovaException(ErrorKind.UNSUPPORTED, "İndirme bitti ama medya dosyası oluşmadı.")
        if (now.skip != opt.skip) onNote("Sponsor bölümleri çıkarılamadı")
        return listOf(media) + subtitles(url, headers, opt, dir, infos.find(url, opt.playlistItem) ?: File(dir, INFO).takeIf { it.isFile }, cut)
    }

    /** Altyazı videodan sonra ayrıca istenir: site altyazıyı vermezse inmiş video boşa gitmez. */
    private suspend fun subtitles(url: String, headers: Map<String, String>, opt: YtOptions, dir: File, info: File?, cut: Boolean): List<File> {
        if (!opt.wantsSubtitles) return emptyList()
        fun found() = dir.listFiles().orEmpty().filter { it.length() > 0 && FileTypes.extOf(it.name) in setOf("srt", "vtt") }.sortedBy { it.name.length }
        try { cookies.use(url) { yt.run(url, subtitleArgs(headers, opt, dir, it, info)) } } catch (e: NovaException) { /* Bulunan altyazılar yine de kullanılır. */ }
        val files = if (opt.subtitles.isEmpty()) found().take(1) else found()
        if (opt.clipped) files.forEach { f -> runCatching { Subtitles.clip(f, opt.start ?: 0, opt.end) }.onFailure { f.delete() } }
        if (cut) files.forEach { f -> runCatching { f.writeText(Subtitles.cut(f.readText(), removed(File(dir, INFO).readText(), opt.skip))) }.onFailure { f.delete() } }
        return files.filter { it.exists() }
    }

    companion object {
        private const val INFO = "media.info.json"
        /** yt-dlp'nin bölüm kesen ve yazan adımlarının hata sözleri. */
        private val TRIM = listOf("SponsorBlock", "Postprocessing", "cut video", "video duration")

        /** Ön bilgi dosyasındaki, videodan çıkarılmış aralıklar (milisaniye). */
        fun removed(info: String, skip: List<String>): List<Pair<Long, Long>> = JSONObject(info).optJSONArray("sponsorblock_chapters")?.let { a ->
            List(a.length()) { a.getJSONObject(it) }.filter { it.optString("category") in skip }.map { (it.getDouble("start_time") * 1000).toLong() to (it.getDouble("end_time") * 1000).toLong() }
        }.orEmpty()

        private val YtOptions.wantsSubtitles get() = audio == null && (subtitles.isNotEmpty() || wish != null)

        fun subtitleArgs(headers: Map<String, String>, opt: YtOptions, dir: File, cookieFile: File?, info: File?): List<Pair<String, String?>> = buildList {
            add("--skip-download" to null); add("--write-subs" to null)
            if (opt.autoSubtitles || opt.subtitles.isEmpty()) add("--write-auto-subs" to null)
            add("--sub-langs" to (opt.subtitles.ifEmpty { opt.wish!!.let { listOf(it, "$it-${it.uppercase()}") + if (it == "en") listOf("en-US", "en-GB") else emptyList() } }).joinToString(","))
            add("--convert-subs" to opt.subtitleFormat.ext)
            add("-o" to File(dir, "media.%(ext)s").path)
            if (opt.playlistItem != null) add("--playlist-items" to opt.playlistItem.toString()) else { add("--no-playlist" to null); add("--playlist-items" to "1") }
            headers.forEach { (k, v) -> add("--add-headers" to "$k:$v") }
            cookieFile?.let { add("--cookies" to it.path) }
            info?.let { add("--load-info-json" to it.path) }
        }

        fun args(
            headers: Map<String, String>, opt: YtOptions, dir: File, connections: Int, retries: Int, speedLimit: Long, cookieFile: File?, info: File? = null
        ): List<Pair<String, String?>> = buildList {
            add("--newline" to null); add("--progress" to null); add("--no-mtime" to null); add("--continue" to null)
            // Ön bilgiyle başlatılan indirmede yayının canlı olduğu bilinmez; bitmeyen kayıt başlatılmaz.
            add("--match-filters" to "!is_live")
            add("--progress-template" to YtProgress.TEMPLATE)
            add("-o" to File(dir, "media.%(ext)s").path)
            add("-N" to connections.coerceIn(1, 16).toString())
            add("--retries" to retries.toString()); add("--fragment-retries" to retries.toString())
            if (opt.playlistItem != null) add("--playlist-items" to opt.playlistItem.toString()) else { add("--no-playlist" to null); add("--playlist-items" to "1") }
            if (speedLimit > 0) add("--limit-rate" to speedLimit.toString())
            headers.forEach { (k, v) -> add("--add-headers" to "$k:$v") }
            cookieFile?.let { add("--cookies" to it.path) }
            info?.let { add("--load-info-json" to it.path) }
            // Altyazı için site ikinci kez okunmasın; sponsor kesilecekse hangi aralıkların çıktığı da buradan okunur.
            if (opt.wantsSubtitles && (info == null || opt.skip.isNotEmpty())) add("--write-info-json" to null)
            if (opt.clipped) add("--download-sections" to "*${opt.start ?: 0}-${opt.end ?: "inf"}")
            if (opt.skip.isNotEmpty()) add("--sponsorblock-remove" to opt.skip.joinToString(","))
            if (opt.chapters) add("--embed-chapters" to null)
            if (opt.audio != null) {
                add("-f" to "ba/b"); add("-x" to null); add("--audio-format" to opt.audio.ext); add("--audio-quality" to "0")
            } else {
                add("-f" to (opt.selector ?: "bv*+ba/b"))
                add("--merge-output-format" to opt.container.ext); add("--remux-video" to opt.container.ext)
            }
        }
    }
}

/**
 * Analizde okunan video bilgisini kısa süre saklar; indirme siteyi ikinci kez okumadan hemen başlar.
 * Oturum açıkken okunan bilgi hesaba ait veri içerebileceği için buraya konmaz.
 */
@Singleton
class InfoCache(private val dir: File, private val now: () -> Long) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.cacheDir, "bilgi"), System::currentTimeMillis)

    private fun file(url: String, item: Int?) = File(dir, MessageDigest.getInstance("SHA-256").digest("$url#${item ?: 0}".toByteArray()).joinToString("") { "%02x".format(it) } + ".json")

    fun save(url: String, item: Int?, json: String) {
        runCatching {
            dir.mkdirs()
            dir.listFiles().orEmpty().filter { now() - it.lastModified() > MAX_AGE }.forEach { it.delete() }
            file(url, item).run { writeText(json); setLastModified(now()) }
        }
    }
    private val open = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    suspend fun <T> reading(url: String, block: suspend () -> T): T {
        val done = CompletableDeferred<Unit>()
        open[url] = done
        try { return block() } finally { open.remove(url, done); done.complete(Unit) }
    }
    /** Bu adres şu an okunuyorsa bitmesini bekler. */
    suspend fun await(url: String) { open[url]?.await() }

    fun find(url: String, item: Int?): File? = file(url, item).takeIf { it.isFile && now() - it.lastModified() <= MAX_AGE }

    private companion object { const val MAX_AGE = 2 * 3_600_000L }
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
