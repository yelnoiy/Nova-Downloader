package com.nova.downloader.engine

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.Errors
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Urls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class HttpJob(
    val url: String,
    val headers: Map<String, String>,
    val target: File,
    val connections: Int = 8,
    val maxRetries: Int = 5,
    /** Medya beklenirken gelen HTML sayfası hata sayılır. */
    val rejectHtml: Boolean = false,
    /** Görsel gibi küçük dosya beklenir: ön yoklama yapılmaz, tek istekle iner. Büyük çıkarsa olağan yola dönülür. */
    val small: Boolean = false
)

data class HttpMeta(val total: Long, val ranges: Boolean, val validator: String?, val mime: String?, val name: String?, val md5: String?)

/**
 * Çok bağlantılı, kaldığı yerden devam edebilen indirici.
 * Boşta kalan bağlantı en büyük parçayı ikiye bölüp yardım eder; sunucu parçalı isteği desteklemiyorsa tek bağlantı kullanılır.
 */
@Singleton
class HttpDownloader @Inject constructor(private val client: OkHttpClient, private val limiter: SpeedLimiter) {

    private class Segment(val start: Long, @Volatile var end: Long, @Volatile var pos: Long, @Volatile var busy: Boolean = false) {
        val left get() = end - pos + 1
    }

    suspend fun probe(url: String, headers: Map<String, String>): HttpMeta =
        client.newCall(request(url, headers, "bytes=0-0", null)).run { r ->
            if (r.code == 416) return@run HttpMeta(-1, false, null, null, null, null)
            if (!r.isSuccessful) throw httpError(r, url)
            describe(r)
        }

    private fun describe(r: Response): HttpMeta {
        val etag = r.header("ETag")?.takeUnless { it.startsWith("W/") }
        val total = if (r.code == 206) r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1
        else r.header("Content-Length")?.toLongOrNull() ?: -1
        return HttpMeta(
            total = total,
            ranges = r.code == 206 && total > 0,
            validator = etag ?: r.header("Last-Modified"),
            mime = r.header("Content-Type"),
            name = Names.fromDisposition(r.header("Content-Disposition")),
            md5 = r.headers("x-goog-hash").flatMap { it.split(',') }.map { it.trim() }.firstOrNull { it.startsWith("md5=") }?.removePrefix("md5=")
        )
    }

    suspend fun download(job: HttpJob, onProgress: (done: Long, total: Long) -> Unit): HttpMeta {
        var restarts = 0
        while (true) {
            try {
                return attempt(job, onProgress)
            } catch (e: NovaException) {
                // Dosya sunucuda değiştiyse eski parçalarla karıştırmadan baştan başla.
                if (e.kind != ErrorKind.CHANGED && e.kind != ErrorKind.CORRUPT || restarts++ >= 1) throw e
                stateFile(job.target).delete()
                job.target.delete()
            }
        }
    }

    private suspend fun attempt(job: HttpJob, onProgress: (Long, Long) -> Unit): HttpMeta {
        job.target.parentFile?.mkdirs()
        if (job.small && !stateFile(job.target).exists()) quick(job, onProgress)?.let { meta -> verify(job, meta); return meta }
        val meta = retrying(job.maxRetries) { probe(job.url, job.headers) }
        check(job, meta)
        val state = stateFile(job.target)
        val segments = if (meta.ranges) load(state, job.target, meta) else null
        val already = segments?.sumOf { it.pos - it.start } ?: 0
        if (meta.total > 0 && (job.target.parentFile?.usableSpace ?: Long.MAX_VALUE) < meta.total - already + RESERVE)
            throw NovaException(ErrorKind.STORAGE_FULL)

        if (meta.ranges) ranged(job, meta, segments ?: mutableListOf(Segment(0, meta.total - 1, 0)), state, onProgress)
        else single(job, meta, onProgress)

        verify(job, meta)
        state.delete()
        return meta
    }

    private fun check(job: HttpJob, meta: HttpMeta) {
        if (job.rejectHtml && meta.mime?.startsWith("text/html") == true)
            throw NovaException(ErrorKind.UNSUPPORTED, "Sunucu dosya yerine bir web sayfası gönderdi.")
    }

    private suspend fun verify(job: HttpJob, meta: HttpMeta) {
        if (meta.total >= 0 && job.target.length() != meta.total) throw NovaException(ErrorKind.CORRUPT)
        if (meta.md5 != null && withContext(Dispatchers.IO) { md5(job.target) } != meta.md5) throw NovaException(ErrorKind.CORRUPT)
    }

    /** Tek istekle indirir. Dosya büyükse ve parçalı inebiliyorsa null döner; böylece kaldığı yerden devam etme korunur. */
    private suspend fun quick(job: HttpJob, onProgress: (Long, Long) -> Unit): HttpMeta? = retrying(job.maxRetries) {
        client.newCall(request(job.url, job.headers, null, null)).run { r ->
            if (!r.isSuccessful) throw httpError(r, job.url)
            val meta = describe(r)
            check(job, meta)
            if (meta.total > SMALL_MAX && r.header("Accept-Ranges") == "bytes") return@run null
            if (meta.total > 0 && (job.target.parentFile?.usableSpace ?: Long.MAX_VALUE) < meta.total + RESERVE) throw NovaException(ErrorKind.STORAGE_FULL)
            receive(r, job, meta, onProgress)
            meta
        }
    }

    private suspend fun ranged(job: HttpJob, meta: HttpMeta, segments: MutableList<Segment>, state: File, onProgress: (Long, Long) -> Unit) {
        val done = AtomicLong(segments.sumOf { it.pos - it.start })
        val lock = Any()
        val wanted = job.connections.coerceIn(1, 16).coerceAtMost((meta.total / MIN_SPLIT).toInt().coerceAtLeast(1))
        val alive = AtomicInteger(wanted)

        fun take(): Segment? = synchronized(lock) {
            segments.firstOrNull { !it.busy && it.left > 0 }?.let { it.busy = true; return it }
            val big = segments.maxByOrNull { it.left }?.takeIf { it.left >= 2 * MIN_SPLIT } ?: return null
            val mid = big.pos + big.left / 2
            Segment(mid, big.end, mid, true).also { big.end = mid - 1; segments += it }
        }

        withContext(Dispatchers.IO) {
            RandomAccessFile(job.target, "rw").use { raf ->
                raf.setLength(meta.total)
                val channel = raf.channel
                fun save() {
                    val snapshot = synchronized(lock) { segments.joinToString("\n") { "${it.start} ${it.end} ${it.pos}" } }
                    channel.force(false)
                    val tmp = File(state.path + ".tmp")
                    tmp.writeText("${meta.total}\n${meta.validator.orEmpty()}\n$snapshot")
                    if (!tmp.renameTo(state)) { state.delete(); tmp.renameTo(state) }
                }
                try {
                    coroutineScope {
                        val ticker = launch {
                            var n = 0
                            while (true) { delay(250); onProgress(done.get(), meta.total); if (++n % 8 == 0) save() }
                        }
                        coroutineScope {
                            repeat(wanted) {
                                launch {
                                    while (true) {
                                        val seg = take() ?: break
                                        if (!fetch(job, meta, seg, channel, lock, done, alive)) break
                                    }
                                }
                            }
                        }
                        ticker.cancel()
                    }
                } finally {
                    runCatching { save() }
                }
            }
        }
        if (segments.any { it.left > 0 }) throw NovaException(ErrorKind.NETWORK)
        onProgress(meta.total, meta.total)
    }

    /** false: sunucu fazla bağlantı istemiyor, bu bağlantı çekilir ve parçayı diğerlerine bırakır. */
    private suspend fun fetch(
        job: HttpJob, meta: HttpMeta, seg: Segment, channel: FileChannel, lock: Any, done: AtomicLong, alive: AtomicInteger
    ): Boolean {
        var failures = 0
        while (seg.left > 0) {
            val before = seg.pos
            try {
                val call = client.newCall(request(job.url, job.headers, "bytes=${seg.pos}-${seg.end}", meta.validator))
                call.run { r ->
                    if (r.code == 200) throw NovaException(ErrorKind.CHANGED)
                    if (r.code != 206) throw httpError(r, job.url)
                    val range = r.header("Content-Range").orEmpty()
                    if (range.substringAfter(' ').substringBefore('-').toLongOrNull() != seg.pos || range.substringAfterLast('/').toLongOrNull().let { it != null && it != meta.total })
                        throw NovaException(ErrorKind.CHANGED)
                    val input = r.body!!.byteStream()
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val want = minOf(buffer.size.toLong(), seg.left).toInt()
                        if (want <= 0) break
                        val n = input.read(buffer, 0, want)
                        if (n < 0) break
                        currentCoroutineContext().ensureActive()
                        val bytes = ByteBuffer.wrap(buffer, 0, n)
                        var at = seg.pos
                        while (bytes.hasRemaining()) at += channel.write(bytes, at)
                        synchronized(lock) { seg.pos += n }
                        done.addAndGet(n.toLong())
                        limiter.acquire(n)
                    }
                    if (seg.left > 0) throw NovaException(ErrorKind.NETWORK, "Bağlantı erken kapandı")
                }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                val err = Errors.from(e)
                val crowded = err.kind == ErrorKind.RATE_LIMITED || err.kind == ErrorKind.SERVER || err.kind == ErrorKind.FORBIDDEN
                if (crowded && alive.get() > 1 && alive.decrementAndGet() >= 1) {
                    synchronized(lock) { seg.busy = false }
                    return false
                }
                if (!err.kind.retryable || err.kind == ErrorKind.CHANGED) throw err
                failures = if (seg.pos > before) 1 else failures + 1
                if (failures > job.maxRetries) throw err
                delay(backoff(failures, err))
            }
        }
        synchronized(lock) { seg.busy = false }
        return true
    }

    private suspend fun single(job: HttpJob, meta: HttpMeta, onProgress: (Long, Long) -> Unit) = retrying(job.maxRetries) {
        withContext(Dispatchers.IO) {
            client.newCall(request(job.url, job.headers, null, null)).run { r ->
                if (!r.isSuccessful) throw httpError(r, job.url)
                receive(r, job, meta, onProgress)
            }
        }
    }

    private suspend fun receive(r: Response, job: HttpJob, meta: HttpMeta, onProgress: (Long, Long) -> Unit) = job.target.outputStream().use { out ->
        val input = r.body!!.byteStream()
        val buffer = ByteArray(BUFFER)
        var total = 0L
        var last = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            currentCoroutineContext().ensureActive()
            out.write(buffer, 0, n)
            total += n
            val now = System.nanoTime()
            if (now - last > 250_000_000) { last = now; onProgress(total, meta.total) }
            limiter.acquire(n)
        }
        if (meta.total >= 0 && total != meta.total) throw NovaException(ErrorKind.NETWORK, "Bağlantı erken kapandı")
        onProgress(total, total)
    }

    private suspend fun <T> retrying(max: Int, block: suspend () -> T): T {
        var n = 0
        while (true) {
            try {
                return block()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                val err = Errors.from(e)
                if (!err.kind.retryable || err.kind == ErrorKind.CHANGED || ++n > max) throw err
                delay(backoff(n, err))
            }
        }
    }

    private fun backoff(n: Int, e: NovaException): Long = e.retryAfterSec?.times(1000) ?: (BACKOFF_MS shl (n - 1).coerceAtMost(5))

    private fun request(url: String, headers: Map<String, String>, range: String?, ifRange: String?): Request {
        val b = try { Request.Builder().url(url) } catch (e: IllegalArgumentException) { throw NovaException(ErrorKind.INVALID_URL, cause = e) }
        headers.forEach { (k, v) -> b.header(k, v) }
        b.header("Accept-Encoding", "identity")
        if (range != null) b.header("Range", range)
        if (ifRange != null) b.header("If-Range", ifRange)
        return b.build()
    }

    private fun httpError(r: Response, url: String) = Errors.fromHttp(r.code, r.header("Retry-After"), Urls.looksSigned(url))

    private fun load(state: File, target: File, meta: HttpMeta): MutableList<Segment>? = runCatching {
        if (!state.exists() || !target.exists() || target.length() != meta.total) return null
        val lines = state.readLines()
        // Doğrulayıcı yoksa eldeki parçaların aynı dosyaya ait olduğu bilinemez; boyut eşitliği yeterli sayılır.
        if (lines[0].toLong() != meta.total || lines[1] != meta.validator.orEmpty()) return null
        val list = lines.drop(2).map { l -> l.split(' ').map(String::toLong).let { Segment(it[0], it[1], it[2]) } }.sortedBy { it.start }
        var next = 0L
        for (s in list) { if (s.start != next || s.pos !in s.start..s.end + 1) return null; next = s.end + 1 }
        if (next != meta.total) null else list.toMutableList()
    }.getOrNull()

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { i -> val b = ByteArray(BUFFER); while (true) { val n = i.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    companion object {
        private const val BUFFER = 64 * 1024
        private const val MIN_SPLIT = 512L * 1024
        private const val SMALL_MAX = 8L * 1024 * 1024
        private const val RESERVE = 20L * 1024 * 1024
        internal var BACKOFF_MS = 1000L
        fun stateFile(target: File) = File(target.path + ".nova")
    }
}

/** İsteği coroutine ile iptal edilebilir biçimde çalıştırır ve yanıtı mutlaka kapatır. */
suspend fun <T> Call.run(block: suspend CoroutineScope.(Response) -> T): T = coroutineScope {
    val watcher = launch(Dispatchers.Default) { try { awaitCancellation() } finally { cancel() } }
    try {
        withContext(Dispatchers.IO) { execute().use { block(it) } }
    } finally {
        watcher.cancel()
    }
}
