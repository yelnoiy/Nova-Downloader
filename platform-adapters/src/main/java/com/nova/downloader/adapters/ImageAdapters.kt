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
import org.json.JSONTokener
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

/**
 * DeviantArt eser sayfası, kullanıcının dahili tarayıcıdaki oturumuyla okunur: oturum açıkken yetişkin işaretli eserler ve
 * sanatçının indirmeye açtığı özgün dosyalar da gelir. Sayfa okunamazsa resmî oEmbed hizmeti kullanılır.
 */
class DeviantArtAdapter(private val fetcher: PageFetcher, private val base: String = "https://backend.deviantart.com", private val site: String = SITE) : ImageAdapter("deviantart", "DeviantArt", "deviantart.com", "fav.me") {
    override val loginUrl = "$SITE/users/login"

    override suspend fun analyze(url: String): MediaAnalysis? {
        val page = try { fetcher.open(url.replace(Regex("^https?://(www\\.)?deviantart\\.com"), site)) } catch (e: NovaException) { null }
        val state = page?.text?.let(::state)
        val id = page?.let { ID.find(it.url)?.groupValues?.get(1) }
        val entities = state?.optJSONObject("@@entities")
        val art = entities?.optJSONObject("deviation")?.optJSONObject(id.orEmpty())
        return if (art != null) fromPage(url, id!!, art, entities, state.optJSONObject("@@publicSession")?.optBoolean("isLoggedIn") == true) else oembed(url)
    }

    private suspend fun fromPage(url: String, id: String, art: JSONObject, entities: JSONObject, signedIn: Boolean): MediaAnalysis? {
        val reasons = art.optJSONArray("blockReasons")?.toString().orEmpty()
        if (art.optBoolean("isBlocked") || "mature" in reasons) throw NovaException(ErrorKind.LOGIN_REQUIRED, when {
            !signedIn -> "Bu DeviantArt eseri giriş istiyor. Giriş yapıp yeniden dene."
            art.optBoolean("isMature") -> "DeviantArt bu yetişkin işaretli eseri hesabında gizliyor. DeviantArt ayarlarından yetişkin içeriği açıp yeniden dene."
            else -> "Bu DeviantArt eseri hesabına açık değil; sanatçı yalnızca belirli kişilere açmış olabilir."
        })
        // Videolar ve yazılar görsel değildir.
        if (art.optString("type") != "image") return null
        val more = entities.optJSONObject("deviationExtended")?.optJSONObject(id)
        val shown = art.optJSONObject("media")?.let(::largest)
        // Sanatçının indirmeye açtığı dosya yalnızca oturumla iner; adres oturumsuz ziyaretçiye de yazılır ama 404 döner.
        val original = more?.optJSONObject("download")?.takeIf { signedIn && it.optInt("width") > (shown?.width ?: 0) }?.let { d -> d.str("url")?.let { ImageItem(it, shown?.thumbUrl ?: it, d.num("width")?.toInt(), d.num("height")?.toInt(), headers = mapOf("Referer" to "$SITE/")) } }
            ?.takeIf { opens(it) }
        val others = more?.optJSONArray("additionalMedia")?.objects().orEmpty().mapNotNull { it.optJSONObject("media")?.let(::largest) }
        val author = entities.optJSONObject("user")?.optJSONObject(art.optString("author"))?.str("username")
        return result(url, art.optString("title"), author, listOfNotNull(original ?: shown) + others)
    }

    private suspend fun opens(i: ImageItem) = try { fetcher.open(i.url, i.headers).mime.let { "html" !in it } } catch (e: NovaException) { false }

    /** Sayfanın kendisinin gösterdiği boylardan en büyüğü. */
    private fun largest(media: JSONObject): ImageItem? {
        val root = media.str("baseUri") ?: return null
        val tokens = media.optJSONArray("token")
        val sizes = media.optJSONArray("types")?.objects().orEmpty().flatMap { t -> (listOf(t) + t.optJSONArray("ss")?.objects().orEmpty()).map { t to it } }
        fun address(type: JSONObject, size: JSONObject): String {
            val token = tokens?.let { it.optString(type.optInt("r").coerceAtMost(it.length() - 1)) }.orEmpty()
            val file = size.str("b") ?: (root + size.str("c").orEmpty().replace("<prettyName>", media.optString("prettyName")))
            return if (token.isEmpty()) file else "$file?token=$token"
        }
        fun width(p: Pair<JSONObject, JSONObject>) = p.second.optInt("w")
        val best = sizes.filter { it.first.optString("t") in setOf("fullview", "gif") }.maxByOrNull(::width) ?: sizes.maxByOrNull(::width) ?: return null
        val small = sizes.filter { width(it) in 250..700 }.maxByOrNull(::width) ?: best
        return ImageItem(address(best.first, best.second), address(small.first, small.second), best.second.num("w")?.toInt(), best.second.num("h")?.toInt())
    }

    private suspend fun oembed(url: String): MediaAnalysis? {
        val o = json(fetcher.text("$base/oembed?format=json&url=${enc(url)}"))
        val image = o.str("fullsize_url") ?: o.str("url")?.takeIf { o.optString("type") == "photo" } ?: return null
        return result(url, o.optString("title"), o.str("author_name"), listOf(ImageItem(image, o.str("thumbnail_url") ?: image, o.num("width")?.toInt(), o.num("height")?.toInt())))
    }

    private companion object {
        const val SITE = "https://www.deviantart.com"
        val ID = Regex("/art/(?:[^/?#]*-)?(\\d+)(?:[/?#]|$)")
        /** Sayfa verisi, JSON.parse'a verilen kaçışlı bir metin olarak yazılıdır. */
        fun state(html: String): JSONObject? {
            val mark = html.indexOf("window.__INITIAL_STATE__").takeIf { it >= 0 } ?: return null
            val quote = html.indexOf("JSON.parse(\"", mark).takeIf { it >= 0 } ?: return null
            return try { JSONObject(JSONTokener(html.substring(quote + 11)).nextValue() as String) } catch (e: JSONException) { null } catch (e: ClassCastException) { null }
        }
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
