package com.nova.downloader.adapters

import com.nova.downloader.analyzer.HtmlParser
import com.nova.downloader.analyzer.Originals
import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.FileTypes
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.Names
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Section
import com.nova.downloader.core.Urls
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

abstract class ImageAdapter(override val id: String, override val displayName: String, private vararg val domains: String) : PlatformAdapter {
    override val section = Section.IMAGE
    override val priority = 45
    override fun matches(url: String) = Urls.hostIs(url, *domains)

    protected fun result(url: String, title: String, author: String?, images: List<ImageItem>): MediaAnalysis? {
        val unique = images.distinctBy { it.url }
        if (unique.isEmpty()) return null
        val folder = listOfNotNull(author, title).joinToString("/") { Names.sanitize(it) }
        return MediaAnalysis(url, if (unique.size > 1) MediaKind.GALLERY else MediaKind.IMAGE, title.ifBlank { displayName }, displayName, author, unique[0].thumbUrl, images = unique, folder = folder)
    }
    protected fun json(text: String) = try { JSONObject(text) } catch (e: JSONException) { throw NovaException(ErrorKind.UNKNOWN, "$displayName yanıtı okunamadı.", cause = e) }
    protected fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    protected fun JSONArray.objects() = List(length()) { optJSONObject(it) }.filterNotNull()
}

/** Reddit gönderilerinin herkese açık .json görünümü. Video gönderilerinde null döner ve video adaptörü devreye girer. */
class RedditAdapter(private val fetcher: PageFetcher, private val base: String = "https://www.reddit.com") : ImageAdapter("reddit", "Reddit", "reddit.com") {
    override val loginUrl = "https://www.reddit.com/login"
    override suspend fun analyze(url: String): MediaAnalysis? {
        val path = Regex("(/r/[^/]+)?/comments/\\w+").find(url)?.value ?: return null
        val text = fetcher.text("$base$path.json?raw_json=1")
        val post = try { JSONArray(text).getJSONObject(0).getJSONObject("data").getJSONArray("children").getJSONObject(0).getJSONObject("data") }
        catch (e: JSONException) { throw NovaException(ErrorKind.UNKNOWN, "Reddit yanıtı okunamadı.", cause = e) }
        val meta = post.optJSONObject("media_metadata")
        val gallery = post.optJSONObject("gallery_data")?.optJSONArray("items")?.objects().orEmpty().mapNotNull { g ->
            val m = meta?.optJSONObject(g.optString("media_id")) ?: return@mapNotNull null
            val s = m.optJSONObject("s") ?: return@mapNotNull null
            val raw = s.str("gif") ?: s.str("u") ?: return@mapNotNull null
            ImageItem(Originals.upgrade(raw), m.optJSONArray("p")?.objects()?.lastOrNull { it.optInt("x") <= 640 }?.str("u") ?: raw, s.num("x")?.toInt(), s.num("y")?.toInt())
        }
        val single = post.str("url_overridden_by_dest")?.takeIf { FileTypes.extOf(it) in FileTypes.image }?.let { u ->
            val src = post.optJSONObject("preview")?.optJSONArray("images")?.optJSONObject(0)?.optJSONObject("source")
            ImageItem(u, src?.str("url") ?: u, src?.num("width")?.toInt(), src?.num("height")?.toInt())
        }
        return result(url, post.optString("title"), post.str("author"), gallery.ifEmpty { listOfNotNull(single) })
    }
}

/** DeviantArt'ın resmî oEmbed hizmeti. */
class DeviantArtAdapter(private val fetcher: PageFetcher, private val base: String = "https://backend.deviantart.com") : ImageAdapter("deviantart", "DeviantArt", "deviantart.com", "fav.me") {
    override suspend fun analyze(url: String): MediaAnalysis? {
        val o = json(fetcher.text("$base/oembed?format=json&url=${enc(url)}"))
        val image = o.str("fullsize_url") ?: o.str("url")?.takeIf { o.optString("type") == "photo" } ?: return null
        return result(url, o.optString("title"), o.str("author_name"), listOf(ImageItem(image, o.str("thumbnail_url") ?: image, o.num("width")?.toInt(), o.num("height")?.toInt())))
    }
}

class ArtStationAdapter(private val fetcher: PageFetcher, private val base: String = "https://www.artstation.com") : ImageAdapter("artstation", "ArtStation", "artstation.com") {
    override suspend fun analyze(url: String): MediaAnalysis? {
        val hash = Regex("/(?:artwork|projects)/(\\w+)").find(url)?.groupValues?.get(1) ?: return null
        val o = json(fetcher.text("$base/projects/$hash.json"))
        val images = o.optJSONArray("assets")?.objects().orEmpty().filter { it.optString("asset_type") == "image" }.mapNotNull { a ->
            a.str("image_url")?.let { ImageItem(it, it, a.num("width")?.toInt(), a.num("height")?.toInt()) }
        }
        return result(url, o.optString("title"), o.optJSONObject("user")?.str("full_name"), images)
    }
}

/** Flickr'ın resmî oEmbed hizmeti. Sahibi izin vermediyse en büyük boy sunulmayabilir. */
class FlickrAdapter(private val fetcher: PageFetcher, private val base: String = "https://www.flickr.com") : ImageAdapter("flickr", "Flickr", "flickr.com", "flic.kr") {
    override suspend fun analyze(url: String): MediaAnalysis? {
        val o = json(fetcher.text("$base/services/oembed/?format=json&maxwidth=10000&maxheight=10000&url=${enc(url)}"))
        val image = o.str("url")?.takeIf { o.optString("type") == "photo" } ?: return null
        return result(url, o.optString("title"), o.str("author_name"), listOf(ImageItem(image, o.str("thumbnail_url") ?: image, o.num("width")?.toInt(), o.num("height")?.toInt())))
    }
}

/** Tumblr bloglarının herkese açık okuma arayüzü. */
class TumblrAdapter(private val fetcher: PageFetcher, private val base: String? = null) : ImageAdapter("tumblr", "Tumblr", "tumblr.com") {
    override suspend fun analyze(url: String): MediaAnalysis? {
        val post = Regex("/(?:post/|image/)?(\\d{6,})").find(url.substringAfter("tumblr.com"))?.groupValues?.get(1) ?: return null
        val blog = Urls.host(url).removeSuffix(".tumblr.com").takeIf { it != "tumblr.com" } ?: url.substringAfter("tumblr.com/").removePrefix("blog/view/").removePrefix("@").substringBefore('/')
        if (!Regex("[\\w-]+").matches(blog)) return null
        val text = fetcher.text("${base ?: "https://$blog.tumblr.com"}/api/read/json?id=$post")
        val o = json(text.substringAfter("var tumblr_api_read = ").trim().trimEnd(';')).optJSONArray("posts")?.optJSONObject(0) ?: return null
        val photos = o.optJSONArray("photos")?.objects().orEmpty().ifEmpty { listOf(o) }.mapNotNull { p ->
            p.str("photo-url-1280")?.let { ImageItem(it, p.str("photo-url-500") ?: it, p.num("width")?.toInt(), p.num("height")?.toInt()) }
        }
        val inline = listOf("photo-caption", "regular-body").mapNotNull { o.str(it) }.flatMap { HtmlParser.parse(it, url).images }
        val title = Jsoup.parse(o.str("regular-title") ?: o.str("slug")?.replace('-', ' ') ?: "Tumblr $post").text()
        return result(url, title, blog, photos + inline)
    }
}

class PinterestAdapter(private val fetcher: PageFetcher) : ImageAdapter("pinterest", "Pinterest", "pinterest.com", "pin.it") {
    override suspend fun analyze(url: String): MediaAnalysis? {
        val page = fetcher.open(url)
        val html = page.text ?: return null
        val meta = HtmlParser.parse(html, page.url)
        val main = meta.thumbnail?.takeIf { Urls.hostIs(it, "pinimg.com") } ?: return null
        val original = Originals.upgrade(main)
        // Özgün dosyanın uzantısı küçük halinden farklı olabilir; sayfadaki gerçek adres tercih edilir.
        val stem = original.substringBeforeLast('.')
        val listed = Regex("https://i\\.pinimg\\.com/originals/[\\w/]+\\.\\w+").findAll(html.replace("\\/", "/")).map { it.value }.firstOrNull { it.startsWith(stem) }
        return result(url, meta.title, null, listOf(ImageItem(listed ?: original, main)))
    }
}

class InstagramImageAdapter(private val fetcher: PageFetcher, private val base: String = "https://www.instagram.com") : ImageAdapter("instagram", "Instagram", "instagram.com") {
    override val needsLogin = true
    override val loginUrl = "https://www.instagram.com/accounts/login/"
    override suspend fun analyze(url: String): MediaAnalysis? {
        val code = Regex("/p/([\\w-]+)").find(url)?.groupValues?.get(1) ?: return null
        val html = fetcher.text("$base/p/$code/embed/captioned/")
        val doc = Jsoup.parse(html, base)
        val image = doc.selectFirst("img.EmbeddedMediaImage") ?: throw NovaException(ErrorKind.LOGIN_REQUIRED)
        val src = HtmlParser.parse(image.outerHtml(), base).images.firstOrNull() ?: return null
        val author = doc.selectFirst(".UsernameText")?.text()
        return result(url, "Instagram $code", author, listOf(src.copy(headers = emptyMap())))
    }
}

/** Tekli Imgur görselleri. Albümler API anahtarı istediği için yalnızca sayfada görünenler genel yöntemle alınır. */
class ImgurAdapter(private val fetcher: PageFetcher) : ImageAdapter("imgur", "Imgur (tekli görsel)", "imgur.com") {
    override fun matches(url: String) = Urls.host(url) in setOf("imgur.com", "m.imgur.com") && Regex("imgur\\.com/(\\w{5,8})/?$").containsMatchIn(url.substringBefore('?'))
    override suspend fun analyze(url: String): MediaAnalysis? {
        val id = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        val link = "https://i.imgur.com/$id.jpg"
        val page = fetcher.open(link)
        if (!page.mime.startsWith("image/")) return null
        val ext = FileTypes.extForMime(page.mime) ?: "jpg"
        return result(url, "Imgur $id", null, listOf(ImageItem("https://i.imgur.com/$id.$ext", link, sizeBytes = page.size)))
    }
}
