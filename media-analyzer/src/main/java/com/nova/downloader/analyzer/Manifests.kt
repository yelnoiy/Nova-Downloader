package com.nova.downloader.analyzer

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Quality
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** Ana listedeki bir alt liste. [separateAudio]: sesi başka bir listede. */
data class Variant(val uri: String, val bitrate: Long?, val separateAudio: Boolean, val audio: String? = null)
/** [init]: fMP4 başlığı; [key] ve [iv]: standart AES-128 kullanılıyorsa. */
class Segment(val uri: String, val sec: Double, val offset: Long?, val length: Long?, val init: String?, val key: String?, val iv: ByteArray)
data class Manifest(val qualities: List<Quality>, val live: Boolean, val durationSec: Long?, val variants: List<Variant> = emptyList(), val segments: List<Segment> = emptyList())

/** HLS ve DASH listelerinden yalnızca gerçekten var olan kaliteleri çıkarır. DRM bulunursa hata verir. */
object Manifests {
    fun parse(text: String): Manifest = when {
        text.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("#EXTM3U") -> hls(text)
        "<MPD" in text -> dash(text)
        else -> throw NovaException(ErrorKind.UNSUPPORTED, "Yayın listesi okunamadı.")
    }

    /** Ana listenin gösterdiği alt listeler; tarayıcı hepsini ayrı ayrı görür ama tek videodur. */
    fun children(text: String, base: String): Set<String> {
        if ("#EXT-X-STREAM-INF" !in text) return emptySet()
        val lines = text.lines().map { it.trim() }
        val raw = lines.filter { it.isNotEmpty() && !it.startsWith("#") } + lines.filter { it.startsWith("#EXT-X-MEDIA") || it.startsWith("#EXT-X-I-FRAME") }.mapNotNull { attributes(it)["URI"] }
        return raw.mapNotNull { runCatching { java.net.URL(java.net.URL(base), it).toString() }.getOrNull() }.toSet()
    }

    fun hls(text: String): Manifest {
        val lines = text.lines().map { it.trim() }
        lines.filter { it.startsWith("#EXT-X-KEY") || it.startsWith("#EXT-X-SESSION-KEY") }.forEach { l ->
            val a = attributes(l)
            val format = a["KEYFORMAT"].orEmpty().lowercase()
            if (a["METHOD"].orEmpty().startsWith("SAMPLE-AES") || DRM_IDS.any { it in format }) throw NovaException(ErrorKind.DRM)
        }
        val uris = variantList(lines)
        val variants = lines.filter { it.startsWith("#EXT-X-STREAM-INF") }.map { attributes(it) }
        val duration = lines.filter { it.startsWith("#EXTINF:") }.sumOf { it.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0 }.toLong()
        val live = variants.isEmpty() && lines.none { it == "#EXT-X-ENDLIST" }
        val list = variants.mapIndexedNotNull { i, a ->
            val (w, h) = a["RESOLUTION"]?.lowercase()?.split('x')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } ?: return@mapIndexedNotNull null
            val rate = (a["AVERAGE-BANDWIDTH"] ?: a["BANDWIDTH"])?.toLongOrNull()
            quality(w, h, a["FRAME-RATE"]?.toDoubleOrNull(), a["CODECS"]?.split(',')?.firstOrNull { codecName(it) != null }, rate, null).copy(measure = uris.takeIf { it.size == variants.size }?.get(i)?.let { listOfNotNull(it.uri, it.audio) }.orEmpty())
        }
        return Manifest(best(list), live, duration.takeIf { it > 0 }, uris, if (variants.isEmpty()) segments(lines) else emptyList())
    }

    private fun variantList(lines: List<String>): List<Variant> = lines.mapIndexedNotNull { i, l ->
        if (!l.startsWith("#EXT-X-STREAM-INF")) return@mapIndexedNotNull null
        val uri = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return@mapIndexedNotNull null
        val a = attributes(l)
        val audio = a["AUDIO"]?.let { group -> lines.filter { it.startsWith("#EXT-X-MEDIA") }.map { attributes(it) }.filter { m -> m["TYPE"] == "AUDIO" && m["GROUP-ID"] == group && m["URI"] != null }.let { l -> (l.firstOrNull { it["DEFAULT"] == "YES" } ?: l.firstOrNull())?.get("URI") } }
        Variant(uri, (a["AVERAGE-BANDWIDTH"] ?: a["BANDWIDTH"])?.toLongOrNull(), audio != null, audio)
    }

    private fun segments(lines: List<String>): List<Segment> {
        val out = ArrayList<Segment>()
        var sec = 0.0; var init: String? = null; var key: String? = null; var iv: String? = null
        var offset: Long? = null; var length: Long? = null; var next = 0L
        var number = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0
        for (l in lines) when {
            l.startsWith("#EXTINF:") -> sec = l.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0
            l.startsWith("#EXT-X-MAP") -> init = attributes(l)["URI"]
            l.startsWith("#EXT-X-KEY") -> attributes(l).let { a -> key = a["URI"].takeIf { a["METHOD"] == "AES-128" }; iv = a["IV"] }
            l.startsWith("#EXT-X-BYTERANGE:") -> l.substringAfter(':').split('@').let { r -> length = r[0].trim().toLongOrNull(); offset = r.getOrNull(1)?.trim()?.toLongOrNull() ?: next; next = (offset ?: 0) + (length ?: 0) }
            l.isEmpty() || l.startsWith("#") -> Unit
            else -> { out += Segment(l, sec, offset, length, init, key, ivOf(iv, number)); number++; sec = 0.0; offset = null; length = null }
        }
        return out
    }

    /** Listede yazmıyorsa IV, parçanın sıra numarasıdır. */
    private fun ivOf(hex: String?, number: Long): ByteArray =
        hex?.lowercase()?.removePrefix("0x")?.takeIf { it.length == 32 && it.all { c -> c in "0123456789abcdef" } }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
            ?: ByteArray(16) { i -> if (i < 8) 0 else (number shr (8 * (15 - i))).toByte() }

    fun dash(text: String): Manifest {
        val doc = Jsoup.parse(text, "", Parser.xmlParser())
        // Standart şifreleme bildirimi (cenc) ya da bir DRM sistemi varsa içerik korumalıdır.
        if (doc.getElementsByTag("ContentProtection").isNotEmpty()) throw NovaException(ErrorKind.DRM)
        val mpd = doc.getElementsByTag("MPD").first() ?: throw NovaException(ErrorKind.UNSUPPORTED)
        val duration = isoSeconds(mpd.attr("mediaPresentationDuration"))
        val list = doc.getElementsByTag("Representation").mapNotNull { r ->
            fun attr(name: String): String = r.attr(name).ifEmpty { (r.parent() as? Element)?.attr(name).orEmpty() }
            val w = attr("width").toIntOrNull() ?: return@mapNotNull null
            val h = attr("height").toIntOrNull() ?: return@mapNotNull null
            val fps = attr("frameRate").split('/').mapNotNull { it.toDoubleOrNull() }.let { if (it.size == 2 && it[1] > 0) it[0] / it[1] else it.firstOrNull() }
            quality(w, h, fps, attr("codecs"), r.attr("bandwidth").toLongOrNull(), duration)
        }
        return Manifest(best(list), mpd.attr("type") == "dynamic", duration)
    }

    private fun quality(w: Int, h: Int, fps: Double?, codec: String?, bitrate: Long?, duration: Long?) = Quality(
        height = minOf(w, h), width = w, fps = fps?.let { Math.round(it).toInt() }, codec = codec?.let(::codecName),
        sizeBytes = if (bitrate != null && duration != null) bitrate / 8 * duration else null, sizeIsEstimate = true, selector = selector(h), bitrate = bitrate
    )

    fun selector(h: Int) = "bv*[height=$h][ext=mp4]+ba[ext=m4a]/bv*[height=$h]+ba/b[height=$h]/bv*[height=$h]"

    /** Kaliteler okunmadan sunulan genel seçenekler. Dik videoda kısa kenar genişliktir. */
    fun upTo(portrait: Boolean): List<Quality> = listOf(Quality(0, selector = "bv*+ba/b", upTo = true)) + listOf(1080, 720, 480, 360).map { h ->
        val limit = if (portrait) "[width<=$h]" else "[height<=$h]"
        Quality(h, selector = "bv*$limit[ext=mp4]+ba[ext=m4a]/bv*$limit+ba/b$limit/bv*+ba/b", upTo = true)
    }

    /** Aynı çözünürlükten en iyi tanımlı olanı bırakır, büyükten küçüğe sıralar. */
    fun best(all: List<Quality>): List<Quality> =
        all.groupBy { it.height }.map { (_, q) -> q.maxWith(compareBy({ it.fps ?: 0 }, { it.bitrate ?: it.sizeBytes ?: 0 })) }.sortedByDescending { it.height }

    fun codecName(raw: String): String? = raw.trim().lowercase().let {
        when {
            it.startsWith("avc") || it.startsWith("h264") -> "H.264"
            it.startsWith("hev") || it.startsWith("hvc") || it.startsWith("h265") -> "H.265"
            it.startsWith("vp9") || it.startsWith("vp09") -> "VP9"
            it.startsWith("av01") -> "AV1"
            it.startsWith("vp8") || it.startsWith("vp08") -> "VP8"
            else -> null
        }
    }

    private fun isoSeconds(s: String): Long? = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:([\\d.]+)S)?").matchEntire(s)?.destructured?.let { (h, m, sec) ->
        (h.toLongOrNull() ?: 0) * 3600 + (m.toLongOrNull() ?: 0) * 60 + (sec.toDoubleOrNull() ?: 0.0).toLong()
    }

    private fun attributes(line: String): Map<String, String> =
        Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)").findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    private val DRM_IDS = listOf("com.apple.streamingkeydelivery", "edef8ba9", "com.widevine", "com.microsoft.playready", "9a04f079")
}
