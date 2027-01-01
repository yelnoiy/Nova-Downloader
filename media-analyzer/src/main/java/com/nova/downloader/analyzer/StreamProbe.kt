package com.nova.downloader.analyzer

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Quality
import com.nova.downloader.core.Urls
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Yayın listesinde yazmayan kaliteyi, süreyi ve boyutu tamamlar: alt listelerden süreyi, birkaç parçanın
 * boyutundan yaklaşık toplamı, ilk parçanın başından da gerçek çözünürlüğü okur.
 */
class StreamProbe(private val fetcher: PageFetcher) {
    suspend fun read(url: String, text: String, headers: Map<String, String>): Manifest {
        val first = Manifests.parse(text)
        if (!text.contains("#EXTM3U")) return first
        // Yavaş sunucu kalite listesini bekletmesin; süre dolarsa listede yazanla yetinilir.
        return withTimeoutOrNull(LIMIT_MS) { if (first.variants.isEmpty()) media(url, first, headers) else master(url, first, headers) } ?: first
    }

    private suspend fun master(url: String, m: Manifest, headers: Map<String, String>): Manifest = coroutineScope {
        if (m.qualities.isNotEmpty()) {
            // Kaliteler listede yazıyor; süre için tek alt liste yeter.
            val child = open(resolve(url, m.variants.maxBy { it.bitrate ?: 0 }.uri), headers)?.second ?: return@coroutineScope m
            return@coroutineScope m.copy(live = child.live, durationSec = child.durationSec, qualities = m.qualities.map { q ->
                q.copy(measure = if (child.live) emptyList() else q.measure.map { resolve(url, it) }, sizeBytes = if (q.bitrate != null && child.durationSec != null && !child.live) q.bitrate!! / 8 * child.durationSec else null, sizeIsEstimate = true)
            })
        }
        val read = m.variants.distinctBy { it.uri }.take(MAX_VARIANTS).map { v -> async {
            val address = resolve(url, v.uri)
            open(address, headers)?.let { (base, child) -> v to media(base, child, headers).let { r -> r.copy(qualities = r.qualities.map { it.copy(directUrl = address.takeIf { !v.separateAudio }) }) } }
        } }.awaitAll().filterNotNull()
        if (read.isEmpty()) return@coroutineScope m
        val live = read.any { it.second.live }
        // Ses ayrı listedeyse tek alt liste sessiz iner; o zaman seçim yt-dlp'ye bırakılır.
        val list = if (read.any { it.first.separateAudio }) emptyList() else Manifests.best(read.flatMap { it.second.qualities })
        m.copy(qualities = list, live = live, durationSec = read.firstNotNullOfOrNull { it.second.durationSec })
    }

    private suspend fun media(url: String, m: Manifest, headers: Map<String, String>): Manifest = coroutineScope {
        val parts = m.segments
        if (parts.isEmpty()) return@coroutineScope m
        val frame = async { frame(url, parts[0], headers) }
        val size = async { if (m.live) null else size(url, parts, headers) }
        val dimensions = frame.await()
        val height = dimensions?.let { (w, h) -> minOf(w, h) } ?: heightIn(url)
        val bytes = size.await()
        if (height == null && bytes == null) return@coroutineScope m
        m.copy(qualities = listOf(Quality(height ?: 0, dimensions?.let { (w, h) -> maxOf(w, h) }, sizeBytes = bytes, sizeIsEstimate = true, selector = ANY)))
    }

    /** Adresteki dosyanın boyutu ve kesin olup olmadığı. Parça listesinde birkaç parça ölçülüp toplam kestirilir. */
    suspend fun length(url: String, headers: Map<String, String>): Pair<Long, Boolean>? = withTimeoutOrNull(LIMIT_MS) {
        try {
            val p = fetcher.open(url, headers)
            if (p.text == null) p.size?.takeIf { it > 0 }?.let { it to true }
            else Manifests.parse(p.text).takeIf { !it.live && it.segments.isNotEmpty() }?.let { size(p.url, it.segments, headers) }?.let { it to false }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
    }

    private suspend fun open(url: String, headers: Map<String, String>): Pair<String, Manifest>? = try {
        val p = fetcher.open(url, headers); p.text?.let { p.url to Manifests.parse(it) }
    } catch (e: NovaException) { if (e.kind == ErrorKind.DRM) throw e; null }

    private suspend fun size(url: String, parts: List<Segment>, headers: Map<String, String>): Long? = coroutineScope {
        val total = parts.sumOf { it.sec }
        if (parts.all { it.length != null }) return@coroutineScope parts.sumOf { it.length!! }
        // Baştan sona yayılmış birkaç parça, hareketli ve durgun sahnelerin ortalamasını verir.
        val picks = if (parts.size <= SAMPLES) parts else List(SAMPLES) { parts[it * (parts.size - 1) / (SAMPLES - 1)] }.distinct()
        val sized = picks.map { s -> async { (try { fetcher.open(resolve(url, s.uri), headers).size } catch (e: NovaException) { null })?.let { it to s.sec } } }.awaitAll().filterNotNull()
        val seconds = sized.sumOf { it.second }
        if (seconds <= 0 || total <= 0) null else (sized.sumOf { it.first } / seconds * total).toLong().takeIf { it > 0 }
    }

    private suspend fun frame(url: String, s: Segment, headers: Map<String, String>): Pair<Int, Int>? = try {
        s.init?.let { FrameSize.of(fetcher.bytes(resolve(url, it), HEAD, headers)) } ?: run {
            val data = fetcher.bytes(resolve(url, s.uri), HEAD, headers, s.offset ?: 0)
            FrameSize.of(s.key?.let { k -> decrypt(data, fetcher.bytes(resolve(url, k), 16, headers), s.iv) } ?: data)
        }
    } catch (e: java.io.IOException) { null } catch (e: java.security.GeneralSecurityException) { null }

    /** HLS'in standart AES-128 kipi: anahtarı sunucu, sayfayı açabilen herkese kendisi verir. DRM'li listeler buraya hiç gelmez. */
    private fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray? {
        if (key.size != 16) return null
        val c = Cipher.getInstance("AES/CBC/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return c.doFinal(data, 0, data.size / 16 * 16)
    }

    companion object {
        const val ANY = "bv*+ba/b"
        private const val LIMIT_MS = 10_000L
        private const val MAX_VARIANTS = 8
        private const val SAMPLES = 5
        private const val HEAD = 256 * 1024
        internal fun resolve(base: String, uri: String): String = runCatching { java.net.URL(java.net.URL(base), uri).toString() }.getOrDefault(uri)
        /** Parça okunamazsa adresteki "720p" gibi açık bir işarete bakılır. */
        internal fun heightIn(url: String): Int? = Regex("(?:^|[^0-9a-z])(2160|1440|1080|720|576|480|360|240)p(?:[^0-9a-z]|$)", RegexOption.IGNORE_CASE).find(if (Urls.isValid(url)) url.substringBefore('?') else "")?.groupValues?.get(1)?.toInt()
    }
}
