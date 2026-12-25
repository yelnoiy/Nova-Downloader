package com.nova.downloader.analyzer

import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.Urls
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

data class FoundVideo(val url: String, val label: String?, val height: Int?, val poster: String?, /** Aynı oynatıcı listesindeki kaynaklar aynı değeri taşır. */ val group: Int = -1)

data class HtmlMedia(
    val title: String, val description: String?, val thumbnail: String?, val movie: Boolean,
    val videos: List<FoundVideo>, val manifests: List<String>, val images: List<ImageItem>, val frames: List<String>, val subtitles: List<String>,
    val player: Boolean = false
)

/** Bir web sayfasının HTML'inden video, yayın listesi ve görselleri çıkarır. */
object HtmlParser {
    fun parse(html: String, base: String): HtmlMedia {
        val doc = Jsoup.parse(html, base)
        val poster = meta(doc, "og:image") ?: meta(doc, "twitter:image")
        val videos = LinkedHashMap<String, FoundVideo>()
        val manifests = LinkedHashSet<String>()
        fun add(raw: String, label: String? = null, height: Int? = null, image: String? = poster, group: Int = -1) {
            val url = absolute(base, raw) ?: return
            when (FileTypes.extOf(url)) {
                in FileTypes.manifest -> manifests += url
                in FileTypes.video -> videos[url] = videos[url]?.let { if (it.height == null) it.copy(height = height, group = group) else it } ?: FoundVideo(url, label, height, image, group)
            }
        }
        doc.select("video").forEach { v ->
            val image = v.absUrl("poster").ifEmpty { poster }
            (listOf(v) + v.select("source")).forEach { s ->
                val src = s.attr("src").ifEmpty { s.attr("data-src") }
                if (src.isEmpty() || src.startsWith("blob:")) return@forEach
                val hint = listOf("size", "res", "label", "title", "data-quality").map { s.attr(it) }.firstOrNull { HEIGHT.containsMatchIn(it) }
                val height = hint?.let { HEIGHT.find(it)!!.groupValues[1].toInt() }
                val url = absolute(base, src) ?: return@forEach
                // Uzantısız adresleri de kabul et: <video> etiketi zaten video olduğunu söylüyor.
                if (FileTypes.extOf(url) in FileTypes.manifest) manifests += url else videos.getOrPut(url) { FoundVideo(url, hint, height, image) }
            }
        }
        listOf("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream").forEach { k -> meta(doc, k)?.let { add(it) } }
        doc.select("a[href]").forEach { add(it.attr("href"), it.text().take(60).ifBlank { null }) }
        // Oynatıcı ayarları çoğunlukla betiklerin içindedir; kaçışlı "\/" biçimi düzeltilir.
        // Bazı oynatıcılar ayarı bir öğenin özniteliğinde JSON olarak taşır.
        val attributes = doc.allElements.flatMap { it.attributes() }.map { it.value.orEmpty() }.filter { it.length > 10 && it.trimStart()[0].let { c -> c == '{' || c == '[' } }
        val scripts = (doc.select("script").map { it.data() } + attributes).joinToString("\n").replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        // {"file":"/film.mp4","label":"720p"} gibi göreli adresler ve yanlarındaki kalite bilgisi.
        CONFIG_URL.findAll(scripts).forEach { m ->
            val end = scripts.indexOf('}', m.range.last).let { if (it < 0) scripts.length else it }.coerceAtMost(m.range.last + 160)
            add(m.groupValues[1], null, CONFIG_HEIGHT.find(scripts.substring(m.range.last, end))?.groupValues?.get(1)?.toInt(), group = scripts.lastIndexOf('[', m.range.first))
        }
        MEDIA_URL.findAll(scripts).forEach { add(it.value) }

        val movie = meta(doc, "og:type")?.let { it.startsWith("video.movie") || it.startsWith("video.episode") || it.startsWith("video.tv_show") } == true ||
            doc.select("script[type=application/ld+json]").any { MOVIE_LD.containsMatchIn(it.data()) }
        return HtmlMedia(
            title = (meta(doc, "og:title") ?: doc.title()).ifBlank { Urls.host(base) }, description = meta(doc, "og:description"),
            thumbnail = poster?.let { absolute(base, it) }, movie = movie,
            videos = videos.values.sortedBy { it.height == null }, manifests = manifests.toList(), images = images(doc, base),
            frames = doc.select("iframe[src]").map { it.absUrl("src") }.filter { Urls.isValid(it) }.distinct(),
            subtitles = doc.select("track[src]").map { it.absUrl("src") }.filter { it.isNotEmpty() },
            player = movie || doc.selectFirst("video, iframe[src], iframe[data-src]") != null || meta(doc, "og:type")?.startsWith("video") == true
        )
    }

    private fun images(doc: Document, base: String): List<ImageItem> {
        val found = LinkedHashMap<String, ImageItem>()
        fun add(best: String?, thumb: String?, w: Int? = null, h: Int? = null) {
            val url = best?.let { absolute(base, it) } ?: return
            if (JUNK.containsMatchIn(url) || FileTypes.extOf(url) == "svg") return
            val original = Originals.upgrade(url)
            found.getOrPut(original.substringBefore('#')) { ImageItem(original, thumb?.let { absolute(base, it) } ?: url, w, h, headers = mapOf("Referer" to base)) }
        }
        doc.select("img").forEach { img ->
            val w = img.attr("width").toIntOrNull(); val h = img.attr("height").toIntOrNull()
            if (w != null && w < 64 || h != null && h < 64) return@forEach
            val src = SOURCES.map { img.attr(it) }.firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
            val sets = (listOf(img) + (img.parent()?.takeIf { it.tagName() == "picture" }?.select("source") ?: emptyList()))
                .flatMap { listOf(it.attr("srcset"), it.attr("data-srcset")) }
            val largest = sets.mapNotNull(::largest).maxByOrNull { it.second }?.first
            val link = img.closest("a")?.attr("href")?.takeIf { FileTypes.extOf(it) in FileTypes.image }
            val full = listOf("data-full", "data-original", "data-large", "data-zoom-image", "data-large_image").map { img.attr(it) }.firstOrNull { it.isNotBlank() }
            val best = link ?: full ?: largest ?: src
            add(best, src ?: largest, w.takeIf { best == src }, h.takeIf { best == src })
        }
        doc.select("a[href]").forEach { a -> a.attr("href").takeIf { FileTypes.extOf(it) in FileTypes.image }?.let { add(it, null) } }
        doc.select("[style*=background-image]").forEach { e -> BACKGROUND.find(e.attr("style"))?.let { add(it.groupValues[1], null) } }
        meta(doc, "og:image")?.let { add(it, null) }
        return found.values.toList()
    }

    /** "a.jpg 320w, b.jpg 1280w" içinden en büyüğü. */
    internal fun largest(srcset: String): Pair<String, Double>? = candidates(srcset).maxByOrNull { it.second }
    internal fun candidates(srcset: String): List<Pair<String, Double>> = srcset.split(Regex(",\\s+|,(?=https?:)")).mapNotNull { part ->
        val p = part.trim().split(Regex("\\s+"))
        if (p[0].isEmpty() || p[0].startsWith("data:")) null else p[0] to (p.getOrNull(1)?.dropLast(1)?.toDoubleOrNull() ?: 1.0)
    }

    private fun meta(doc: Document, key: String): String? =
        doc.select("meta[property=$key], meta[name=$key]").firstOrNull()?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }

    private fun absolute(base: String, raw: String): String? =
        runCatching { java.net.URL(java.net.URL(base), raw.trim()).toString() }.getOrNull()?.takeIf { Urls.isValid(it) }

    private val SOURCES = listOf("data-src", "data-lazy-src", "data-original", "src")
    private val HEIGHT = Regex("(\\d{3,4})(?:p|\\b)")
    private val MEDIA_URL = Regex("(?:https?:)?//[^\\s\"'<>\\\\]+?\\.(?:m3u8|mpd|mp4|webm|mkv)(?:\\?[^\\s\"'<>\\\\]*)?")
    private val CONFIG_URL = Regex("[\"'](?:file|src|source|url|hls|video|videoUrl|contentUrl)[\"']?\\s*:\\s*[\"']([^\"'\\s<>]+?\\.(?:m3u8|mpd|mp4|webm|mkv)(?:\\?[^\"'\\s<>]*)?)[\"']")
    private val CONFIG_HEIGHT = Regex("[\"'](?:label|height|res|size)[\"']\\s*:\\s*[\"']?(\\d{3,4})")
    private val BACKGROUND = Regex("background-image\\s*:\\s*url\\([\"']?([^\"')]+)")
    private val JUNK = Regex("(sprite|/icons?/|favicon|emoji|spacer|blank\\.gif|pixel\\.gif|1x1)", RegexOption.IGNORE_CASE)
    private val MOVIE_LD = Regex("\"@type\"\\s*:\\s*\"(Movie|TVEpisode|TVSeries)\"")
}

/** Küçültülmüş görsel adreslerini sitelerin bilinen özgün boy adresine çevirir. */
object Originals {
    fun upgrade(url: String): String = when {
        Urls.hostIs(url, "pinimg.com") -> url.replace(Regex("pinimg\\.com/(\\d+x\\d*(_RS)?)/"), "pinimg.com/originals/")
        Urls.hostIs(url, "twimg.com") && "/media/" in url -> {
            val ext = Regex("[?&]format=(\\w+)").find(url)?.groupValues?.get(1) ?: FileTypes.extOf(url).ifEmpty { "jpg" }
            "${url.substringBefore('?').substringBeforeLast(".$ext")}?format=$ext&name=orig"
        }
        // preview.redd.it adresleri imzalıdır; i.redd.it aynı dosyanın özgün halidir.
        Urls.host(url) == "preview.redd.it" -> "https://i.redd.it/" + url.substringBefore('?').substringAfterLast('/').let { f -> Regex("-v0-(.+)$").find(f)?.groupValues?.get(1) ?: f }
        Urls.host(url) == "i.imgur.com" -> url.replace(Regex("/(\\w{7})[sbtmlgh]\\.(\\w+)"), "/$1.$2")
        else -> url
    }
}
