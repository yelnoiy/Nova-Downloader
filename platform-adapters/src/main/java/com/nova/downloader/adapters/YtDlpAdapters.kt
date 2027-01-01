package com.nova.downloader.adapters

import com.nova.downloader.analyzer.Manifests
import com.nova.downloader.analyzer.PageFetcher
import com.nova.downloader.core.ErrorKind
import com.nova.downloader.core.MediaAnalysis
import com.nova.downloader.core.MediaKind
import com.nova.downloader.core.NovaException
import com.nova.downloader.core.PlatformAdapter
import com.nova.downloader.core.Quality
import com.nova.downloader.core.Section
import com.nova.downloader.core.SubtitleTrack
import com.nova.downloader.core.Transport
import com.nova.downloader.core.Urls
import com.nova.downloader.core.VideoSource
import com.nova.downloader.core.YoutubePosts
import com.nova.downloader.engine.CookieFile
import com.nova.downloader.engine.InfoCache
import com.nova.downloader.engine.YtDlp
import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** yt-dlp ile okunan bir video sitesi. */
class VideoSiteAdapter(
    override val id: String, override val displayName: String, private val domains: List<String>,
    private val yt: YtDlp, private val cookies: CookieFile, private val infos: InfoCache,
    override val needsLogin: Boolean = false, override val loginUrl: String? = null, override val priority: Int = 50,
    /** Sitenin herkese açık oEmbed adresi: videonun adını ve kapağını hemen verir. */
    private val oembed: String? = null, private val fetcher: PageFetcher? = null
) : PlatformAdapter {
    override val section = Section.VIDEO
    /** Alan adı listesi boşsa her adresi dener (genel yöntem). */
    override fun matches(url: String) = domains.isEmpty() || Urls.hostIs(url, *domains.toTypedArray()) && !(id == "youtube" && YoutubePosts.id(url) != null)

    override suspend fun preview(url: String): MediaAnalysis? {
        if (oembed == null || fetcher == null) return null
        val o = JSONObject(fetcher.text(oembed + URLEncoder.encode(url, "UTF-8"), mapOf("Cookie" to "")))
        // Oynatma listesi ve kanal adreslerinde tek bir video yoktur.
        if (o.str("type") != "video" || "/playlist" in url) return null
        val portrait = "/shorts/" in url || (o.num("height") ?: 0) > (o.num("width") ?: 0)
        return early(url, o.str("title") ?: "${o.str("author_name") ?: displayName} videosu", displayName, o.str("author_name"), o.str("thumbnail_url"), portrait)
    }

    override suspend fun analyze(url: String): MediaAnalysis? = infos.reading(url) { full(url) }

    private suspend fun full(url: String): MediaAnalysis? {
        // YouTube'un oynatıcı kodunu çözmek telefonda uzun sürer; önce ona gerek duymayan yol denenir. Oturum açıkken o yol yoktur.
        if (id == "youtube") {
            val quick = try { read(url, false) } catch (e: NovaException) { if (e.kind in setOf(ErrorKind.NETWORK, ErrorKind.TIMEOUT, ErrorKind.RATE_LIMITED)) throw e else null }
            val best = quick?.videos?.maxOfOrNull { v -> v.qualities.maxOfOrNull { it.height } ?: 0 } ?: 0
            // Yalnızca düşük kalite geldiyse eksik olabilir; tam okuma daha iyisini bulmazsa eldeki gösterilir.
            if (best > LOW || quick != null && quick.kind == MediaKind.AUDIO) return quick
            if (quick != null) return try { read(url, true) } catch (e: NovaException) { quick }
        }
        return read(url, true)
    }

    private suspend fun read(url: String, js: Boolean): MediaAnalysis {
        var loggedIn = false
        val out = cookies.use(url) { file ->
            loggedIn = file != null
            yt.run(url, js = js || loggedIn, args = buildList {
                add("--dump-single-json" to null); add("--no-playlist" to null); add("--playlist-items" to "1:20")
                add("--no-warnings" to null); add("--socket-timeout" to "20")
                file?.let { add("--cookies" to it.path) }
            })
        }
        val media = YtInfo.parse(out, url, displayName.takeIf { domains.isNotEmpty() })
        if (!loggedIn) YtInfo.entries(out).forEach { (e, item) -> if (!e.optBoolean("is_live")) infos.save(url, item, e.toString()) }
        return media
    }

    companion object {
        private const val LOW = 360

        /** Kaliteler okunmadan indirilebilecek sonuç. */
        fun early(url: String, title: String, platform: String, author: String?, thumbnail: String?, portrait: Boolean, headers: Map<String, String> = emptyMap()) = MediaAnalysis(
            url, MediaKind.VIDEO, title, platform, author, thumbnail,
            videos = listOf(VideoSource("ana", url, title, Transport.YTDLP, Manifests.upTo(portrait), hasAudioOnly = true, headers = headers))
        )

        fun all(yt: YtDlp, cookies: CookieFile, infos: InfoCache, fetcher: PageFetcher, ig: InstagramReader): List<PlatformAdapter> = VideoSiteAdapter("youtube", "YouTube", listOf("youtube.com", "youtu.be"), yt, cookies, infos, oembed = "https://www.youtube.com/oembed?format=json&url=", fetcher = fetcher).let { tube -> listOf(
            tube, YoutubePostAdapter(fetcher, tube),
            ArchiveAdapter(fetcher),
            InstagramAdapter(ig, Section.VIDEO, VideoSiteAdapter("instagram-ytdlp", "Instagram", listOf("instagram.com"), yt, cookies, infos)),
            VideoSiteAdapter("tiktok", "TikTok", listOf("tiktok.com"), yt, cookies, infos, oembed = "https://www.tiktok.com/oembed?url=", fetcher = fetcher),
            VideoSiteAdapter("facebook", "Facebook", listOf("facebook.com", "fb.watch"), yt, cookies, infos, true, "https://m.facebook.com/login"),
            VideoSiteAdapter("x", "X / Twitter", listOf("x.com", "twitter.com"), yt, cookies, infos, false, "https://x.com/login"),
            VideoSiteAdapter("reddit-video", "Reddit", listOf("reddit.com", "v.redd.it"), yt, cookies, infos, false, "https://www.reddit.com/login", priority = 40),
            VideoSiteAdapter("vimeo", "Vimeo", listOf("vimeo.com"), yt, cookies, infos, oembed = "https://vimeo.com/api/oembed.json?url=", fetcher = fetcher),
            VideoSiteAdapter("dailymotion", "Dailymotion", listOf("dailymotion.com", "dai.ly"), yt, cookies, infos, oembed = "https://www.dailymotion.com/services/oembed?format=json&url=", fetcher = fetcher),
            VideoSiteAdapter("twitch", "Twitch", listOf("twitch.tv"), yt, cookies, infos),
            VideoSiteAdapter("pinterest-video", "Pinterest", listOf("pinterest.com", "pin.it"), yt, cookies, infos),
            VideoSiteAdapter("genel", "Diğer siteler", emptyList(), yt, cookies, infos, priority = -1)
        ) }
    }
}

/** yt-dlp'nin bilgi JSON'unu kalite listesine çevirir. */
object YtInfo {
    private fun entries(o: JSONObject): List<Pair<JSONObject, Int?>> {
        val list = if (o.optString("_type") == "playlist") o.optJSONArray("entries")?.let { a -> List(a.length()) { a.optJSONObject(it) } }.orEmpty() else null
        return list?.mapIndexedNotNull { i, e -> e?.let { it to i + 1 } } ?: listOf(o to null)
    }
    fun entries(json: String) = entries(read(json))
    private fun read(json: String): JSONObject = try { JSONObject(json.trim().lines().last { it.startsWith("{") }) } catch (e: NoSuchElementException) {
            throw NovaException(ErrorKind.UNSUPPORTED, cause = e)
        } catch (e: JSONException) { throw NovaException(ErrorKind.UNKNOWN, "Video bilgisi okunamadı.", cause = e) }

    fun parse(json: String, pageUrl: String, platform: String?): MediaAnalysis {
        val o = read(json)
        val entries = entries(o)
        if (entries.isEmpty()) throw NovaException(ErrorKind.UNSUPPORTED)
        var drm = false
        val sources = entries.mapNotNull { (e, item) -> source(e, pageUrl, item).also { if (it == null && hasDrm(e)) drm = true } }
        if (sources.isEmpty()) throw NovaException(if (drm) ErrorKind.DRM else ErrorKind.UNSUPPORTED)
        val first = entries[0].first
        return MediaAnalysis(
            pageUrl = pageUrl,
            kind = if (sources.all { it.qualities.isEmpty() }) MediaKind.AUDIO else MediaKind.VIDEO,
            title = o.str("title") ?: first.str("title") ?: "Video",
            platform = platform ?: first.str("extractor_key")?.takeIf { it != "Generic" } ?: Urls.host(pageUrl),
            author = first.str("uploader") ?: first.str("channel"),
            thumbnail = first.str("thumbnail") ?: o.str("thumbnail"),
            durationSec = first.optDouble("duration").takeIf { !it.isNaN() && it > 0 }?.toLong(),
            videos = sources
        )
    }

    private fun formats(e: JSONObject): List<JSONObject> = e.optJSONArray("formats")?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: listOf(e).filter { it.has("url") }
    private fun drm(f: JSONObject) = f.optBoolean("has_drm") || f.str("has_drm") == "maybe"
    private fun hasDrm(e: JSONObject) = e.optBoolean("_has_drm") || formats(e).any(::drm)

    private fun source(e: JSONObject, pageUrl: String, item: Int?): VideoSource? {
        val usable = formats(e).filter { !drm(it) && it.str("format_note") != "storyboard" && it.str("ext") != "mhtml" }
        if (usable.isEmpty()) return null
        val video = usable.filter { it.str("vcodec") != "none" }
        val audio = usable.filter { it.str("vcodec") == "none" && it.str("acodec") != "none" }
        val duration = e.optDouble("duration").takeIf { !it.isNaN() }
        fun size(f: JSONObject): Pair<Long, Boolean>? = f.num("filesize")?.let { it to false } ?: f.num("filesize_approx")?.let { it to true }
            ?: f.optDouble("tbr").takeIf { !it.isNaN() && duration != null }?.let { (it * 125 * duration!!).toLong() to true }
        // yt-dlp biçimleri kötüden iyiye sıralar; aynı türün sonuncusu en iyisidir.
        val sound = audio.lastOrNull { it.str("ext") == "m4a" } ?: audio.lastOrNull()
        fun whole(f: JSONObject, a: JSONObject?): Pair<Long, Boolean>? { val v = size(f) ?: return null; if (a == null) return v; val s = size(a); return v.first + (s?.first ?: 0) to (v.second || s?.second != false) }
        val webmSound = audio.lastOrNull { it.str("ext") == "webm" }
        val qualities = video.filter { it.num("height") != null }.groupBy { f -> f.num("height")!!.let { h -> minOf(f.num("width") ?: h, h).toInt() } }.map { (short, same) ->
            // Gösterilen boyut ile inen dosya aynı olsun diye biçim burada seçilir ve kimliğiyle istenir: H.264, MP4, tek dosya olarak duran.
            val top = same.maxOf { it.fps() ?: 0 }
            val f = same.filter { (it.fps() ?: 0) == top }.withIndex().maxWith(compareBy({ it.value.codec() == "H.264" }, { it.value.str("ext") == "mp4" }, { it.value.plain() }, { it.index })).value
            val a = sound.takeIf { f.str("acodec") == "none" }
            val s = whole(f, a); val h = f.num("height")!!.toInt()
            val webm = same.lastOrNull { it.str("ext") == "webm" }
            Quality(
                height = short, width = f.num("width")?.toInt(), fps = f.fps(), codec = f.codec(), sizeBytes = s?.first, sizeIsEstimate = s?.second ?: true,
                selector = listOfNotNull(exact(f, a), Manifests.selector(h)).joinToString("/"), measure = if (s?.second == false) emptyList() else measure(f, a),
                webmBytes = webm?.let { w -> whole(w, webmSound.takeIf { w.str("acodec") == "none" })?.first }
            )
        }.sortedByDescending { it.height }
        val all = qualities.ifEmpty { video.lastOrNull()?.let { f ->
            val a = sound.takeIf { f.str("acodec") == "none" }; val s = whole(f, a)
            listOf(Quality(0, sizeBytes = s?.first, sizeIsEstimate = s?.second ?: true, selector = listOfNotNull(exact(f, a), "bv*+ba/b").joinToString("/"), measure = if (s?.second == false) emptyList() else measure(f, a)))
        }.orEmpty() }
        val preview = preview(usable)
        return VideoSource(
            id = item?.toString() ?: "ana", url = pageUrl, label = e.str("title") ?: "Video", transport = Transport.YTDLP, qualities = all,
            hasAudioOnly = true, subtitles = subtitles(e, "subtitles", false) + subtitles(e, "automatic_captions", true).filter { it.lang in setOf("tr", "en") },
            previewUrl = preview?.url, previewAudio = preview?.audio, previewHeaders = preview?.headers.orEmpty(), durationSec = duration?.takeIf { it > 0 }?.toLong(), live = e.optBoolean("is_live"), playlistItem = item,
            hasWebm = video.any { it.str("ext") == "webm" } && usable.any { it.str("ext") == "webm" && it.str("acodec") != "none" },
            track = e.str("track"), artist = e.str("artist") ?: (e.str("uploader") ?: e.str("channel"))?.removeSuffix(" - Topic"), thumbnail = e.str("thumbnail")
        )
    }

    private fun JSONObject.fps() = optDouble("fps").takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
    private fun JSONObject.codec() = str("vcodec")?.let(Manifests::codecName)
    /** Parça listesi değil, tek dosya. */
    private fun JSONObject.plain() = str("protocol").let { it == null || it == "https" || it == "http" }
    private fun id(f: JSONObject) = f.str("format_id")?.takeIf { i -> i.none { it == '\'' || it == '\\' } }
    private fun exact(f: JSONObject, a: JSONObject?): String? {
        val v = id(f) ?: return null
        return "bv*[format_id='$v']" + if (a == null) "" else "+ba[format_id='${id(a) ?: return null}']"
    }
    private fun measure(f: JSONObject, a: JSONObject?): List<String> = listOfNotNull(f, a).map { o -> o.str("url")?.takeIf { o.plain() || o.str("protocol").orEmpty().startsWith("m3u8") } ?: return emptyList() }

    private class Preview(val url: String, val audio: String?, val headers: Map<String, String>)

    /**
     * İndirmeden oynatılacak adres. Görüntü ile sesi birlikte veren dosya yoksa (YouTube'da sık olur) küçük bir görüntü ile ayrı ses,
     * o da yoksa sitenin yayın listesi verilir.
     */
    private fun preview(usable: List<JSONObject>): Preview? {
        fun JSONObject.direct() = str("url") != null && (str("protocol") ?: "https").let { it == "http" || it == "https" }
        fun JSONObject.height() = num("height") ?: 0
        usable.filter { it.str("url") != null && it.str("acodec") != "none" && it.str("vcodec") != "none" }.maxByOrNull { it.height() }?.let { return Preview(it.str("url")!!, null, headers(it)) }
        val pictures = usable.filter { it.str("vcodec") != "none" }
        val sound = usable.filter { it.str("vcodec") == "none" && it.str("acodec") != "none" && it.direct() }.maxByOrNull { (if (it.str("ext") == "m4a") 1000.0 else .0) + (it.optDouble("abr").takeIf { b -> !b.isNaN() } ?: .0) }
        val small = pictures.filter { it.direct() }.let { l -> l.filter { it.height() in 1..480 }.maxByOrNull { it.height() * 2 + if (it.str("vcodec").orEmpty().startsWith("avc")) 1 else 0 } ?: l.minByOrNull { it.height() } }
        if (small != null && sound != null) return Preview(small.str("url")!!, sound.str("url"), headers(small))
        pictures.firstOrNull { it.str("manifest_url") != null }?.let { return Preview(it.str("manifest_url")!!, null, headers(it)) }
        return (small ?: sound)?.let { Preview(it.str("url")!!, null, headers(it)) }
    }

    private val cookieRules = setOf("domain", "path", "expires", "secure", "version", "httponly", "max-age", "samesite", "comment")

    /** Bazı siteler (örneğin TikTok) videoyu yalnızca sayfayı okuyan istemcinin başlıkları ve çereziyle verir. */
    private fun headers(f: JSONObject): Map<String, String> = buildMap {
        f.optJSONObject("http_headers")?.let { h -> h.keys().forEach { k -> h.str(k)?.let { put(k, it) } } }
        remove("Accept-Encoding")
        f.str("cookies")?.split("; ")?.filter { '=' in it && it.substringBefore('=').trim().lowercase() !in cookieRules }
            ?.joinToString("; ") { "${it.substringBefore('=').trim()}=${it.substringAfter('=').trim().removeSurrounding("\"")}" }?.takeIf { it.isNotEmpty() }?.let { put("Cookie", it) }
    }

    private fun subtitles(e: JSONObject, key: String, auto: Boolean): List<SubtitleTrack> = e.optJSONObject(key)?.let { o ->
        o.keys().asSequence().filter { it != "live_chat" && it != "danmaku" }.map { SubtitleTrack(it, Locale(it.substringBefore('-')).getDisplayLanguage(Locale("tr")).ifEmpty { it }, auto) }.toList()
    }.orEmpty()
}

internal fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() }
internal fun JSONObject.num(k: String): Long? = if (isNull(k)) null else optDouble(k).takeIf { !it.isNaN() && it > 0 }?.toLong()
