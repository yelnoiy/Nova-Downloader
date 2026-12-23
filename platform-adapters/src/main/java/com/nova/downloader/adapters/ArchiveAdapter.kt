package com.nova.downloader.adapters

import com.nova.downloader.analyzer.Manifests
import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Quality
import com.nova.downloader.core.Section
import com.nova.downloader.core.Transport
import com.nova.downloader.core.Urls
import com.nova.downloader.core.VideoSource
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONException
import org.json.JSONObject

/** Internet Archive'ın herkese açık metadata servisi. Dosyalar doğrudan indiği için duraklatma ve çoklu bağlantı çalışır. */
class ArchiveAdapter(private val fetcher: PageFetcher, private val base: String = "https://archive.org") : PlatformAdapter {
    override val id = "archive"
    override val displayName = "Internet Archive"
    override val section = Section.VIDEO
    override val priority = 55
    /** Canlı sitede analiz ve dosya indirme ile denendi (LiveArchiveTest). */
    override val verified = true
    override fun matches(url: String) = Urls.hostIs(url, "archive.org") && ID.containsMatchIn(url)

    private class Item(val name: String, val root: String, val height: Int, val width: Int?, val size: Long?, val seconds: Double?, val h264: Boolean) { val ext = FileTypes.extOf(name) }

    override suspend fun analyze(url: String): MediaAnalysis? {
        val item = ID.find(url)?.groupValues?.get(1) ?: return null
        val o = try { JSONObject(fetcher.text("$base/metadata/$item")) } catch (e: JSONException) { throw NovaException(ErrorKind.UNKNOWN, "Internet Archive yanıtı okunamadı.", cause = e) }
        val meta = o.optJSONObject("metadata") ?: throw NovaException(ErrorKind.NOT_FOUND)
        if (meta.str("access-restricted-item") == "true" || o.optBoolean("is_dark")) throw NovaException(ErrorKind.FORBIDDEN)
        val raw = o.optJSONArray("files")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty().filter { it.str("private") != "true" }
        val origin = raw.associate { it.optString("name") to it.str("original") }
        fun root(name: String): String { var n = name; repeat(4) { n = origin[n] ?: return n }; return n }
        val files = raw.map { f ->
            val name = f.optString("name")
            Item(name, root(name), f.num("height")?.toInt() ?: 0, f.num("width")?.toInt()?.takeIf { it > 0 }, f.num("size"), seconds(f.str("length")), "264" in f.optString("format"))
        }
        val title = meta.str("title") ?: item
        val videos = files.filter { it.ext in setOf("mp4", "mkv", "webm", "m4v", "mov", "avi") }
        val sources = if (videos.isNotEmpty()) group(videos).mapIndexed { i, g -> video(i, item, g, title) } else
            files.filter { it.ext == "mp3" }.ifEmpty { files.filter { it.ext in FileTypes.audio } }.mapIndexed { i, f ->
                VideoSource("ses$i", link(item, f.name), f.name.substringAfterLast('/').substringBeforeLast('.'), Transport.HTTP, listOf(Quality(0, sizeBytes = f.size, directUrl = link(item, f.name))), previewUrl = link(item, f.name))
            }
        if (sources.isEmpty()) return null
        val length = videos.maxOfOrNull { it.seconds ?: 0.0 }?.toLong()?.takeIf { it > 0 }
        val kind = when { videos.isEmpty() -> MediaKind.AUDIO; sources.size == 1 && (length ?: 0) > 40 * 60 -> MediaKind.MOVIE; else -> MediaKind.VIDEO }
        return MediaAnalysis(url, kind, title, displayName, meta.str("creator"), "$base/services/img/$item", length, sources, folder = Names.sanitize(title))
    }

    /** Aynı filmin ayrı ayrı yüklenmiş kalitelerini birleştirir; adı ya da süresi farklı olanlar (bölümler) ayrı kalır. */
    private fun group(files: List<Item>): List<List<Item>> {
        val groups = mutableListOf<MutableList<Item>>()
        for (g in files.groupBy { it.root }.values) {
            val same = groups.firstOrNull { o -> stem(o[0].root) == stem(g[0].root) && kotlin.math.abs((o[0].seconds ?: -9.0) - (g[0].seconds ?: 9.0)) < 3 }
            if (same != null) same += g else groups += g.toMutableList()
        }
        return groups
    }

    private fun video(i: Int, item: String, files: List<Item>, title: String): VideoSource {
        val qualities = files.groupBy { it.height }.map { (_, same) ->
            // Telefonda her yerde açılan MP4 yeğlenir; ham MKV çoğunlukla kat kat büyüktür.
            val f = same.filter { it.ext == "mp4" }.ifEmpty { same }.maxBy { it.size ?: 0 }
            Quality(f.height, f.width, codec = if (f.h264) Manifests.codecName("avc1") else null, sizeBytes = f.size, sizeIsEstimate = false, directUrl = link(item, f.name))
        }.sortedByDescending { it.height }
        val label = files[0].root.substringAfterLast('/').substringBeforeLast('.').ifBlank { title }
        return VideoSource("v$i", qualities[0].directUrl!!, label, Transport.HTTP, qualities, hasAudioOnly = true, previewUrl = qualities.last().directUrl)
    }

    private fun link(item: String, name: String) = "$base/download".toHttpUrl().newBuilder().addPathSegment(item).addPathSegments(name).build().toString()
    private fun seconds(s: String?): Double? = s?.split(':')?.map { it.toDoubleOrNull() ?: return null }?.fold(0.0) { a, b -> a * 60 + b }
    private fun stem(name: String) = name.substringBeforeLast('.').lowercase().replace(VARIANT, "").replace(Regex("[^\\p{L}\\d]"), "")

    private companion object {
        val ID = Regex("archive\\.org/(?:details|download|embed)/([\\w.-]+)")
        val VARIANT = Regex("\\d{3,4}p|512kb|dvd\\d*|ps3|psp|iphone|ipod|ipad|[xh]\\.?26[45]|bluray|\\bhd\\b")
    }
}
