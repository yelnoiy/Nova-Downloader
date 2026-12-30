package com.nova.downloader.adapters

import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.ImageItem
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.YoutubePosts
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * YouTube kanallarının topluluk gönderileri: tek ya da çok fotoğraf, fotoğraflı anket. Gönderiye video eklendiyse [video] ile o video okunur.
 * Bilgi, sayfanın içindeki ytInitialData verisinden alınır; giriş gerekmez.
 */
class YoutubePostAdapter(private val fetcher: PageFetcher, private val video: PlatformAdapter? = null, private val base: String = "https://www.youtube.com") : ImageAdapter("youtube-post", "YouTube gönderisi", "youtube.com") {
    override val priority = 60
    override val exclusive = true
    override fun matches(url: String) = YoutubePosts.id(url) != null

    override suspend fun analyze(url: String): MediaAnalysis? {
        val id = YoutubePosts.id(url) ?: return null
        val post = post(fetcher.text("$base/post/$id", HEADERS), id) ?: throw NovaException(ErrorKind.UNKNOWN, "YouTube gönderisi okunamadı. Yalnızca kanal üyelerine açık olabilir.")
        val extra = post.optJSONObject("backstageAttachment") ?: throw NovaException(ErrorKind.NO_MEDIA)
        extra.optJSONObject("videoRenderer")?.str("videoId")?.let { v -> return (video ?: return null).analyze("https://www.youtube.com/watch?v=$v") }
        val author = post.optJSONObject("authorText")?.let(::text)
        val title = post.optJSONObject("contentText")?.let(::text)?.replace(MARKS, "")?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.let(::short) ?: "${author ?: "YouTube"} gönderisi"
        return result(url, title, author, pictures(extra).mapNotNull(::image)) ?: throw NovaException(ErrorKind.NO_MEDIA)
    }

    /** Başkasının gönderisini paylaşan gönderide fotoğraflar asıl gönderidedir. */
    private fun post(html: String, id: String): JSONObject? {
        val at = html.indexOf(DATA).takeIf { it >= 0 } ?: return null
        val data = try { JSONTokener(html.substring(at + DATA.length)).nextValue() } catch (e: JSONException) { return null }
        val shared = find(data, "sharedPostRenderer") { it.str("postId") == id }
        return find(shared ?: data, "backstagePostRenderer") { shared != null || it.str("postId") == id }
    }

    private fun find(o: Any?, key: String, good: (JSONObject) -> Boolean): JSONObject? = when (o) {
        is JSONArray -> (0 until o.length()).firstNotNullOfOrNull { find(o.opt(it), key, good) }
        is JSONObject -> o.optJSONObject(key)?.takeIf(good) ?: o.keys().asSequence().firstNotNullOfOrNull { find(o.opt(it), key, good) }
        else -> null
    }

    private fun pictures(extra: JSONObject): List<JSONObject> {
        val many = extra.optJSONObject("postMultiImageRenderer")?.optJSONArray("images")?.objects()?.mapNotNull { it.optJSONObject("backstageImageRenderer") }
        return (many ?: listOfNotNull(extra.optJSONObject("backstageImageRenderer")) + extra.optJSONObject("pollRenderer")?.optJSONArray("choices")?.objects().orEmpty()).mapNotNull { it.optJSONObject("image") }
    }

    /** Sayfadaki boylar en çok 1000 pikseldir ve kareye kırpılmış olabilir; adresin sonundaki boy eki "=s0" yapılınca özgün dosya gelir. */
    private fun image(o: JSONObject): ImageItem? {
        val sizes = o.optJSONArray("thumbnails")?.objects().orEmpty().mapNotNull { t -> t.str("url")?.let { (if (it.startsWith("//")) "https:$it" else it) to (t.num("width") ?: 0) } }
        val best = sizes.maxByOrNull { it.second }?.first ?: return null
        return ImageItem(best.substringBefore('=') + "=s0", sizes.firstOrNull { it.second >= 400 }?.first ?: best)
    }

    private fun text(o: JSONObject): String = o.str("simpleText") ?: o.optJSONArray("runs")?.objects().orEmpty().joinToString("") { it.optString("text") }

    /** Yarım kalan emoji dosya adını bozmasın. */
    private fun short(s: String) = s.take(80).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }.trim()

    private companion object {
        const val DATA = "ytInitialData = "
        /** Etiketlenen kanal adlarının çevresindeki görünmez yön işaretleri. */
        val MARKS = Regex("[\\u202A-\\u202E\\u2066-\\u2069]")
        // Telefon tarayıcısı adıyla gelen istek, verisi farklı biçimde duran mobil siteye yönlenir. Çerez, izin sorma sayfasını önler.
        val HEADERS = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36", "Cookie" to "SOCS=CAI")
    }
}
