package com.nova.downloader.analyzer

import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.Quality
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

data class Manifest(val qualities: List<Quality>, val live: Boolean, val durationSec: Long?)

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
        val variants = lines.filter { it.startsWith("#EXT-X-STREAM-INF") }.map { attributes(it) }
        val duration = lines.filter { it.startsWith("#EXTINF:") }.sumOf { it.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: 0.0 }.toLong()
        val live = variants.isEmpty() && lines.none { it == "#EXT-X-ENDLIST" }
        val list = variants.mapNotNull { a ->
            val (w, h) = a["RESOLUTION"]?.lowercase()?.split('x')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 } ?: return@mapNotNull null
            val rate = (a["AVERAGE-BANDWIDTH"] ?: a["BANDWIDTH"])?.toLongOrNull()
            quality(w, h, a["FRAME-RATE"]?.toDoubleOrNull(), a["CODECS"]?.split(',')?.firstOrNull { codecName(it) != null }, rate, null)
        }
        return Manifest(best(list), live, duration.takeIf { it > 0 })
    }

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
        sizeBytes = if (bitrate != null && duration != null) bitrate / 8 * duration else null, sizeIsEstimate = true, selector = selector(h)
    )

    fun selector(h: Int) = "bv*[height=$h][ext=mp4]+ba[ext=m4a]/bv*[height=$h]+ba/b[height=$h]/bv*[height=$h]"

    /** Aynı çözünürlükten en iyi tanımlı olanı bırakır, büyükten küçüğe sıralar. */
    fun best(all: List<Quality>): List<Quality> =
        all.groupBy { it.height }.map { (_, q) -> q.maxWith(compareBy({ it.fps ?: 0 }, { it.sizeBytes ?: 0 })) }.sortedByDescending { it.height }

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
