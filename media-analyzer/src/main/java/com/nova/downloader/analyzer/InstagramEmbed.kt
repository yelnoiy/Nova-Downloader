package com.nova.downloader.analyzer

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup

data class InstagramItem(val video: String?, val image: String?, val width: Int?, val height: Int?, val isVideo: Boolean, /** Listelerde gösterilecek küçük boy. */ val thumb: String? = null)
data class InstagramPost(val author: String?, val caption: String?, val items: List<InstagramItem>, /** Çoklu gönderinin yalnızca ilk öğesi okunabildiyse true. */ val partial: Boolean = false) {
    /** Sayfa videonun yalnızca kapak görselini verdiyse gönderi eksiktir. */
    val complete get() = !partial && items.isNotEmpty() && items.none { it.isVideo && it.video == null }
}

/** Instagram'ın gömme sayfasını ve gönderinin kendi sayfasını okur; ikisi de herkese açık gönderilerde oturum istemez. */
object InstagramEmbed {
    private val CODE = Regex("instagram\\.com/(?:[\\w.]+/)?(?:p|reels?|tv)/([\\w-]+)")
    /** "Paylaş" bağlantısındaki kod gönderinin kodu değildir; asıl adrese yönlendirir. */
    fun isShareLink(url: String) = "instagram.com/share/" in url
    fun code(url: String): String? = if (isShareLink(url)) null else CODE.find(url)?.groupValues?.get(1)?.takeIf { it != "audio" }
    private const val THUMB = 480
    private val SHRUNK = Regex("[_=][sp]\\d+x\\d+")
    fun isVideoLink(url: String) = Regex("/(reels?|tv)/").containsMatchIn(url)

    /** [code] verilirse gönderinin kendi sayfasında yalnızca o gönderi aranır; sayfada başka gönderiler de bulunur. */
    fun parse(html: String, code: String? = null): InstagramPost? = fromJson(html) ?: fromMarkup(html) ?: fromPage(html, code)

    private fun fromPage(html: String, code: String?): InstagramPost? {
        if ("image_versions2" !in html) return null
        return Jsoup.parse(html).select("script[type=application/json]").asSequence().map { it.data() }.filter { "image_versions2" in it && (code == null || code in it) }
            .firstNotNullOfOrNull { t -> read(t)?.let { media(it, code, 0) } }?.let { m ->
                val children = m.optJSONArray("carousel_media")?.let { a -> List(a.length()) { a.optJSONObject(it) }.filterNotNull() }.orEmpty()
                InstagramPost(m.optJSONObject("user")?.text("username"), m.optJSONObject("caption")?.text("text"), children.ifEmpty { listOf(m) }.mapNotNull(::pageItem)).takeIf { it.items.isNotEmpty() }
            }
    }

    private fun media(o: Any?, code: String?, depth: Int): JSONObject? {
        if (depth > 40) return null
        if (o is JSONArray) return (0 until o.length()).firstNotNullOfOrNull { media(o.opt(it), code, depth + 1) }
        if (o !is JSONObject) return null
        if (o.has("image_versions2") && o.text("code").let { it != null && (code == null || it == code) }) return o
        return o.keys().asSequence().firstNotNullOfOrNull { media(o.opt(it), code, depth + 1) }
    }

    private fun pageItem(n: JSONObject): InstagramItem? {
        fun list(a: JSONArray?) = a?.let { List(it.length()) { i -> it.optJSONObject(i) }.filterNotNull() }.orEmpty().filter { it.text("url") != null }
        val images = list(n.optJSONObject("image_versions2")?.optJSONArray("candidates"))
        // Boyut yazmıyorsa adresinde küçültme işareti (s640x640) bulunmayan ilk görsel özgün boydur.
        val image = images.filter { it.optInt("width") > 0 }.maxByOrNull { it.optInt("width") } ?: images.firstOrNull { !SHRUNK.containsMatchIn(it.text("url")!!) } ?: images.firstOrNull()
        val videos = list(n.optJSONArray("video_versions"))
        val video = videos.maxByOrNull { it.optInt("width") }?.text("url")
        if (image == null && video == null) return null
        val w = n.optInt("original_width").takeIf { it > 0 }; val h = n.optInt("original_height").takeIf { it > 0 }
        return InstagramItem(video, image?.text("url"), w, h, video != null || n.optInt("media_type") == 2 || n.has("video_dash_manifest") && !n.isNull("video_dash_manifest"),
            images.firstOrNull { it.optInt("width") in THUMB..720 }?.text("url") ?: images.firstOrNull { "480x480" in it.text("url")!! }?.text("url"))
    }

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
        val sizes = n.optJSONArray("display_resources")?.let { a -> List(a.length()) { a.optJSONObject(it) }.filterNotNull() }.orEmpty()
        val best = sizes.maxByOrNull { it.optInt("config_width") }?.text("src")
        val image = best ?: n.text("display_url")
        if (video == null && image == null) return null
        val size = n.optJSONObject("dimensions")
        return InstagramItem(video, image, size?.optInt("width")?.takeIf { it > 0 }, size?.optInt("height")?.takeIf { it > 0 }, video != null || n.optBoolean("is_video"),
            sizes.filter { it.optInt("config_width") >= THUMB }.minByOrNull { it.optInt("config_width") }?.text("src"))
    }

    private fun fromMarkup(html: String): InstagramPost? {
        val doc = Jsoup.parse(html, "https://www.instagram.com/")
        val shown = doc.selectFirst("img.EmbeddedMediaImage")
        val image = shown?.let { i -> HtmlParser.largest(i.attr("srcset"))?.first ?: i.attr("src") }?.takeIf { it.isNotBlank() }
        val video = doc.selectFirst("video[src^=http]")?.attr("src")
        if (image == null && video == null) return null
        val type = doc.selectFirst("[data-media-type]")?.attr("data-media-type").orEmpty()
        return InstagramPost(doc.selectFirst(".UsernameText")?.text(), null, listOf(InstagramItem(video, image, null, null, video != null || type == "GraphVideo",
            shown?.let { i -> HtmlParser.candidates(i.attr("srcset")).filter { it.second >= THUMB }.minByOrNull { it.second }?.first })), partial = type == "GraphSidecar")
    }

    private fun JSONObject.text(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() }
}
