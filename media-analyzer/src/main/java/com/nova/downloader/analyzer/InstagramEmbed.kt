package com.nova.downloader.analyzer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup

data class InstagramItem(val video: String?, val image: String?, val width: Int?, val height: Int?, val isVideo: Boolean)
data class InstagramPost(val author: String?, val caption: String?, val items: List<InstagramItem>) {
    /** Sayfa videonun yalnızca kapak görselini verdiyse gönderi eksiktir. */
    val complete get() = items.isNotEmpty() && items.none { it.isVideo && it.video == null }
}

/** Instagram'ın başka sitelere gömülmek üzere herkese, oturumsuz sunduğu gönderi sayfasını okur. */
object InstagramEmbed {
    private val CODE = Regex("instagram\\.com/(?:[\\w.]+/)?(?:p|reels?|tv)/([\\w-]+)")
    fun code(url: String): String? = CODE.find(url)?.groupValues?.get(1)?.takeIf { it != "audio" }
    fun isVideoLink(url: String) = Regex("/(reels?|tv)/").containsMatchIn(url)

    fun parse(html: String): InstagramPost? = fromJson(html) ?: fromMarkup(html)

    private fun fromJson(html: String): InstagramPost? {
        for (mark in listOf("\"contextJSON\":", "__additionalDataLoaded(")) {
            var at = html.indexOf(mark)
            while (at >= 0) {
                val start = if (mark[0] == '"') at + mark.length else html.indexOf('{', at)
                val media = if (start < 0) null else read(html.substring(start))?.let { find(it, 0) }
                media?.let(::post)?.takeIf { it.items.isNotEmpty() }?.let { return it }
                at = html.indexOf(mark, at + 1)
            }
        }
        return null
    }

    /** Değer doğrudan nesne ya da nesneyi içeren kaçışlı metin olabilir. */
    private fun read(text: String): JSONObject? = try {
        when (val v = JSONTokener(text).nextValue()) { is JSONObject -> v; is String -> JSONObject(v); else -> null }
    } catch (e: JSONException) { null }

    private fun find(o: Any?, depth: Int): JSONObject? {
        if (depth > 8) return null
        if (o is JSONArray) return (0 until o.length()).firstNotNullOfOrNull { find(o.opt(it), depth + 1) }
        if (o !is JSONObject) return null
        for (k in listOf("shortcode_media", "xdt_shortcode_media")) o.optJSONObject(k)?.let { return it }
        return o.keys().asSequence().firstNotNullOfOrNull { find(o.opt(it), depth + 1) }
    }

    private fun post(m: JSONObject): InstagramPost {
        fun edges(k: String) = m.optJSONObject(k)?.optJSONArray("edges")?.let { a -> List(a.length()) { a.optJSONObject(it)?.optJSONObject("node") }.filterNotNull() }.orEmpty()
        return InstagramPost(
            m.optJSONObject("owner")?.text("username"), edges("edge_media_to_caption").firstOrNull()?.text("text"),
            edges("edge_sidecar_to_children").ifEmpty { listOf(m) }.mapNotNull(::item)
        )
    }

    private fun item(n: JSONObject): InstagramItem? {
        val video = n.text("video_url")
        val best = n.optJSONArray("display_resources")?.let { a -> List(a.length()) { a.optJSONObject(it) }.filterNotNull() }.orEmpty().maxByOrNull { it.optInt("config_width") }?.text("src")
        val image = best ?: n.text("display_url")
        if (video == null && image == null) return null
        val size = n.optJSONObject("dimensions")
        return InstagramItem(video, image, size?.optInt("width")?.takeIf { it > 0 }, size?.optInt("height")?.takeIf { it > 0 }, video != null || n.optBoolean("is_video"))
    }

    private fun fromMarkup(html: String): InstagramPost? {
        val doc = Jsoup.parse(html, "https://www.instagram.com/")
        val image = doc.selectFirst("img.EmbeddedMediaImage")?.let { i -> HtmlParser.largest(i.attr("srcset"))?.first ?: i.attr("src") }?.takeIf { it.isNotBlank() }
        val video = doc.selectFirst("video[src^=http]")?.attr("src")
        if (image == null && video == null) return null
        val type = doc.selectFirst("[data-media-type]")?.attr("data-media-type").orEmpty()
        return InstagramPost(doc.selectFirst(".UsernameText")?.text(), null, listOf(InstagramItem(video, image, null, null, video != null || type == "GraphVideo")))
    }

    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() }
}
